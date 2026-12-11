package app.freebudsfinder.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.freebudsfinder.cloud.isFreeBudsPro4
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal data class PairedBuds(val name: String, val device: BluetoothDevice, val isPro4: Boolean)

internal class BluetoothProblem(message: String) : Exception(message)

@SuppressLint("MissingPermission")
internal class BluetoothFinder(private val context: Context) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private var scan: ActiveScan? = null
    private val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun connectionPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()

    fun scanPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) + permissions else permissions

    fun hasPermissions(required: Array<String>): Boolean = required.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun isEnabled(): Boolean = adapter?.isEnabled == true

    fun paired(knownAddresses: Set<String> = emptySet(), includeOtherAudio: Boolean = false): List<PairedBuds> {
        if (!hasPermissions(connectionPermissions())) return emptyList()
        return adapter?.bondedDevices.orEmpty().mapNotNull { device ->
            val name = device.name ?: return@mapNotNull null
            val compact = name.lowercase().filter(Char::isLetterOrDigit)
            val recognized = "freebuds" in compact || "freeclip" in compact || device.address in knownAddresses
            val audio = device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
            if (!recognized && !(includeOtherAudio && audio)) return@mapNotNull null
            PairedBuds(name, device, isFreeBudsPro4(name))
        }.sortedWith(compareByDescending<PairedBuds> { it.isPro4 }.thenBy { it.name })
    }

    fun start(buds: PairedBuds, mode: ScanMode, onSignal: (SignalReading?) -> Unit, onEnd: (String) -> Unit) {
        if (!hasPermissions(scanPermissions())) throw BluetoothProblem("请授权附近设备和精确位置，以启用蓝牙寻物。")
        val radio = adapter?.takeIf { it.isEnabled } ?: throw BluetoothProblem("请先打开手机蓝牙。")
        if (Build.VERSION.SDK_INT <= 30 && !locationEnabled()) {
            throw BluetoothProblem("请先打开手机的位置服务。")
        }
        stop()
        val active = ActiveScan(radio, buds.device.address, mode, onSignal, onEnd)
        scan = active
        try {
            active.start()
        } catch (ex: Exception) {
            stop()
            if (ex is BluetoothProblem) throw ex
            throw BluetoothProblem("蓝牙扫描未能启动，请检查蓝牙和附近设备权限。")
        }
    }

    fun stop() {
        val active = scan ?: return
        scan = null
        active.close()
    }

    private fun locationEnabled(): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled else
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private inner class ActiveScan(
        private val radio: BluetoothAdapter,
        private val address: String,
        private val mode: ScanMode,
        private val onSignal: (SignalReading?) -> Unit,
        private val onEnd: (String) -> Unit,
    ) {
        private var le: BluetoothLeScanner? = null
        private var registered = false
        private var discoveryStarted = false
        private var deadline = 0L
        private val tracker = SignalTracker(mode.staleAfterMs)
        private var previous: SignalReading? = null
        private var detected = false

        private val bleCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                main.post {
                    if (result.device.address == address) accept(result.rssi)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                main.post { finish("低功耗蓝牙扫描失败（代码 $errorCode），可试试经典蓝牙。") }
            }
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val device = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        }
                        if (device?.address == address) accept(intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0).toInt())
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (scan === this@ActiveScan) {
                        discoveryStarted = false
                        main.postDelayed(restart, 800)
                    }
                }
            }
        }

        private val restart = Runnable {
            if (scan === this && SystemClock.elapsedRealtime() < deadline) {
                discoveryStarted = runCatching { radio.startDiscovery() }.getOrDefault(false)
                if (!discoveryStarted) finish("经典蓝牙扫描已停止，可重新开始。")
            }
        }

        private val timer = object : Runnable {
            override fun run() {
                if (scan !== this@ActiveScan) return
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) {
                    finish(if (detected) "扫描结束。" else "没收到这副耳机的信号。可打开盒盖、切换扫描模式后再试。")
                } else {
                    publish(tracker.current(now))
                    main.postDelayed(this, 800)
                }
            }
        }

        fun start() {
            deadline = SystemClock.elapsedRealtime() + 60_000
            if (mode == ScanMode.BLE) {
                val scanner = radio.bluetoothLeScanner ?: throw BluetoothProblem("低功耗蓝牙不可用，可试试经典蓝牙。")
                le = scanner
                val filter = ScanFilter.Builder().setDeviceAddress(address).build()
                val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
                scanner.startScan(listOf(filter), settings, bleCallback)
            } else {
                val filter = IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
                if (Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(receiver, filter, Manifest.permission.BLUETOOTH_CONNECT, null, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    context.registerReceiver(receiver, filter,
                        if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH, null)
                }
                registered = true
                discoveryStarted = radio.startDiscovery()
                if (!discoveryStarted) throw BluetoothProblem("无法开始经典蓝牙扫描，请稍后重试。")
            }
            main.postDelayed(timer, 800)
        }

        fun close() {
            main.removeCallbacks(timer)
            main.removeCallbacks(restart)
            runCatching { le?.stopScan(bleCallback) }
            if (registered) runCatching { context.unregisterReceiver(receiver) }
            if (discoveryStarted) runCatching { radio.cancelDiscovery() }
        }

        private fun accept(raw: Int) {
            if (scan !== this) return
            val reading = tracker.add(raw, SystemClock.elapsedRealtime())
            if (reading != null) detected = true
            publish(reading)
        }

        private fun publish(reading: SignalReading?) {
            if (previous == reading) return
            previous = reading
            onSignal(reading)
        }

        private fun finish(message: String) {
            if (scan !== this) return
            stop()
            onEnd(message)
        }
    }
}

@SuppressLint("MissingPermission")
internal class SppBatteryRead(private val device: BluetoothDevice) : AutoCloseable {
    private var socket: BluetoothSocket? = null
    private var closed = false

    fun execute(watchdog: ScheduledExecutorService): BudBattery {
        val timeout = watchdog.schedule({ close() }, 12, TimeUnit.SECONDS)
        try {
            if (device.bondState != BluetoothDevice.BOND_BONDED) throw IOException()
            val connection = device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb"))
            synchronized(this) {
                if (closed) {
                    connection.close()
                    throw IOException()
                }
                socket = connection
            }
            connection.connect()
            connection.outputStream.apply { write(HuaweiSpp.batteryQuery()); flush() }
            val input = connection.inputStream
            repeat(24) {
                val packet = try { HuaweiSpp.readFrame(input) } catch (_: SppFrameException) { return@repeat }
                HuaweiSpp.battery(packet)?.let { return it }
            }
            throw IOException()
        } finally {
            timeout.cancel(false)
            close()
        }
    }

    override fun close() {
        val active = synchronized(this) {
            closed = true
            val current = socket
            socket = null
            current
        }
        runCatching { active?.close() }
    }
}
