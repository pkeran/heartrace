package app.freebudsfinder.local

import android.content.Context
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.CloudParser
import app.freebudsfinder.cloud.Coordinates
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

internal data class TrackedBuds(val address: String, val name: String, val lastSeen: CloudFix? = null, val cloudId: String? = null)

internal object TrackedBudsCodec {
    private val addressPattern = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun decode(raw: String): List<TrackedBuds> = runCatching {
        val rows = JSONArray(raw)
        (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val address = row.optString("address").uppercase(Locale.ROOT)
            if (!addressPattern.matches(address)) return@mapNotNull null
            val name = row.optString("name").trim().take(120).ifEmpty { "我的耳机" }
            val position = row.optJSONObject("lastSeen")
            val lat = position?.optDouble("lat", Double.NaN) ?: Double.NaN
            val lon = position?.optDouble("lon", Double.NaN) ?: Double.NaN
            val time = CloudParser.parseTime(position?.optString("time"))
            val accuracy = position?.optDouble("accuracy", Double.NaN)?.takeIf { it.isFinite() && it > 0 }
            val fix = if (Coordinates.valid(lat, lon) && time != null) CloudFix(lat, lon, accuracy, time, true) else null
            val cloudId = row.optString("cloudId").takeIf { it.isNotBlank() && it != "null" }
            TrackedBuds(address, name, fix, cloudId)
        }.distinctBy { it.address }
    }.getOrDefault(emptyList())

    fun encode(devices: List<TrackedBuds>): String = JSONArray().apply {
        for (device in devices.take(100)) put(JSONObject().put("address", device.address).put("name", device.name).apply {
            put("cloudId", device.cloudId ?: JSONObject.NULL)
            device.lastSeen?.let { fix ->
                put("lastSeen", JSONObject().put("lat", fix.latitude).put("lon", fix.longitude)
                    .put("accuracy", fix.accuracy ?: JSONObject.NULL).put("time", fix.reportedAt?.toString()))
            }
        })
    }.toString()

    fun updateSeen(device: TrackedBuds, fix: CloudFix, now: Instant): TrackedBuds {
        val time = fix.reportedAt ?: return device
        if (!Coordinates.valid(fix.latitude, fix.longitude) || time.isBefore(now.minusSeconds(45)) || time.isAfter(now.plusSeconds(5))) return device
        if (device.lastSeen?.reportedAt?.isAfter(time) == true) return device
        return device.copy(lastSeen = CloudFix(fix.latitude, fix.longitude, fix.accuracy, time, true))
    }
}

internal class TrackedBudsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("tracked_buds", Context.MODE_PRIVATE)
    fun read(): List<TrackedBuds> = TrackedBudsCodec.decode(preferences.getString("devices", "[]") ?: "[]")
    fun write(devices: List<TrackedBuds>) { preferences.edit().putString("devices", TrackedBudsCodec.encode(devices)).apply() }
}
