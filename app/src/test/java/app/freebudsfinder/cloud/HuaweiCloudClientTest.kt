package app.freebudsfinder.cloud

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HuaweiCloudClientTest {
    @Test fun listsAndDeduplicatesOwnDevicesAndAppliesCookieRotation() {
        val first = """{"code":"0","deviceList":[{"deviceId":"fixture1","model":"HUAWEI FreeBuds Pro 4","deviceType":9}]}"""
        val second = """{"code":0,"deviceList":[{"deviceId":"fixture1"},{"deviceId":"fixture2","perDeviceType":"1"}]}"""
        val transport = ScriptedTransport(PortalResponse(200, first, listOf("JSESSIONID=rotated_fixture; Secure; Path=/")), reply(second))
        val client = client(transport)
        val devices = client.devices()
        assertEquals(listOf("fixture1", "fixture2"), devices.map { it.id })
        assertEquals(listOf(2, 1), transport.requests.map { it.body!!.getInt("tabLocation") })
        assertEquals("csrf_fixture", transport.requests[0].headers["CSRFToken"])
        assertEquals(HUAWEI_ORIGIN, transport.requests[0].headers["Origin"])
        assertTrue(transport.requests[1].headers.getValue("Cookie").contains("JSESSIONID=rotated_fixture"))
    }

    @Test fun performsLocateAndPollsSequenceWhileWaiting() {
        val transport = ScriptedTransport(ok(), reply("""{"code":1}"""), reply("""{
            "code":0,"exeResult":0,"cptLocateInfoList":[{"cptList":"0","coordinateInfoList":[{
                 "latitude":35.69,"longitude":139.69,"sysType":1,"accuracy":25
            }]}]}
        """.trimIndent()))
        val outcome = client(transport).locate(device())
        assertTrue(outcome.report.hasFix)
        assertEquals(35.69, outcome.report.parts.getValue(PART_CASE).fix!!.latitude, 1e-8)
        assertEquals(listOf("/findDevice/locate", "/findDevice/queryLocateResult", "/findDevice/queryLocateResult"), transport.requests.map { it.path })
        assertEquals(listOf(0, 1), transport.requests.drop(1).map { it.body!!.getInt("sequence") })
        assertTrue(transport.requests.all { it.body!!.getString("deviceId") == "fixture" })
    }

    @Test fun distinguishesOfflineFromExpiredSession() {
        val rejected = reply("""{"code":990}""")
        val offline = client(ScriptedTransport(rejected, ok())).locate(device())
        assertFalse(offline.report.hasFix)
        assertThrows(CloudAuthException::class.java) { client(ScriptedTransport(rejected, rejected)).locate(device()) }
    }

    @Test fun retainsBatteryWhenCoordinatesAreMissing() {
        val response = reply("""{"code":0,"exeResult":"900","cptLocateInfoList":[{"cptList":2,"batteryStatus":{"percentage":31}}]}""")
        val outcome = client(ScriptedTransport(ok(), response)).locate(device())
        assertFalse(outcome.report.hasFix)
        assertEquals(31, outcome.report.parts.getValue(PART_RIGHT).battery!!.percent)
        assertTrue(outcome.report.parts.getValue(PART_RIGHT).battery!!.stale)
    }

    @Test fun pollingDeadlineIsBounded() {
        val transport = ScriptedTransport(ok(), *Array(15) { reply("""{"code":1}""") })
        var now = 0L
        val testClient = HuaweiCloudClient(session(), transport, { now }, { now += it })
        val outcome = testClient.locate(device())
        assertTrue(outcome.status.contains("超时"))
        assertFalse(outcome.report.hasFix)
        assertEquals(16, transport.requests.size)
        assertEquals(30_000L, now)
    }

    @Test fun validatesRingCapabilityAndCooldownButAllowsStop() {
        val transport = ScriptedTransport(ok(), ok())
        val client = client(transport)
        assertThrows(CloudException::class.java) { client.ring(device(false), false) }
        client.ring(device(), false)
        assertThrows(CloudException::class.java) { client.ring(device(), false) }
        client.ring(device(), true)
        assertEquals(listOf("/findDevice/portalBellReq", "/findDevice/portalStopBellReq"), transport.requests.map { it.path })
        assertEquals("0", transport.requests[0].headers["x-hw-framework-type"])
    }

    @Test fun rejectsRedirectsAndLoginPagesWithoutSendingFollowup() {
        for (response in listOf(PortalResponse(302, ""), reply("<html>login</html>"), PortalResponse(403, ""))) {
            val transport = ScriptedTransport(response)
            assertThrows(CloudAuthException::class.java) { client(transport).devices() }
            assertEquals(1, transport.requests.size)
        }
    }

    @Test fun rejectsAccountChangeInSetCookie() {
        val transport = ScriptedTransport(PortalResponse(200, """{"code":0}""", listOf("USER_ID=other_fixture; Path=/")))
        assertThrows(CloudAuthException::class.java) { client(transport).devices() }
        assertEquals(1, transport.requests.size)
    }

    @Test fun temporaryHttpErrorsAreNotClassifiedAsExpiredSessions() {
        val error = assertThrows(CloudException::class.java) { client(ScriptedTransport(PortalResponse(429, ""))).devices() }
        assertFalse(error is CloudAuthException)
        assertTrue(error.message!!.contains("429"))
    }

    @Test fun validatesCookieHeaderAndRejectsLineInjection() {
        assertNotNull(PortalSession.fromHeader("Cookie: uid=fixture; csrf_token=fixture; hwwafsesid=fixture"))
        assertNull(PortalSession.fromHeader("JSESSIONID=fixture;USER_ID=fixture"))
        assertNull(PortalSession.fromHeader("$cookie\nInjected: value"))
        val session = session()
        session.absorb(listOf("JSESSIONID=other_fixture; Domain=other.invalid; Path=/"))
        assertTrue(session.header().contains("JSESSIONID=session_fixture"))
        session.absorb(listOf("JSESSIONID=; Max-Age=0"))
        assertFalse(session.isUsable)
    }

    private val cookie = "JSESSIONID=session_fixture; USER_ID=account_fixture; CSRFToken=csrf_fixture"
    private fun session() = checkNotNull(PortalSession.fromHeader(cookie))
    private fun device(bell: Boolean = true) = CloudDevice("fixture", "FreeBuds Pro 4", "FreeBuds Pro 4", 9, "1", true, bell, CloudReport())
    private fun ok() = reply("""{"code":0}""")
    private fun reply(body: String) = PortalResponse(200, body)
    private fun client(transport: ScriptedTransport) = HuaweiCloudClient(session(), transport, { 0L }, {})

    private class ScriptedTransport(vararg steps: PortalResponse) : PortalTransport {
        private val remaining = ArrayDeque(steps.toList())
        val requests = mutableListOf<PortalRequest>()

        override fun send(request: PortalRequest): PortalResponse {
            requests.add(request)
            return remaining.removeFirst()
        }
    }
}
