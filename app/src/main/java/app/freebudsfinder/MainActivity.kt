package app.freebudsfinder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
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
import app.freebudsfinder.screen.FinderDevice
import app.freebudsfinder.screen.HuaweiLoginActivity
import app.freebudsfinder.screen.LocationFocus
import app.freebudsfinder.screen.LocationSource
import app.freebudsfinder.screen.MapActivity
import app.freebudsfinder.screen.MapPosition
import app.freebudsfinder.screen.Palette
import app.freebudsfinder.screen.PositionMapView
import app.freebudsfinder.screen.UpdateActivity
import app.freebudsfinder.screen.action
import app.freebudsfinder.screen.card
import app.freebudsfinder.screen.column
import app.freebudsfinder.screen.dp
import app.freebudsfinder.screen.finderDevices
import app.freebudsfinder.screen.item
import app.freebudsfinder.screen.label
import app.freebudsfinder.screen.openLink
import app.freebudsfinder.screen.row
import app.freebudsfinder.screen.split
import java.time.Instant
import java.time.ZoneId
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
    private var localMessage = ""
    private var waitingLocation: TrackedBuds? = null
    private var recording = false

    private enum class Page { LOCATION, NEARBY, SETTINGS }
    private var page = Page.LOCATION
    private var renderedTab: Page? = null
    private var started = false
    private lateinit var positionMap: PositionMapView
    private var focusedKey: String? = null
    private var locationSource: LocationSource? = null
    private var locationPart: String? = null
    private var cloud: HuaweiCloudClient? = null
    private var savedSession: String? = null
    private val cloudExecutor = Executors.newSingleThreadExecutor()
    private var cloudTask: Future<*>? = null
    private var cloudEpoch = 0
    private var cloudMessage = "登录后查看账号中的耳机及华为云已上报的位置。"
    private var devices = emptyList<CloudDevice>()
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
        page = savedInstanceState?.getString("page")?.let { runCatching { Page.valueOf(it) }.getOrNull() } ?: Page.LOCATION
        focusedKey = savedInstanceState?.getString("focusedKey") ?: getPreferences(MODE_PRIVATE).getString("focusedKey", null)
        locationSource = savedInstanceState?.getString("locationSource")?.let { runCatching { LocationSource.valueOf(it) }.getOrNull() }
        locationPart = savedInstanceState?.getString("locationPart")
        positionMap = PositionMapView(this)
        val root = column().apply { setBackgroundColor(Palette.background) }
        val heading = column().apply { setPadding(dp(16), dp(10), dp(16), 0) }
        heading.item(label("听迹", 26f, bold = true))
        root.item(heading)
        body = column().apply { setPadding(dp(16), dp(10), dp(16), dp(20)) }
        scroll = ScrollView(this).apply { addView(body); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        tabs = column().apply { setPadding(dp(16), dp(8), dp(16), dp(10)); setBackgroundColor(Palette.surface) }
        root.item(tabs)
        setContentView(root)

        savedSession = vault.read()
        cloud = PortalSession.fromHeader(savedSession)?.let(::HuaweiCloudClient)
        renderPage()
        if (cloud != null) refreshCloud()
    }

    override fun onStart() {
        super.onStart()
        started = true
        positionMap.setActive(page == Page.LOCATION)
        if (page == Page.NEARBY) {
            reloadPaired()
            renderPage()
        }
        refreshConnections()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", page.name)
        outState.putString("focusedKey", focusedKey)
        outState.putString("locationSource", locationSource?.name)
        outState.putString("locationPart", locationPart)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        started = false
        stopNearby()
        connections.close()
        phoneLocation.cancel()
        recording = false
        positionMap.setActive(false)
        super.onStop()
    }

    override fun onDestroy() {
        cloudEpoch++
        cloudTask?.cancel(true)
        cloudExecutor.shutdownNow()
        stopNearby()
        radioExecutor.shutdownNow()
        watchdog.shutdownNow()
        positionMap.clear()
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (page == Page.LOCATION) super.onBackPressed() else switchPage(Page.LOCATION)
    }

    private fun renderPage() {
        if (isFinishing || isDestroyed) return
        if (renderedTab != page) {
            tabs.removeAllViews()
            tabs.split(tab("设备位置", Page.LOCATION), tab("附近寻找", Page.NEARBY), tab("设置", Page.SETTINGS))
            renderedTab = page
        }
        body.removeAllViews()
        signalHeadline = null
        signalBar = null
        when (page) {
            Page.LOCATION -> renderLocation()
            Page.NEARBY -> renderNearby()
            Page.SETTINGS -> renderSettings()
        }
    }

    private fun tab(title: String, target: Page) = action(title, page == target) { switchPage(target) }.apply {
        isSelected = page == target
    }

    private fun setPage(next: Page) {
        page = next
        if (next != Page.LOCATION) positionMap.setActive(false)
        scroll.scrollTo(0, 0)
        renderPage()
        if (next == Page.LOCATION) positionMap.setActive(started)
    }

    private fun switchPage(next: Page) {
        if (next == page) return
        if (next != Page.NEARBY) stopNearby() else {
            reloadPaired()
            val address = selectedDevice(finderDevices(tracked, devices))?.local?.address
            buds = address?.let { selected -> paired.firstOrNull { it.device.address == selected } }
            battery = null
            nearbyMessage = buds?.let { "已选择 ${it.name}。" } ?: "请先选择本机已配对的耳机。"
        }
        setPage(next)
    }

    private fun renderSettings() {
        val busy = cloudTask != null
        val signedIn = cloud != null
        body.item(label("设置", 23f, bold = true))
        body.item(card().apply {
            item(label("华为账号", 19f, bold = true))
            item(label(cloudMessage, color = Palette.muted), 6)
            if (signedIn) {
                split(action("刷新设备", true) { refreshCloud() }.apply { isEnabled = !busy },
                    action("退出登录") { forgetCloud() }, top = 10)
            } else {
                split(action("登录华为账号", true) { startActivityForResult(Intent(this@MainActivity, HuaweiLoginActivity::class.java), loginRequest) },
                    action("导入会话") { askForCookie() }, top = 10)
            }
            item(action("HMS Core 安装说明") { openLink(Uri.parse("https://consumer.huawei.com/cn/support/content/zh-cn15841699/")) }, 8)
        }, 10)

        body.item(card().apply {
            item(label("Pro 4 账号绑定", 19f, bold = true))
            item(label("先在兼容华为手机上启用查找，再在听迹登录同一账号。荣耀查找的支持名单不含 Pro 4。", 14f, Palette.muted), 6)
            split(action("查看绑定步骤") { showBindingGuide() }, action("打开华为智慧音频") { openHuaweiAudio() }, top = 8)
            item(action("荣耀查找支持设备") { openLink(Uri.parse("https://www.honor.com/cn/support/content/zh-cn15809733/")) }, 7)
        }, 10)
        body.item(card().apply {
            item(label("应用", 19f, bold = true))
            item(label("听迹 · HearTrace ${BuildConfig.VERSION_NAME}", 14f, Palette.muted), 5)
            item(action("检查更新") { startActivity(Intent(this@MainActivity, UpdateActivity::class.java)) }, 8)
        }, 10)
    }

    private fun selectedDevice(choices: List<FinderDevice>) = choices.firstOrNull { it.key == focusedKey } ?: choices.firstOrNull()

    private fun renderLocation() {
        val choices = finderDevices(tracked, devices)
        val selected = selectedDevice(choices)
        if (selected != null && focusedKey == null) focusDevice(selected.key)
        if (selected == null) body.item(action("添加已配对耳机", true) { selectPairedDevice() })
        else body.item(row().apply {
            addView(action("${selected.name} ▾") { chooseDevice(choices) }.apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                contentDescription = "切换设备，当前是 ${selected.name}"
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(action("＋ 添加") { selectPairedDevice() }.apply { contentDescription = "添加已配对耳机" },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        })
        val focus = selected?.let {
            val isFocused = it.key == focusedKey
            LocationFocus(it, it.cloud?.let { device -> reports[device.id] },
                locationSource.takeIf { isFocused }, locationPart.takeIf { isFocused })
        }
        val reading = focus?.fix
        positionMap.bind(reading, when {
            selected == null -> "添加已配对耳机，或在设置中登录华为账号。"
            focus?.source == LocationSource.CLOUD -> "华为云尚未返回此部件的位置，点击下方刷新位置。"
            else -> "连接这副耳机后，点击下方记录连接位置。"
        })
        val mapHeight = (resources.configuration.screenHeightDp * 0.35f).toInt().coerceIn(220, 360)
        body.addView(positionMap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(mapHeight)).apply { topMargin = dp(10) })
        body.item(card().apply {
            item(label(selected?.name ?: "把耳机加入听迹", 21f, bold = true))
            if (selected == null || focus == null) {
                item(label("已在华为手机启用查找？登录同一账号查看云端设备。", 14f, Palette.muted), 6)
                item(action("华为账号设置") { switchPage(Page.SETTINGS) }, 10)
                if (localMessage.isNotBlank()) item(label(localMessage, 13f, Palette.muted), 7)
                return@apply
            }
            val local = selected.local
            val cloudDevice = selected.cloud
            item(label(if (local == null) "华为账号中的设备" else if (connections.connected(local.address)) "蓝牙已连接" else "当前未确认蓝牙连接", 14f, Palette.muted), 5)
            if (local != null && cloudDevice != null) split(*LocationSource.entries.map { source ->
                action(if (source == LocationSource.CLOUD) "华为云位置" else "本机连接位置", focus.source == source) {
                    if (selected.key != focusedKey) focusDevice(selected.key)
                    locationSource = source
                    renderPage()
                }
            }.toTypedArray(), top = 10)
            if (focus.source == LocationSource.CLOUD && focus.parts.size > 1) {
                for (parts in focus.parts.chunked(3)) split(*parts.map { part ->
                    action(partTitle(part), part == focus.part) {
                        if (selected.key != focusedKey) focusDevice(selected.key)
                        locationPart = part
                        renderPage()
                    }
                }.toTypedArray(), top = 10)
            }
            val summary = if (focus.source == LocationSource.PHONE) phoneFixSummary(reading) else reading?.let(::fixSummary) ?: "华为云尚未上报此部件位置"
            item(label(summary, 14f, Palette.muted), 10)
            if (focus.source == LocationSource.PHONE) item(label("记录的是耳机连接时的手机位置。", 13f, Palette.muted), 3)
            if (reading != null) split(action("放大地图", true) {
                startActivity(MapActivity.intent(this@MainActivity, selected.name, summary, reading))
            }, action("导航到这里") { navigate(reading) }, top = 12)
            if (cloudDevice != null && focus.source == LocationSource.CLOUD) {
                val charge = reports[cloudDevice.id]?.parts?.get(focus.part)?.battery
                if (charge != null) item(label("电量 ${charge.percent}%${if (charge.stale) " · 上次上报" else ""}", 13f, Palette.muted), 7)
                item(action(if (cloudTask != null) "正在查询…" else "刷新耳机位置", reading == null) {
                    locationSource = LocationSource.CLOUD
                    queryLocation(cloudDevice)
                }.apply { isEnabled = cloudTask == null }, 8)
                item(label(cloudMessage, 13f, Palette.muted), 5)
                if (cloudDevice.hasBell) split(action("播放铃声") { confirmRing(cloudDevice) }.apply { isEnabled = cloudTask == null },
                    action("停止铃声") { ring(cloudDevice, true) }.apply { isEnabled = cloudTask == null }, top = 8)
            }
            if (local != null) {
                val nearby = action("寻找这副耳机") { openNearby(local) }
                if (focus.source == LocationSource.PHONE) split(
                    action(if (recording) "正在获取位置…" else "记录连接位置") { requestRecord(local) }.apply { isEnabled = !recording },
                    nearby, top = 8)
                else item(nearby, 8)
                item(action(if (cloudDevice == null) "关联华为云设备" else "更改云设备关联") { linkCloud(local) }.apply { isEnabled = cloudTask == null }, 8)
            }
            if (localMessage.isNotBlank()) item(label(localMessage, 13f, Palette.muted), 7)
        }, 12)
    }

    private fun chooseDevice(choices: List<FinderDevice>) {
        val labels = choices.map { device ->
            val source = when {
                device.local == null -> "华为云"
                device.cloud == null -> "本机"
                else -> "本机和华为云"
            }
            "${device.name} · $source"
        }
        AlertDialog.Builder(this).setTitle("我的设备").setSingleChoiceItems(labels.toTypedArray(),
            choices.indexOfFirst { it.key == focusedKey }.coerceAtLeast(0)) { dialog, which ->
            focusDevice(choices[which].key)
            dialog.dismiss()
            renderPage()
        }.setPositiveButton("添加耳机") { _, _ -> selectPairedDevice() }.setNegativeButton("取消", null).show()
    }

    private fun focusDevice(key: String) {
        focusedKey = key
        locationSource = null
        locationPart = null
        localMessage = ""
        getPreferences(MODE_PRIVATE).edit().putString("focusedKey", key).apply()
    }

    private fun openNearby(device: TrackedBuds) = withBluetoothPermission(false) {
        stopNearby()
        reloadPaired()
        buds = paired.firstOrNull { it.device.address == device.address }
        battery = null
        nearbyMessage = if (buds == null) "这副耳机已不在系统配对列表中，请重新配对。" else "已选择 ${device.name}。"
        setPage(Page.NEARBY)
    }

    private fun phoneFixSummary(fix: CloudFix?): String {
        if (fix == null) return "尚无连接位置记录"
        val time = fix.reportedAt?.let { dateFormat.format(it.atZone(ZoneId.systemDefault())) }.orEmpty()
        val accuracy = fix.accuracy?.let { String.format(Locale.ROOT, " · 精度约 %.0f 米", it) }.orEmpty()
        return "上次连接时手机位置\n$time$accuracy"
    }

    private fun navigate(fix: CloudFix) {
        AlertDialog.Builder(this).setTitle("打开地图应用").setMessage("将所选位置坐标交给手机上的地图应用。")
            .setNegativeButton("取消", null).setPositiveButton("继续") { _, _ ->
                val geo = Uri.parse(MapPosition(fix.latitude, fix.longitude, fix.accuracy).geoUri())
                try {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, geo), "选择地图应用"))
                } catch (_: ActivityNotFoundException) {
                    localMessage = "手机未安装可处理此位置的地图应用，可点放大地图加载底图。"
                    renderPage()
                }
            }.show()
    }

    private fun openHuaweiAudio() {
        val intent = packageManager.getLaunchIntentForPackage("com.huawei.smartaudio")
        if (intent != null && runCatching { startActivity(intent) }.isSuccess) return
        openLink(Uri.parse("https://consumer.huawei.com/cn/mobileservices/audio-connect/"))
    }

    private fun showBindingGuide() {
        AlertDialog.Builder(this).setTitle("在华为手机上绑定 Pro 4")
            .setMessage("1. 在兼容华为手机上登录要绑定的华为账号。给左右耳和充电盒充电至 20% 以上，开盖连接。\n\n2. 设置 → 华为账号 → 查找设备，开启「查找我的手机」。\n\n3. 华为智慧音频 → 耳机卡片 → 设备 → 查找设备 → 启用查找功能。\n\n4. 确认官方查找列表出现耳机，再在听迹登录同一账号并关联云端设备。")
            .setNegativeButton("关闭", null).setPositiveButton("华为官方说明") { _, _ ->
                openLink(Uri.parse("https://consumer.huawei.com/cn/support/content/zh-cn15966494/"))
            }.show()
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
                focusDevice("local:${item.address}")
                localMessage = "已加入听迹，可记录连接位置或关联华为云。"
                setPage(Page.LOCATION)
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
                if (focusedKey == "local:${device.address}") locationSource = LocationSource.PHONE
                localMessage = "已记录本次连接时的手机位置，记录保存在本机。"
            } else localMessage = "未取得可用位置，或耳机已断开连接。请打开手机定位后重试。"
            if (page != Page.NEARBY && !isDestroyed) renderPage()
        }
    }

    private fun refreshConnections() {
        if (bluetooth.hasPermissions(bluetooth.connectionPermissions())) {
            connections.refresh { if (page == Page.LOCATION && !isFinishing && !isDestroyed) renderPage() }
        }
    }

    private fun linkCloud(device: TrackedBuds) {
        if (cloud == null) {
            cloudMessage = "请登录耳机已绑定的华为账号，再回到设备位置页关联。"
            switchPage(Page.SETTINGS)
            return
        }
        if (devices.isEmpty()) {
            localMessage = "该账号未返回耳机。蓝牙配对不会自动完成华为账号绑定；Pro 4 需先在兼容华为设备上启用查找。"
            renderPage()
            return
        }
        val otherLinks = tracked.filterNot { it.address == device.address }.mapNotNull { it.cloudId }.toSet()
        val candidates = devices.filterNot { it.id in otherLinks }
        if (candidates.isEmpty()) {
            localMessage = "此账号里的耳机已关联到其他本机设备。"
            renderPage()
            return
        }
        AlertDialog.Builder(this).setTitle("选择对应的华为云耳机")
            .setItems(candidates.map { it.name }.toTypedArray()) { _, which ->
                val cloudDevice = candidates[which]
                tracked = tracked.map { if (it.address == device.address) it.copy(cloudId = cloudDevice.id) else it }
                trackedStore.write(tracked)
                focusDevice("local:${device.address}")
                locationSource = LocationSource.CLOUD
                localMessage = "已关联账号中现有耳机。"
                queryLocation(cloudDevice)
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
        reports.clear()
        positionMap.clear()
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
        reports.keys.retainAll(devices.map { it.id }.toSet())
        for (device in devices) {
            if (device.id !in reports) reports[device.id] = device.cachedReport
            else if (device.cachedReport.hasFix) reports[device.id] = device.cachedReport.retainingPrevious(reports[device.id])
        }
        if (devices.isEmpty()) "华为云没有返回耳机。请在华为「查找设备」网页确认耳机对该账号可见。"
        else "已读取 ${devices.size} 副耳机，可在设备位置页选择。"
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
                if (page != Page.NEARBY) renderPage()
            }
        }
        if (page != Page.NEARBY) renderPage()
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
            if (page == Page.LOCATION) localMessage = "允许附近设备权限后，才能读取已配对的耳机。"
            renderPage()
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
                if (page == Page.NEARBY) renderPage()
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
                if (page == Page.NEARBY) renderPage()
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
