package app.freebudsfinder.cloud

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class CloudParserTest {
    private val now = Instant.parse("2026-12-11T14:00:00Z")

    @Test fun separatesBothEarbudsAndCaseAndPrefersNativeWgs() {
        val reply = JSONObject().put("exeResult", 900).put("cptLocateInfoList", JSONArray()
            .put(JSONObject().put("cptList", 0).put("batteryStatus", "{\"percentage\":\"74\"}"))
            .put(JSONObject().put("cptList", "1").put("coordinateInfoList", JSONArray()
                .put(fix(39.915, 116.405, "2").toString())
                .put(fix(39.90872, 116.39748).toString())).put("batteryStatus", JSONObject().put("percentage", 58)))
            .put(JSONObject().put("cptList", 2).put("coordinateInfoList", JSONArray().put(fix(39.909, 116.398)))))

        val report = CloudParser.report(reply, earbuds = true, now = now)
        assertEquals(setOf(PART_CASE, PART_LEFT, PART_RIGHT), report.parts.keys)
        assertNull(report.parts.getValue(PART_CASE).fix)
        assertEquals(74, report.parts.getValue(PART_CASE).battery?.percent)
        assertTrue(checkNotNull(report.parts.getValue(PART_CASE).battery).stale)
        val left = checkNotNull(report.parts.getValue(PART_LEFT).fix)
        assertEquals(39.90872, left.latitude, 1e-9)
        assertEquals(116.39748, left.longitude, 1e-9)
        assertEquals(13.5, left.accuracy!!, 1e-9)
        assertEquals(now, left.reportedAt)
        assertTrue(left.cached)
        assertEquals(116.398, report.parts.getValue(PART_RIGHT).fix!!.longitude, 1e-9)
    }

    @Test fun handlesTopLevelAndNestedEncodings() {
        val info = JSONObject().put("latitude_WGS", "51.500729").put("longitude_WGS", "-0.124625")
            .put("coordinateInfo", fix(51.0, -1.0).toString()).put("battery", "0")
        val report = CloudParser.report(JSONObject().put("locateInfo", info.toString()), false, now = now)
        val main = report.parts.getValue(PART_MAIN)
        assertEquals(51.500729, main.fix!!.latitude, 1e-9)
        assertFalse(main.fix!!.cached)
        assertEquals(now, main.fix!!.reportedAt)
        assertEquals(0, main.battery!!.percent)
    }

    @Test fun normalizesGcjAndBdCoordinates() {
        val (aLat, aLon) = Coordinates.gcj02ToWgs84(39.909821, 116.403724)
        val (bLat, bLon) = Coordinates.bd09ToWgs84(39.916166, 116.410088)
        assertEquals(39.90842, aLat, 0.0001)
        assertEquals(116.39748, aLon, 0.0001)
        assertEquals(aLat, bLat, 0.0002)
        assertEquals(aLon, bLon, 0.0002)
        assertEquals(51.5 to -0.124, Coordinates.gcj02ToWgs84(51.5, -0.124))
    }

    @Test fun rejectsInvalidCoordinatesAndAccuracyWithoutDroppingBattery() {
        val part = JSONObject().put("cptList", "1").put("batteryStatus", JSONObject().put("percentage", "60"))
            .put("coordinateInfoList", JSONArray().put(fix(91.0, 0.0)).put(fix(0.0, 0.0)).put(fix(12.0, 181.0)))
        val payload = JSONObject().put("cptLocateInfoList", JSONArray().put(part))
        val report = CloudParser.report(payload, true, now = now)
        assertFalse(report.hasFix)
        assertEquals(60, report.parts.getValue(PART_LEFT).battery?.percent)
        part.put("coordinateInfoList", JSONArray().put(fix(25.0, 121.0).put("accuracy", "Infinity")))
        assertNull(CloudParser.report(payload, true, now = now).parts.getValue(PART_LEFT).fix!!.accuracy)
    }

    @Test fun retainsPreviousPartWithoutFakingTimeOrOverwritingWithOlderPoint() {
        val newer = CloudFix(28.0, 29.0, 15.0, now, cached = false)
        val older = CloudFix(36.0, 37.0, 20.0, now.minusSeconds(300), cached = true)
        val previous = CloudReport(mapOf(PART_LEFT to PartReading(newer, CloudBattery(90, false)), PART_RIGHT to PartReading(newer, null)))
        val updated = CloudReport(mapOf(PART_LEFT to PartReading(older, null))).retainingPrevious(previous)
        assertEquals(now, updated.parts.getValue(PART_LEFT).fix!!.reportedAt)
        assertEquals(28.0, updated.parts.getValue(PART_LEFT).fix!!.latitude, 1e-9)
        assertTrue(updated.parts.getValue(PART_RIGHT).fix!!.cached)
        assertTrue(updated.parts.getValue(PART_LEFT).battery!!.stale)
    }

    @Test fun preservesOriginalReportTimeAndMarksOldReport() {
        val time = now.minusSeconds(7 * 3600L)
        val head = JSONObject().put("coordinateInfo", fix(21.0, 22.0).put("time", time.epochSecond))
        val old = CloudParser.report(JSONObject().put("locateInfo", head), false, now = now).parts.getValue(PART_MAIN).fix!!
        assertEquals(time, old.reportedAt)
        assertTrue(old.cached)
        assertNull(CloudParser.parseTime("Infinity"))
        assertEquals(now, CloudParser.parseTime(now.toEpochMilli().toString()))
        assertEquals(now, CloudParser.parseTime(now.toString()))
    }

    @Test fun picksMostRecentCoordinateBeforeConsideringTheSystem() {
        val earliest = fix(21.0, 22.0).put("time", now.minusSeconds(60).epochSecond)
        val newest = fix(24.0, 25.0, system = "0")
        val box = JSONObject().put("cptList", 0).put("coordinateInfoList", JSONArray().put(newest).put(earliest))
        val result = CloudParser.report(JSONObject().put("cptLocateInfoList", JSONArray().put(box)), true, now = now)
        assertEquals(24.0, result.parts.getValue(PART_CASE).fix!!.latitude, 1e-9)
    }

    @Test fun recognizesRenamedFreeBudsAndNumericComponentIds() {
        val js = JSONObject().put("deviceId", "device_fixture").put("deviceAliasName", "工作用").put("perDeviceType", 1)
            .put("model", "HUAWEI FreeBuds Pro 4").put("capability", JSONArray().put("bell"))
        val parsed = checkNotNull(CloudParser.device(js))
        assertEquals("工作用", parsed.name)
        assertTrue(parsed.isEarbuds)
        assertTrue(parsed.isPro4)
        assertTrue(parsed.hasBell)
        assertFalse(isFreeBudsPro4("FreeBuds Pro 40"))
        assertNull(CloudParser.device(JSONObject()))
    }

    private fun fix(lat: Double, lon: Double, system: String = "1") = JSONObject().put("latitude", lat)
        .put("longitude", lon).put("sysType", system).put("time", now.toEpochMilli()).put("accuracy", "13.5")
}
