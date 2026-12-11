package app.freebudsfinder.local

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import app.freebudsfinder.cloud.CloudFix
import java.time.Instant

@SuppressLint("MissingPermission")
internal class ConnectionSnapshot(private val context: Context) {
    private val radio = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val proxies = mutableMapOf<Int, BluetoothProfile>()
    private var generation = 0

    fun refresh(onReady: () -> Unit) {
        close()
        val epoch = generation
        val adapter = radio ?: return
        for (profile in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            runCatching {
                adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(kind: Int, proxy: BluetoothProfile) {
                        if (epoch != generation) {
                            adapter.closeProfileProxy(kind, proxy)
                            return
                        }
                        proxies.put(kind, proxy)?.let { adapter.closeProfileProxy(kind, it) }
                        onReady()
                    }
                    override fun onServiceDisconnected(kind: Int) { proxies.remove(kind) }
                }, profile)
            }
        }
    }

    fun connected(address: String): Boolean = proxies.values.any { profile ->
        runCatching { profile.connectedDevices.any { it.address == address } }.getOrDefault(false)
    }

    fun close() {
        generation++
        for ((kind, proxy) in proxies) runCatching { radio?.closeProfileProxy(kind, proxy) }
        proxies.clear()
    }
}

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
internal class PhoneLocation(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var listener: LocationListener? = null
    private var timeout: Runnable? = null

    fun hasPermission() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun cancel() {
        listener?.let { runCatching { manager?.removeUpdates(it) } }
        listener = null
        timeout?.let(main::removeCallbacks)
        timeout = null
    }

    fun once(onResult: (CloudFix?) -> Unit) {
        cancel()
        if (!hasPermission() || manager == null) { onResult(null); return }
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val providers = listOfNotNull(if (fine) LocationManager.GPS_PROVIDER else null, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val cached = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter(::fresh).minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
        if (cached != null) { onResult(cached.toFix()); return }
        if (providers.isEmpty()) { onResult(null); return }
        val callback = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (listener !== this || !fresh(location)) return
                cancel()
                onResult(location.toFix())
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        listener = callback
        var subscribed = false
        for (provider in providers) {
            if (runCatching { manager.requestLocationUpdates(provider, 0L, 0f, callback, Looper.getMainLooper()) }.isSuccess) subscribed = true
        }
        if (!subscribed) { cancel(); onResult(null); return }
        timeout = Runnable { cancel(); onResult(null) }.also { main.postDelayed(it, 15_000) }
    }

    private fun fresh(location: Location) = (android.os.SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) in 0..45_000_000_000L
    private fun Location.toFix() = CloudFix(latitude, longitude, accuracy.toDouble().takeIf { hasAccuracy() && it > 0 }, Instant.ofEpochMilli(time), true)
}
