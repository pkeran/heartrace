package app.freebudsfinder.local

import app.freebudsfinder.cloud.CloudFix
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TrackedBudsTest {
    private val now = Instant.parse("2026-12-12T01:00:00Z")
    private val device = TrackedBuds("02:00:00:00:00:01", "改名后的耳机")

    @Test fun persistsIdentityNameCloudLinkAndObservation() {
        val fix = CloudFix(51.5, -0.124, 12.5, now, true)
        val saved = device.copy(lastSeen = fix, cloudId = "synthetic-cloud-id")
        val restored = TrackedBudsCodec.decode(TrackedBudsCodec.encode(listOf(saved))).single()
        assertEquals(device.address, restored.address)
        assertEquals(device.name, restored.name)
        assertEquals(saved.cloudId, restored.cloudId)
        assertEquals(now, restored.lastSeen?.reportedAt)
        assertEquals(51.5, restored.lastSeen!!.latitude, 1e-9)
        assertTrue(restored.lastSeen!!.cached)
    }

    @Test fun rejectsBadRowsAndMalformedPositions() {
        assertTrue(TrackedBudsCodec.decode("not JSON").isEmpty())
        val rows = """[{"address":"invalid","name":"bad"},{"address":"02:00:00:00:00:01","name":"fixture","lastSeen":{"lat":91,"lon":2,"time":"$now"}}]"""
        val result = TrackedBudsCodec.decode(rows)
        assertEquals(1, result.size)
        assertNull(result.single().lastSeen)
    }

    @Test fun rejectsStaleFutureAndTimelessLocationReadings() {
        for (time in listOf(now.minusSeconds(46), now.plusSeconds(6), null)) {
            assertNull(TrackedBudsCodec.updateSeen(device, CloudFix(51.5, -0.124, 15.0, time, true), now).lastSeen)
        }
        val fresh = TrackedBudsCodec.updateSeen(device, CloudFix(51.5, -0.124, 15.0, now, true), now)
        assertEquals(now, fresh.lastSeen?.reportedAt)
        val older = TrackedBudsCodec.updateSeen(fresh, CloudFix(51.4, -0.124, 15.0, now.minusSeconds(1), true), now)
        assertEquals(now, older.lastSeen?.reportedAt)
    }

    @Test fun deduplicatesByDeviceIdentityWithoutMergingNames() {
        val second = device.copy(address = "02:00:00:00:00:02")
        val restored = TrackedBudsCodec.decode(TrackedBudsCodec.encode(listOf(device, device.copy(name = "另一名称"), second)))
        assertEquals(2, restored.size)
        assertEquals(setOf(device.address, second.address), restored.map { it.address }.toSet())
    }
}
