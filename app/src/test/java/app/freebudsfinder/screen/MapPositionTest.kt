package app.freebudsfinder.screen

import org.junit.Assert.*
import org.junit.Test

class MapPositionTest {
    @Test fun constructsCoordinateOrderForGeoAndOpenStreetMap() {
        val position = MapPosition(51.5, -0.124, 25.0)
        assertEquals("51.500000, -0.124000", position.coordinateLabel)
        assertEquals("geo:51.500000,-0.124000?q=51.500000,-0.124000", position.geoUri())
        assertTrue(position.osmEmbed().startsWith("https://www.openstreetmap.org/export/embed.html?bbox="))
        assertTrue(position.osmEmbed().endsWith("&layer=mapnik&marker=51.500000%2C-0.124000"))
    }

    @Test fun rejectsInvalidCoordinates() {
        assertThrows(IllegalArgumentException::class.java) { MapPosition(Double.NaN, -0.124, 15.0) }
        assertThrows(IllegalArgumentException::class.java) { MapPosition(90.1, 180.1, null) }
    }
}
