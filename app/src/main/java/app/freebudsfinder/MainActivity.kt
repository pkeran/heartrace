package app.freebudsfinder

import android.app.Activity
import android.app.AlertDialog
import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import app.freebudsfinder.bluetooth.BluetoothFinder
import app.freebudsfinder.bluetooth.BluetoothProblem
import app.freebudsfinder.bluetooth.BudBattery
import app.freebudsfinder.bluetooth.PairedBuds
import app.freebudsfinder.bluetooth.ScanMode
import app.freebudsfinder.bluetooth.SignalReading
import app.freebudsfinder.bluetooth.SignalTrend
import app.freebudsfinder.bluetooth.SppBatteryRead
import app.freebudsfinder.cloud.CloudAuthException
import app.freebudsfinder.cloud.CloudDevice
import app.freebudsfinder.cloud.CloudException
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.CloudReport
import app.freebudsfinder.cloud.HuaweiCloudClient
import app.freebudsfinder.cloud.PART_CASE
import app.freebudsfinder.cloud.PART_LEFT
import app.freebudsfinder.cloud.PART_MAIN
import app.freebudsfinder.cloud.PART_RIGHT
import app.freebudsfinder.cloud.PortalSession
import app.freebudsfinder.cloud.SessionVault
import app.freebudsfinder.local.ConnectionSnapshot
import app.freebudsfinder.local.PhoneLocation
import app.freebudsfinder.local.TrackedBuds
import app.freebudsfinder.local.TrackedBudsCodec
import app.freebudsfinder.local.TrackedBudsStore
import app.freebudsfinder.screen.HuaweiLoginActivity
import app.freebudsfinder.screen.MapActivity
import app.freebudsfinder.screen.Palette
import app.freebudsfinder.screen.UpdateActivity
import app.freebudsfinder.screen.action
import app.freebudsfinder.screen.card
import app.freebudsfinder.screen.column
import app.freebudsfinder.screen.dp
import app.freebudsfinder.screen.item
import app.freebudsfinder.screen.label
import app.freebudsfinder.screen.openLink
import app.freebudsfinder.screen.rounded
import app.freebudsfinder.screen.split
import java.time.ZoneId
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var vault: SessionVault
    private lateinit var bluetooth: BluetoothFinder
    private lateinit var trackedStore: TrackedBudsStore
    private lateinit var connections: ConnectionSnapshot
    private lateinit var phoneLocation: PhoneLocation
    private var tracked = emptyList<TrackedBuds>()
    private var localMessage = "从本机已配对的耳机添加。"
    private var waitingLocation: TrackedBuds? = null
    private var recording = false

    private var nearbyPage = false
    private var cloud: HuaweiCloudClient? = null
    private var savedSession: String? = null
    private val cloudExecutor = Executors.newSingleThreadExecutor()
    private var cloudTask: Future<*>? = null
    private var cloudEpoch = 0
    private var cloudMessage = "登录后查看账号中的耳机及华为云已上报的位置。"
    private var devices = emptyList<CloudDevice>()
    private var chosen: CloudDevice? = null
    private val reports = mutableMapOf<String, CloudReport>()

    private val radioExecutor = Executors.newSingleThreadExecutor()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private var batteryCall: SppBatteryRead? = null
    private var battery: BudBattery? = null
    private var paired = emptyList<PairedBuds>()
    private var buds: PairedBuds? = null
    private var pendingPermission: (() -> Unit)? = null
    private var scanning: ScanMode? = null
    private var signal: SignalReading? = null
    private var signalHeadline: TextView? = null
    private var signalBar: ProgressBar? = null
    private var nearbyMessage = "请先在系统蓝牙中配对耳机。"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vault = SessionVault(this)
        bluetooth = BluetoothFinder(this)
        trackedStore = TrackedBudsStore(this)
        connections = ConnectionSnapshot(this)
        phoneLocation = PhoneLocation(this)
        tracked = trackedStore.read()
        nearbyPage = savedInstanceState?.getBoolean("nearbyPage") == true
        val root = column().apply { setBackgroundColor(Palette.background) }
        val heading = column().apply { setPadding(dp(16), dp(10), dp(16), 0) }
        heading.item(column().apply {
            background = rounded(Palette.dark, 17)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            item(label("HEARTRACE", 12f, Palette.mint, bold = true))
            item(label("听迹", 26f, Palette.surface, bold = true), 3)
            item(label("FreeBuds Pro 4 · 耳机寻回", 13f, Palette.mint), 4)
        })
        tabs = column()
        heading.item(tabs, 9)
        root.item(heading)
        body = column().apply { setPadding(dp(16), dp(10), dp(16), dp(20)) }
        scroll = ScrollView(this).apply { addView(body); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        savedSession = vault.read()
        cloud = PortalSession.fromHeader(savedSession)?.let(::HuaweiCloudClient)
        renderPage()
        if (cloud != null) refreshCloud()
    }

    override fun onStart() {
        super.onStart()
        if (nearbyPage) {
            reloadPaired()
            renderPage()
        }
        refreshConnections()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("nearbyPage", nearbyPage)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        stopNearby()
        connections.close()
        phoneLocation.cancel()
        recording = false
        super.onStop()
    }

    override fun onDestroy() {
        cloudEpoch++
        cloudTask?.cancel(true)
        cloudExecutor.shutdownNow()
        stopNearby()
        radioExecutor.shutdownNow()
        watchdog.shutdownNow()
        super.onDestroy()
    }

    private fun renderPage() {
        if (isFinishing || isDestroyed) return
        tabs.removeAllViews()
        tabs.split(action("查找设备", !nearbyPage) { switchPage(false) }, action("附近寻找", nearbyPage) { switchPage(true) },
            action("检查更新") { startActivity(Intent(this, UpdateActivity::class.java)) })
        body.removeAllViews()
        signalHeadline = null
        signalBar = null
        if (nearbyPage) renderNearby() else renderCloud()
    }

    private fun switchPage(nearby: Boolean) {
        if (nearby == nearbyPage) return
        if (!nearby) stopNearby() else reloadPaired()
        nearbyPage = nearby
        scroll.scrollTo(0, 0)
        renderPage()
    }

    private fun renderCloud() {
        val busy = cloudTask != null
        val signedIn = cloud != null
        renderTrackedDevices()
        body.item(card().apply {
            item(label("华为云 · 查找设备", 19f, bold = true))
            item(label(cloudMessage, color = Palette.muted), 6)
            if (signedIn) {
                split(action("刷新设备", true) { refreshCloud() }.apply { isEnabled = !busy },
                    action("退出登录") { forgetCloud() }, top = 10)
            } else {
                split(action("登录华为账号", true) { startActivityForResult(Intent(this@MainActivity, HuaweiLoginActivity::class.java), loginRequest) },
                    action("导入会话") { askForCookie() }, top = 10)
            }
        }, 10)

        if (devices.isNotEmpty()) {
            body.item(card().apply {
                item(label("账号中的耳机", 18f, bold = true))
                for (device in devices) {
                    item(action(device.name, device.id == chosen?.id) {
                        chosen = device
                        renderPage()
                    }.apply { isEnabled = !busy }, 6)
                }
            }, 10)
        }

        val device = chosen ?: return
        val report = reports[device.id]
        body.item(card().apply {
            item(label(device.model.ifBlank { device.name }, 18f, bold = true))
            item(action("查询位置", true) { queryLocation(device) }.apply { isEnabled = !busy }, 8)
            if (device.hasBell) {
                split(action("响铃") { confirmRing(device) }.apply { isEnabled = !busy },
                    action("停止响铃") { ring(device, true) }.apply { isEnabled = !busy }, top = 7)
            }
            item(label("位置来自华为云网页服务。App 会保留本次打开后读到的上次位置。", 13f, Palette.muted), 8)
        }, 10)
        val known = if (device.isPro4) listOf(PART_CASE, PART_LEFT, PART_RIGHT) else emptyList()
        val parts = (known + report?.parts?.keys.orEmpty()).distinct()
        if (parts.isEmpty()) body.item(label("查询后可在此查看返回的位置和电量。", 15f, Palette.muted), 10)
        for (part in parts) {
            val detail = report?.parts?.get(part)
            val reading = detail?.fix
            val charge = detail?.battery
            body.item(card().apply {
                val title = partTitle(part)
                item(label(title, 17f, bold = true))
                val batteryText = charge?.let { "电量 ${it.percent}%${if (it.stale) " · 上次上报" else ""}" } ?: "电量未上报"
                item(label(batteryText, 14f, Palette.muted), 4)
                if (reading == null) {
                    item(label("暂无此部件的位置", 14f, Palette.muted), 4)
                } else {
                    val summary = fixSummary(reading)
                    item(label(summary, 14f, Palette.muted), 4)
                    item(action("查看地图") { startActivity(MapActivity.intent(this@MainActivity, title, summary, reading)) }, 7)
                }
            }, 8)
        }
    }

    private fun renderTrackedDevices() {
        body.item(card().apply {
            item(label("我的设备", 20f, bold = true))
            item(label(localMessage, 14f, Palette.muted), 5)
            item(action("添加已配对耳机", true) { selectPairedDevice() }, 8)
        })
        for (device in tracked) {
            val connected = connections.connected(device.address)
            val linked = device.cloudId?.let { id -> devices.firstOrNull { it.id == id } }
            body.item(card().apply {
                item(label(device.name, 18f, bold = true))
                item(label(if (connected) "蓝牙已连接" else "当前未确认连接", 14f, Palette.muted), 5)
                val seen = device.lastSeen
                if (seen != null) {
                    val time = seen.reportedAt?.let { dateFormat.format(it.atZone(ZoneId.systemDefault())) }.orEmpty()
                    item(label("上次连接时手机位置 · $time", 14f, Palette.muted), 5)
                    item(action("查看记录位置") {
                        startActivity(MapActivity.intent(this@MainActivity, device.name,
                            "上次连接时手机位置；耳机在蓝牙范围内，非耳机实时坐标。", seen))
                    }, 6)
                } else item(label("尚无位置记录。连接耳机后可记录手机位置。", 14f, Palette.muted), 5)
                split(action(if (recording) "正在获取位置…" else "记录连接位置") { requestRecord(device) }.apply { isEnabled = !recording },
                    action("附近寻找") {
                        withBluetoothPermission(false) {
                            reloadPaired()
                            buds = paired.firstOrNull { it.device.address == device.address }
                            nearbyPage = true
                            renderPage()
                        }
                    }, top = 6)
                item(action(if (linked == null) "关联华为云设备" else "查看华为云位置") {
                    if (linked != null) {
                        chosen = linked
                        queryLocation(linked)
                    } else linkCloud(device)
                }.apply { isEnabled = cloudTask == null }, 6)
            }, 8)
        }
    }

    private fun selectPairedDevice() = withBluetoothPermission(false) {
        reloadPaired()
        refreshConnections()
        val candidates = runCatching { bluetooth.paired(includeOtherAudio = true) }.getOrDefault(paired)
        val eligible = candidates.filter { candidate -> tracked.none { it.address == candidate.device.address } }
        if (eligible.isEmpty()) {
            localMessage = if (paired.isEmpty()) "未读取到已配对的 FreeBuds，请确认蓝牙与附近设备权限。" else "已配对的耳机都已添加。"
            renderPage()
        } else AlertDialog.Builder(this).setTitle("选择已配对耳机")
            .setItems(eligible.map { it.name }.toTypedArray()) { _, index ->
                val selected = eligible[index]
                val item = TrackedBuds(selected.device.address, selected.name)
                tracked = tracked + item
                trackedStore.write(tracked)
                localMessage = "已加入听迹。位置记录与华为云关联分别管理。"
                renderPage()
                requestRecord(item)
            }.setNegativeButton("取消", null).show()
    }

    private fun requestRecord(device: TrackedBuds) {
        if (recording) return
        if (!phoneLocation.hasPermission()) {
            waitingLocation = device
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), locationRequest)
            return
        }
        if (!connections.connected(device.address)) {
            localMessage = "尚未确认这副耳机已连接。请先在系统蓝牙中连接，再点「记录连接位置」。"
            refreshConnections()
            renderPage()
            return
        }
        recording = true
        localMessage = "正在记录耳机连接时的手机位置…"
        renderPage()
        phoneLocation.once { fix ->
            recording = false
            if (fix != null && connections.connected(device.address)) {
                tracked = tracked.map { if (it.address == device.address) TrackedBudsCodec.updateSeen(it, fix, Instant.now()) else it }
                trackedStore.write(tracked)
                localMessage = "已记录本次连接时的手机位置，记录保存在本机。"
            } else localMessage = "未取得可用位置，或耳机已断开连接。请打开手机定位后重试。"
            if (!nearbyPage && !isDestroyed) renderPage()
        }
    }

    private fun refreshConnections() {
        if (bluetooth.hasPermissions(bluetooth.connectionPermissions())) {
            connections.refresh { if (!nearbyPage && !isFinishing && !isDestroyed) renderPage() }
        }
    }

    private fun linkCloud(device: TrackedBuds) {
        if (cloud == null) {
            localMessage = "请先在下方登录华为账号。只有账号已登记的耳机才能读取华为云位置。"
            renderPage()
            return
        }
        if (devices.isEmpty()) {
            localMessage = "该账号未返回耳机。蓝牙配对不会自动完成华为账号绑定；Pro 4 需先在兼容华为设备上启用查找。"
            renderPage()
            return
        }
        AlertDialog.Builder(this).setTitle("选择对应的华为云耳机")
            .setItems(devices.map { it.name }.toTypedArray()) { _, which ->
                val cloudDevice = devices[which]
                tracked = tracked.map { if (it.address == device.address) it.copy(cloudId = cloudDevice.id) else it }
                trackedStore.write(tracked)
                chosen = cloudDevice
                localMessage = "已关联账号中现有耳机，点「查看华为云位置」查询。"
                renderPage()
            }.setNegativeButton("取消", null).show()
    }

    private fun renderNearby() {
        val selected = buds
        body.item(card().apply {
            item(label("本机蓝牙", 19f, bold = true))
            item(label("支持普通 Android 手机。选择已配对的耳机，在附近缓慢移动，对比蓝牙信号的强弱。", 14f, Palette.muted), 5)
            split(action("蓝牙设置") { runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } },
                action("读取已配对设备") { withBluetoothPermission(false) { reloadPaired(); renderPage() } }, top = 8)
            for (device in paired) {
                item(action(device.name, device == selected) {
                    stopNearby()
                    buds = device
                    battery = null
                    nearbyMessage = "已选择 ${device.name}。"
                    renderPage()
                }, 7)
            }
        })
        body.item(card().apply {
            item(label("扫描信号", 18f, bold = true))
            item(label(nearbyMessage, 14f, Palette.muted), 5)
            signalHeadline = label("", 19f, bold = true).also { item(it, 7) }
            signalBar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progressTintList = ColorStateList.valueOf(Palette.teal)
                contentDescription = "蓝牙信号强度"
            }.also { item(it, 4) }
            for (mode in ScanMode.entries) {
                val running = scanning == mode
                item(action(if (running) "停止${mode.title}扫描" else "开始${mode.title}扫描", running || mode == ScanMode.BLE) {
                    if (running) {
                        stopNearby()
                        nearbyMessage = "扫描已停止。"
                        renderPage()
                    } else withBluetoothPermission(true) { beginScan(mode) }
                }.apply { isEnabled = selected != null && batteryCall == null }, 7)
            }
            item(label("遮挡和握持方向会改变信号。信号条用于比较趋势，不换算为米或方向。", 13f, Palette.muted), 8)
        }, 10)
        updateSignalDisplay()
        body.item(card().apply {
            item(label("蓝牙电量", 18f, bold = true))
            val value = battery
            item(label(if (value == null) "使用 Huawei SPP 读取已配对耳机的电量。" else
                "左耳 ${percent(value.left)}　右耳 ${percent(value.right)}\n充电盒 ${percent(value.box)}　整体 ${percent(value.overall)}", 14f, Palette.muted), 5)
            item(action(if (batteryCall == null) "读取耳机电量" else "正在读取电量…") {
                withBluetoothPermission(false) { readBattery() }
            }.apply { isEnabled = selected != null && batteryCall == null }, 7)
        }, 10)
        body.item(card().apply {
            item(label("方向与米级测距", 18f, bold = true))
            item(label("本版本还不能读取星闪测距和测角数据。FreeBuds Pro 4 的官方充电盒精确查找需要支持星闪精确查找的手机。", 14f, Palette.muted), 5)
            if (packageManager.hasSystemFeature("android.hardware.uwb")) {
                item(label("本机有 UWB，但 UWB 无法替代充电盒的星闪测距。", 13f, Palette.muted), 5)
            }
            item(action("查看华为兼容说明") { openLink(Uri.parse("https://consumer.huawei.com/cn/support/content/zh-cn16026154/")) }, 7)
        }, 10)
    }

    private fun askForCookie() {
        val input = EditText(this).apply {
            hint = "华为云会话 Cookie"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setSingleLine(true)
        }
        val content = column().apply {
            setPadding(dp(22), dp(6), dp(22), 0)
            item(label("仅在网页登录无法完成时使用。请粘贴你自己的华为云查找设备请求中的 Cookie 值；它只发给华为云。", 14f, Palette.muted))
            item(input, 5)
        }
        val dialog = AlertDialog.Builder(this).setTitle("导入华为云会话").setView(content)
            .setNegativeButton("取消", null).setPositiveButton("验证", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val session = PortalSession.fromHeader(input.text.toString())
                if (session == null) input.error = "会话不完整。请粘贴单行 Cookie，不要填写账号密码。"
                else {
                    input.text.clear()
                    dialog.dismiss()
                    useSession(session)
                }
            }
        }
        dialog.show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == loginRequest && resultCode == RESULT_OK) {
            val session = PortalSession.fromHeader(data?.getStringExtra(HuaweiLoginActivity.sessionExtra)) ?: return
            useSession(session)
        }
    }

    private fun useSession(session: PortalSession) {
        discardCloud()
        cloud = HuaweiCloudClient(session)
        refreshCloud()
    }

    private fun discardCloud() {
        cloudEpoch++
        cloudTask?.cancel(true)
        cloudTask = null
        cloud = null
        savedSession = null
        devices = emptyList()
        chosen = null
        reports.clear()
        vault.clear()
    }

    private fun forgetCloud() {
        discardCloud()
        val cookies = runCatching { CookieManager.getInstance() }.getOrNull()
        cookies?.removeAllCookies { cookies.flush() }
        cloudMessage = "已退出本 App 的华为云会话。"
        renderPage()
    }

    private fun refreshCloud() = runCloud("正在读取华为云设备列表…", HuaweiCloudClient::devices) { list ->
        devices = list.filter { it.isEarbuds }.sortedWith(compareByDescending<CloudDevice> { it.isPro4 }.thenBy { it.name })
        val previousChoice = chosen?.id
        chosen = devices.firstOrNull { it.id == previousChoice } ?: devices.firstOrNull()
        reports.keys.retainAll(devices.map { it.id }.toSet())
        for (device in devices) {
            if (device.id !in reports) reports[device.id] = device.cachedReport
            else if (device.cachedReport.hasFix) reports[device.id] = device.cachedReport.retainingPrevious(reports[device.id])
        }
        if (devices.isEmpty()) "华为云没有返回耳机。请在华为「查找设备」网页确认耳机对该账号可见。"
        else "已读取 ${devices.size} 副耳机。请选择设备。"
    }

    private fun queryLocation(device: CloudDevice) = runCloud("正在等待华为云上报位置…", { it.locate(device) }) { result ->
        reports[device.id] = result.report.retainingPrevious(reports[device.id])
        result.status
    }

    private fun confirmRing(device: CloudDevice) {
        AlertDialog.Builder(this).setTitle("让耳机响铃")
            .setMessage("请先摘下耳机。华为云将向这副耳机发送响铃请求。")
            .setNegativeButton("取消", null).setPositiveButton("响铃") { _, _ -> ring(device, false) }.show()
    }

    private fun ring(device: CloudDevice, stop: Boolean) = runCloud("正在发送请求…", { it.ring(device, stop) }) {
        if (stop) "华为云已接受停止响铃请求。" else "华为云已接受响铃请求。"
    }

    private fun <T> runCloud(status: String, operation: (HuaweiCloudClient) -> T, onSuccess: (T) -> String) {
        val client = cloud ?: return
        if (cloudTask != null) return
        val epoch = cloudEpoch
        cloudMessage = status
        cloudTask = cloudExecutor.submit {
            val result = runCatching { operation(client) }
            val latest = client.cookieHeader()
            runOnUiThread {
                if (epoch != cloudEpoch || isDestroyed || isFinishing) return@runOnUiThread
                cloudTask = null
                result.fold({ value ->
                    cloudMessage = onSuccess(value)
                    if (latest != savedSession) {
                        if (vault.save(latest)) savedSession = latest
                        else cloudMessage += " 会话只能在本次打开期间使用。"
                    }
                }, { error ->
                    if (error is CloudAuthException) discardCloud()
                    cloudMessage = (error as? CloudException)?.message ?: "操作没有完成，请稍后重试。"
                })
                if (!nearbyPage) renderPage()
            }
        }
        if (!nearbyPage) renderPage()
    }

    private fun withBluetoothPermission(forScan: Boolean, operation: () -> Unit) {
        val required = if (forScan) bluetooth.scanPermissions() else bluetooth.connectionPermissions()
        if (bluetooth.hasPermissions(required)) operation()
        else {
            pendingPermission = operation
            requestPermissions(required, bluetoothRequest)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == locationRequest) {
            val pending = waitingLocation
            waitingLocation = null
            if (phoneLocation.hasPermission() && pending != null) requestRecord(pending)
            else {
                localMessage = "未授权位置，耳机已加入列表；授权后可记录连接位置。"
                renderPage()
            }
            return
        }
        if (requestCode != bluetoothRequest) return
        val operation = pendingPermission
        pendingPermission = null
        if (grantResults.isNotEmpty() && bluetooth.hasPermissions(permissions)) operation?.invoke()
        else {
            nearbyMessage = "需要附近设备权限；扫描还需要精确位置。可在系统的应用权限中开启。"
            if (nearbyPage) renderPage()
        }
    }

    private fun reloadPaired() {
        val previous = buds
        paired = runCatching { bluetooth.paired(tracked.map { it.address }.toSet()) }.getOrDefault(emptyList())
        buds = paired.firstOrNull { it.device == previous?.device } ?: paired.firstOrNull()
        if (buds?.device != previous?.device) battery = null
        nearbyMessage = when {
            !bluetooth.hasPermissions(bluetooth.connectionPermissions()) -> "点「读取已配对设备」授权附近设备。"
            !bluetooth.isEnabled() -> "请打开手机蓝牙。"
            paired.isEmpty() -> "未找到已配对的 FreeBuds。设备名称需包含 FreeBuds 或 FreeClip。"
            else -> "已选择 ${buds?.name.orEmpty()}。"
        }
    }

    private fun beginScan(mode: ScanMode) {
        val selected = buds ?: return
        stopNearby()
        try {
            bluetooth.start(selected, mode, onSignal = { reading ->
                signal = reading
                updateSignalDisplay()
            }, onEnd = { message ->
                scanning = null
                signal = null
                nearbyMessage = message
                if (nearbyPage) renderPage()
            })
            scanning = mode
            nearbyMessage = "${mode.title}扫描中（最长 60 秒）。"
        } catch (error: BluetoothProblem) {
            nearbyMessage = checkNotNull(error.message)
        }
        renderPage()
    }

    private fun stopNearby() {
        bluetooth.stop()
        scanning = null
        signal = null
        batteryCall?.close()
        batteryCall = null
    }

    private fun updateSignalDisplay() {
        val reading = signal
        signalHeadline?.text = if (reading == null) "等待蓝牙信号" else {
            val trend = when (reading.trend) {
                SignalTrend.NEED_SAMPLES -> "正在采样"
                SignalTrend.STEADY -> "信号稳定"
                SignalTrend.STRONGER -> "信号变强"
                SignalTrend.WEAKER -> "信号变弱"
            }
            "${reading.dbm} dBm · $trend"
        }
        signalBar?.progress = reading?.strength ?: 0
    }

    private fun readBattery() {
        val selected = buds ?: return
        stopNearby()
        battery = null
        nearbyMessage = "正在连接耳机的蓝牙串口…"
        val call = SppBatteryRead(selected.device)
        batteryCall = call
        radioExecutor.submit {
            val result = runCatching { call.execute(watchdog) }
            runOnUiThread {
                if (batteryCall !== call || isDestroyed || isFinishing) return@runOnUiThread
                batteryCall = null
                battery = result.getOrNull()
                nearbyMessage = if (battery != null) "已从耳机直接读取电量。" else "未读到电量。请打开盒盖并连接耳机。手机若未识别 SPP 服务，仍可使用信号扫描。"
                if (nearbyPage) renderPage()
            }
        }
        renderPage()
    }

    private fun partTitle(part: String) = when (part) {
        PART_CASE -> "充电盒"
        PART_LEFT -> "左耳"
        PART_RIGHT -> "右耳"
        PART_MAIN -> "设备整体"
        else -> "部件 ${part.removePrefix("component_")}"
    }

    private fun fixSummary(fix: CloudFix): String {
        val whenReported = fix.reportedAt?.let { dateFormat.format(it.atZone(ZoneId.systemDefault())) } ?: "华为云未返回时间"
        val accuracy = fix.accuracy?.let { String.format(Locale.ROOT, " · 云端误差约 %.0f 米", it) }.orEmpty()
        val source = if (fix.cached) "上次位置" else "华为云位置"
        return "$source · $whenReported$accuracy"
    }

    private fun percent(value: Int?) = value?.let { "$it%" } ?: "—"

    private companion object {
        const val loginRequest = 10
        const val bluetoothRequest = 20
        const val locationRequest = 21
        val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    }
}
