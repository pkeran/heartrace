package app.freebudsfinder.cloud

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal const val PART_MAIN = "main"
internal const val PART_CASE = "case"
internal const val PART_LEFT = "left"
internal const val PART_RIGHT = "right"

internal class CloudDevice(
    val id: String,
    val name: String,
    val model: String,
    val deviceType: Int,
    val perDeviceType: String,
    val isEarbuds: Boolean,
    val hasBell: Boolean,
    val cachedReport: CloudReport,
) {
    val isPro4 = isFreeBudsPro4(name) || isFreeBudsPro4(model)
}

internal class CloudFix(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Double?,
    val reportedAt: Instant?,
    val cached: Boolean,
) {
    fun asCached() = CloudFix(latitude, longitude, accuracy, reportedAt, true)
}

internal class CloudBattery(val percent: Int, val stale: Boolean) {
    fun asStale() = CloudBattery(percent, true)
}

internal class PartReading(val fix: CloudFix?, val battery: CloudBattery?)

internal class CloudReport(val parts: Map<String, PartReading> = emptyMap()) {
    val hasFix: Boolean get() = parts.values.any { it.fix != null }

    fun retainingPrevious(previous: CloudReport?): CloudReport {
        if (previous == null) return this
        return CloudReport((previous.parts.keys + parts.keys).associateWith { part ->
            val next = parts[part]
            val prior = previous.parts[part]
            val oldFix = prior?.fix
            val newFix = next?.fix
            val oldTime = oldFix?.reportedAt
            val newTime = newFix?.reportedAt
            val fix = when {
                newFix == null -> oldFix?.asCached()
                oldTime != null && ((newTime != null && newTime < oldTime) || (newTime == null && newFix.cached)) -> oldFix.asCached()
                else -> newFix
            }
            PartReading(fix, next?.battery ?: prior?.battery?.asStale())
        })
    }
}

internal fun isFreeBudsPro4(label: String): Boolean =
    Regex("freebudspro4(?![0-9])").containsMatchIn(label.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit))

internal fun JSONObject.text(key: String): String? =
    opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }

internal fun asObject(value: Any?): JSONObject? = when (value) {
    is JSONObject -> value
    is String -> if (value.trimStart().startsWith('{')) runCatching { JSONObject(value) }.getOrNull() else null
    else -> null
}

internal fun asArray(value: Any?): List<Any> {
    val array = when (value) {
        is JSONArray -> value
        is String -> if (value.trimStart().startsWith('[')) runCatching { JSONArray(value) }.getOrNull() else null
        else -> null
    } ?: return emptyList()
    return (0 until array.length()).mapNotNull(array::opt)
}

internal object CloudParser {
    private const val sixHours = 21600L

    fun device(row: JSONObject, now: Instant = Instant.now()): CloudDevice? {
        val id = row.text("deviceId") ?: return null
        val model = row.text("model") ?: row.text("deviceTypeName")
            ?: asObject(row.opt("perDeviceTypeInfo"))?.text("ModelID").orEmpty()
        val name = row.text("deviceAliasName") ?: row.text("deviceName") ?: model.ifEmpty { "华为设备" }
        val type = row.text("perDeviceType").orEmpty()
        val category = row.text("deviceCategory").orEmpty().lowercase(Locale.ROOT)
        val labels = listOf(name, model, row.text("deviceName").orEmpty()).joinToString(" ").lowercase(Locale.ROOT)
        val earbuds = type == "1" || category in setOf("earbuds", "headset", "tws") || "freebuds" in labels || "freeclip" in labels
        val cached = asObject(row.opt("locateResult"))?.let { report(it, earbuds, true, now) } ?: CloudReport()
        return CloudDevice(id, name, model, row.text("deviceType")?.toIntOrNull()?.takeIf { it != 0 } ?: 9,
            type.ifEmpty { if (earbuds) "1" else "0" }, earbuds,
            asArray(row.opt("capability")).any { it == "bell" }, cached)
    }

    fun executionCode(payload: JSONObject): String? =
        payload.text("exeResult") ?: asObject(payload.opt("locateInfo"))?.text("exeResult")

    fun report(payload: JSONObject, earbuds: Boolean, cached: Boolean = false, now: Instant = Instant.now()): CloudReport {
        val info = asObject(payload.opt("locateInfo")) ?: JSONObject()
        val resultCode = executionCode(payload)
        val stale = cached || (resultCode != null && resultCode != "0")
        val parts = linkedMapOf<String, PartReading>()
        val entries = asArray(payload.opt("cptLocateInfoList") ?: info.opt("cptLocateInfoList")).mapNotNull(::asObject)
        val multipart = earbuds || entries.size > 1

        for (entry in entries) {
            val rawPart = entry.text("cptList")
            val part = if (!multipart) PART_MAIN else when (rawPart) {
                "0" -> PART_CASE
                "1" -> PART_LEFT
                "2" -> PART_RIGHT
                else -> "component_${rawPart?.take(20) ?: "unknown"}"
            }
            val coordinates = asArray(entry.opt("coordinateInfoList")).mapNotNull(::asObject)
            // Prefer the native WGS-84 member when the same observation was returned in several systems.
            val chosen = coordinates.mapNotNull { point ->
                val system = point.text("sysType")
                coordinate(point, system, stale, now)?.let { it to (system == "1") }
            }.maxWithOrNull(compareBy<Pair<CloudFix, Boolean>> { it.first.reportedAt ?: Instant.EPOCH }
                .thenBy { it.second })?.first
            val percentage = asObject(entry.opt("batteryStatus"))?.text("percentage")?.let(::percentage)
            val measuredAt = chosen?.reportedAt ?: parseTime(entry.text("executeTime")) ?: parseTime(payload.text("executeTime"))
            val battery = percentage?.let { CloudBattery(it, stale || old(measuredAt, now)) }
            val prior = parts[part]
            parts[part] = PartReading(chosen ?: prior?.fix, battery ?: prior?.battery)
        }

        val nested = asObject(info.opt("coordinateInfo"))
        val topTime = parseTime(info.text("locateTime") ?: info.text("updateTime") ?: info.text("executeTime"))
        val topAccuracy = info.text("accuracy")?.toDoubleOrNull().validAccuracy()
        val native = validatedPair(info.text("latitude_WGS"), info.text("longitude_WGS"))?.let { (lat, lon) ->
            val observed = parseTime(nested?.text("time") ?: nested?.text("currentTime")) ?: topTime
            CloudFix(lat, lon, topAccuracy ?: nested?.text("accuracy")?.toDoubleOrNull().validAccuracy(), observed, stale || old(observed, now))
        }
        val overall = native ?: nested?.let { coordinate(it, it.text("sysType"), stale, now, topTime, topAccuracy) }
            ?: coordinate(info, "2", stale, now, topTime, topAccuracy)
        val overallPercent = asObject(info.opt("batteryStatus"))?.text("percentage")?.let(::percentage)
            ?: info.text("battery")?.let(::percentage)
        val priorMain = parts[PART_MAIN]
        if (overall != null || overallPercent != null) {
            val battery = overallPercent?.let { CloudBattery(it, stale || old(topTime, now)) }
            parts[PART_MAIN] = PartReading(overall ?: priorMain?.fix, battery ?: priorMain?.battery)
        }
        return CloudReport(parts)
    }

    private fun coordinate(
        value: JSONObject, system: String?, stale: Boolean, now: Instant,
        fallbackTime: Instant? = null, fallbackAccuracy: Double? = null,
    ): CloudFix? {
        val (latitude, longitude) = validatedPair(value.text("latitude"), value.text("longitude")) ?: return null
        val (lat, lon) = when (system) {
            "1" -> latitude to longitude
            "2" -> Coordinates.bd09ToWgs84(latitude, longitude)
            else -> Coordinates.gcj02ToWgs84(latitude, longitude)
        }
        if (!Coordinates.valid(lat, lon)) return null
        val observed = parseTime(value.text("time") ?: value.text("currentTime")) ?: fallbackTime
        val accuracy = value.text("accuracy")?.toDoubleOrNull().validAccuracy() ?: fallbackAccuracy
        return CloudFix(lat, lon, accuracy, observed, stale || old(observed, now))
    }

    private fun validatedPair(latText: String?, lonText: String?): Pair<Double, Double>? {
        val lat = latText?.toDoubleOrNull() ?: return null
        val lon = lonText?.toDoubleOrNull() ?: return null
        return (lat to lon).takeIf { Coordinates.valid(lat, lon) && !(lat == 0.0 && lon == 0.0) }
    }

    internal fun parseTime(raw: String?): Instant? {
        if (raw == null) return null
        val epoch = raw.toDoubleOrNull()
        if (epoch != null) {
            if (!epoch.isFinite() || epoch <= 0.0 || epoch >= 253402300800000.0) return null
            return Instant.ofEpochMilli((if (epoch > 1e11) epoch else epoch * 1000).toLong())
        }
        return runCatching { Instant.parse(raw) }.getOrNull()
    }

    private fun old(time: Instant?, now: Instant): Boolean = time?.isBefore(now.minusSeconds(sixHours)) == true
    private fun percentage(s: String): Int? = s.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }?.toInt()
    private fun Double?.validAccuracy(): Double? = this?.takeIf { it.isFinite() && it > 0.0 }
}

internal object Coordinates {
    fun valid(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0

    fun gcj02ToWgs84(lat: Double, lon: Double): Pair<Double, Double> {
        if (lon <= 73.66 || lon >= 135.05 || lat <= 3.86 || lat >= 53.55) return lat to lon
        val x = lon - 105.0
        val y = lat - 35.0
        val common = (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        val dLat = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x)) + common +
            (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0 +
            (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        val dLon = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x)) + common +
            (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0 +
            (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        val radius = 6378245.0
        val eccentricity = 0.00669342162296594323
        val phi = lat / 180.0 * PI
        val magic = 1.0 - eccentricity * sin(phi) * sin(phi)
        return (lat - dLat * 180.0 / (radius * (1 - eccentricity) / (magic * sqrt(magic)) * PI)) to
            (lon - dLon * 180.0 / (radius / sqrt(magic) * cos(phi) * PI))
    }

    fun bd09ToWgs84(lat: Double, lon: Double): Pair<Double, Double> {
        val x = lon - 0.0065
        val y = lat - 0.006
        val factor = PI * 3000.0 / 180.0
        val z = hypot(x, y) - 0.00002 * sin(y * factor)
        val theta = atan2(y, x) - 0.000003 * cos(x * factor)
        return gcj02ToWgs84(z * sin(theta), z * cos(theta))
    }
}
