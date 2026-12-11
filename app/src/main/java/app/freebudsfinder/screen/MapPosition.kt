package app.freebudsfinder.screen

import app.freebudsfinder.cloud.Coordinates
import java.util.Locale
import kotlin.math.cos

internal class MapPosition(val latitude: Double, val longitude: Double, val accuracy: Double?) {
    init { require(Coordinates.valid(latitude, longitude)) }

    private val lat = number(latitude)
    private val lon = number(longitude)

    val coordinateLabel: String get() = "$lat, $lon"
    fun geoUri(): String = "geo:$lat,$lon?q=$lat,$lon"
    fun osmPage(): String = "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon"

    fun osmEmbed(): String {
        val reach = ((accuracy?.takeIf { it.isFinite() && it > 0 } ?: 75.0) * 3).coerceIn(200.0, 10_000.0)
        val viewLat = latitude.coerceIn(-85.0, 85.0)
        val dy = reach / 111_320.0
        val dx = dy / cos(Math.toRadians(viewLat)).coerceAtLeast(0.08)
        val bounds = listOf((longitude - dx).coerceAtLeast(-180.0), viewLat - dy,
            (longitude + dx).coerceAtMost(180.0), viewLat + dy).joinToString("%2C", transform = ::number)
        return "https://www.openstreetmap.org/export/embed.html?bbox=$bounds&layer=mapnik&marker=$lat%2C$lon"
    }

    private fun number(value: Double) = String.format(Locale.ROOT, "%.6f", value)
}
