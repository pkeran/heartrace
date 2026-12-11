package app.freebudsfinder.screen

import app.freebudsfinder.cloud.CloudDevice
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.CloudReport
import app.freebudsfinder.cloud.PART_CASE
import app.freebudsfinder.cloud.PART_LEFT
import app.freebudsfinder.cloud.PartReading
import app.freebudsfinder.local.TrackedBuds
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LocationFocusTest {
    private val phoneFix = CloudFix(51.5, -0.12, 12.0, Instant.EPOCH, true)
    private val cloudFix = CloudFix(51.6, -0.13, 25.0, Instant.EPOCH, true)
    private val local = TrackedBuds("02:00:00:00:00:01", "HUAWEI FreeBuds Pro 4", phoneFix)
    private val cloud = CloudDevice("synthetic-id", local.name, "FreeBuds Pro 4", 9, "1", true, true, CloudReport())
    private val report = CloudReport(mapOf(PART_CASE to PartReading(cloudFix, null)))

    @Test fun identicalNamesDoNotMergeUnlinkedDevices() {
        val devices = finderDevices(listOf(local), listOf(cloud))
        assertEquals(2, devices.size)
        assertNull(devices[0].cloud)
        assertNull(devices[1].local)
        assertNotEquals(devices[0].key, devices[1].key)
    }

    @Test fun explicitCloudIdLinksEvenWhenNamesDiffer() {
        val linked = local.copy(name = "我的耳机", cloudId = cloud.id)
        val choices = finderDevices(listOf(linked), listOf(cloud))
        assertEquals(1, choices.size)
        assertSame(cloud, choices.single().cloud)
        assertEquals("我的耳机", choices.single().name)
    }

    @Test fun defaultsToAvailableCloudFix() {
        val focus = LocationFocus(FinderDevice(local, cloud), report, null, null)
        assertEquals(LocationSource.CLOUD, focus.source)
        assertEquals(PART_CASE, focus.part)
        assertSame(cloudFix, focus.fix)
    }

    @Test fun phoneSourceKeepsItsOwnRecordWhenCloudFixExists() {
        val focus = LocationFocus(FinderDevice(local, cloud), report, LocationSource.PHONE, PART_CASE)
        assertEquals(LocationSource.PHONE, focus.source)
        assertSame(phoneFix, focus.fix)
    }

    @Test fun explicitCloudSourceDoesNotSubstitutePhoneRecordWhenNoReport() {
        val focus = LocationFocus(FinderDevice(local, cloud), CloudReport(), LocationSource.CLOUD, null)
        assertEquals(LocationSource.CLOUD, focus.source)
        assertNull(focus.fix)
    }

    @Test fun selectedCaseDoesNotSubstituteLeftEarLocation() {
        val onlyLeft = CloudReport(mapOf(PART_LEFT to PartReading(cloudFix, null)))
        val focus = LocationFocus(FinderDevice(null, cloud), onlyLeft, null, PART_CASE)
        assertEquals(PART_CASE, focus.part)
        assertNull(focus.fix)
        val default = LocationFocus(FinderDevice(null, cloud), onlyLeft, null, null)
        assertEquals(PART_LEFT, default.part)
        assertSame(cloudFix, default.fix)
    }

    @Test fun signOutFallsBackToExplicitlyLabeledPhoneSource() {
        val choices = finderDevices(listOf(local.copy(cloudId = cloud.id)), emptyList())
        val focus = LocationFocus(choices.single(), null, LocationSource.CLOUD, PART_CASE)
        assertEquals(LocationSource.PHONE, focus.source)
        assertSame(phoneFix, focus.fix)
    }
}
