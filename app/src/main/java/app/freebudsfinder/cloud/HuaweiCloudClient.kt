package app.freebudsfinder.cloud

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import javax.net.ssl.HttpsURLConnection

internal const val PORTAL_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

internal open class CloudException(message: String) : Exception(message)
internal class CloudAuthException : CloudException("华为会话已失效，请重新登录。")

internal class PortalRequest(val path: String, val headers: Map<String, String>, val body: JSONObject?)
internal class PortalResponse(val status: Int, val body: String, val setCookies: List<String> = emptyList())

internal fun interface PortalTransport {
    @Throws(IOException::class)
    fun send(request: PortalRequest): PortalResponse
}

internal object HttpsPortalTransport : PortalTransport {
    override fun send(request: PortalRequest): PortalResponse {
        val connection = URL(HUAWEI_ORIGIN + request.path).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.useCaches = false
            for ((key, value) in request.headers) connection.setRequestProperty(key, value)
            if (request.body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                val data = request.body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(data.size)
                connection.outputStream.use { it.write(data) }
            }
            val status = connection.responseCode
            if (status !in 200..299) return PortalResponse(status, "")
            val body = connection.inputStream.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw IOException()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 2 * 1024 * 1024) throw IOException()
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
            val cookies = connection.headerFields.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value.asReversed() }
            return PortalResponse(status, body, cookies)
        } finally {
            connection.disconnect()
        }
    }
}

internal class LocateOutcome(val report: CloudReport, val status: String)

/** Owner-device queries ported from hotkong/ha-huawei-find-device (MIT). */
internal class HuaweiCloudClient(
    private val session: PortalSession,
    private val transport: PortalTransport = HttpsPortalTransport,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val delay: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val account = session.account
    private val lastRing = mutableMapOf<String, Long>()

    fun cookieHeader(): String = session.header()

    fun devices(): List<CloudDevice> {
        fun listBody(tab: Int) = JSONObject().put("traceId", traceId()).put("tabLocation", tab)
            .put("portalType", 0).put("deviceType", 0)
        var primary = request("/findDevice/getMobileDeviceList", listBody(2))
        if (code(primary) != 0) {
            val fallback = request("/findDevice/getMobileDeviceList", JSONObject().put("deviceType", 0))
            if (code(fallback) == 0 || code(primary) != 990) primary = fallback
        }
        if (code(primary) == 990) throw CloudAuthException()
        if (code(primary) != 0) throw CloudException("华为云未返回设备列表（代码 ${code(primary)}）。")
        val secondary = try {
            request("/findDevice/getMobileDeviceList", listBody(1)).takeIf { code(it) == 0 }
        } catch (ex: CloudAuthException) {
            throw ex
        } catch (_: CloudException) {
            null
        }
        return (asArray(primary.opt("deviceList")) + asArray(secondary?.opt("deviceList")))
            .mapNotNull { asObject(it)?.let { row -> CloudParser.device(row) } }
            .distinctBy { it.id }
    }

    fun locate(device: CloudDevice): LocateOutcome {
        val start = request("/findDevice/locate", deviceBody(device).put("cptList", ""))
        if (code(start) == 990) {
            verifySession()
            return LocateOutcome(CloudReport(), "华为云现在无法定位此设备，请查看上次位置或改用附近寻找。")
        }
        if (code(start) != 0) throw CloudException("华为云未接受定位请求（代码 ${code(start)}）。")

        val deadline = monotonicMillis() + 30_000L
        var report = CloudReport()
        var sequence = 0
        do {
            val payload = request("/findDevice/queryLocateResult", deviceBody(device)
                .put("sequence", sequence++).put("presetDevice", false))
            when (val result = code(payload)) {
                0, 1 -> {
                    val observed = CloudParser.report(payload, device.isEarbuds)
                    if (observed.parts.isNotEmpty()) report = observed.retainingPrevious(report)
                    if (report.hasFix) return LocateOutcome(report, "已读取华为云位置。")
                    if (CloudParser.executionCode(payload) in setOf("0", "900")) {
                        return LocateOutcome(report, "华为云未返回坐标。")
                    }
                }
                990 -> {
                    verifySession()
                    return LocateOutcome(report, "设备暂不可定位，华为云未返回坐标。")
                }
                else -> throw CloudException("华为云定位查询失败（代码 $result）。")
            }
            val remaining = deadline - monotonicMillis()
            if (remaining <= 0 || sequence >= 16) break
            delay(minOf(2000L, remaining))
        } while (monotonicMillis() < deadline)
        return LocateOutcome(report, "等待华为云返回坐标超时。")
    }

    fun ring(device: CloudDevice, stop: Boolean) {
        if (!device.hasBell || !device.isEarbuds) throw CloudException("华为云未声明这副耳机支持响铃。")
        val now = monotonicMillis()
        if (!stop) {
            val elapsed = lastRing[device.id]?.let { now - it } ?: 30_000L
            if (elapsed < 30_000L) throw CloudException("请在 ${(30_999L - elapsed) / 1000} 秒后再响铃。")
            lastRing[device.id] = now
        }
        val operation = if (stop) "/findDevice/portalStopBellReq" else "/findDevice/portalBellReq"
        val reply = request(operation, deviceBody(device).put("cptList", ""), bell = true)
        val result = code(reply)
        if (result == 990) {
            verifySession()
            throw CloudException("设备当前无法执行响铃操作。")
        }
        if (result != 0) throw CloudException("华为云未接受响铃操作（代码 $result）。")
    }

    private fun verifySession() {
        val reply = request("/findDevice/getMobileDeviceList", JSONObject().put("deviceType", 0))
        if (code(reply) == 990) throw CloudAuthException()
    }

    private fun deviceBody(device: CloudDevice): JSONObject = JSONObject()
        .put("traceId", traceId()).put("deviceId", device.id)
        .put("deviceType", device.deviceType).put("perDeviceType", device.perDeviceType)

    private fun request(path: String, body: JSONObject, bell: Boolean = false): JSONObject {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (!session.isUsable || account != session.account) throw CloudAuthException()
        val headers = linkedMapOf(
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to "application/json;charset=UTF-8",
            "User-Agent" to PORTAL_USER_AGENT,
            "X-Requested-With" to "XMLHttpRequest",
            "Origin" to HUAWEI_ORIGIN,
            "Referer" to HUAWEI_FIND_PAGE,
            "x-hw-framework-type" to if (bell) "0" else "web",
            "x-hw-need-location" to "1",
            "x-hw-trace-id" to traceId(),
            "Cookie" to session.header(),
            "CSRFToken" to checkNotNull(session.csrf),
            "userId" to checkNotNull(session.account),
        )
        if (bell) headers["x-hw-model"] = "noh-an00"
        val response = try {
            transport.send(PortalRequest(path, headers, body))
        } catch (_: IOException) {
            throw CloudException("连接华为云失败，请检查网络后重试。")
        }
        if (response.status in 300..399 || response.status in setOf(401, 403)) throw CloudAuthException()
        if (response.status !in 200..299) throw CloudException("华为云请求失败（HTTP ${response.status}）。")
        session.absorb(response.setCookies)
        if (!session.isUsable || account != session.account) throw CloudAuthException()
        val data = response.body.trimStart().trimStart('\uFEFF').trimStart()
        if (data.startsWith('<')) throw CloudAuthException()
        return asObject(data) ?: throw CloudException("无法识别华为云的响应，请稍后重试。")
    }

    private fun code(response: JSONObject): Int = response.text("code")?.toIntOrNull() ?: -1

    private fun traceId(): String = "01100_02_${Instant.now().epochSecond}_" +
        String.format(Locale.ROOT, "%08d", ThreadLocalRandom.current().nextInt(100_000_000))
}
