package app.freebudsfinder.update

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal class ReleaseVersion private constructor(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val versionPattern = Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")

        fun parse(text: String): ReleaseVersion? {
            val match = versionPattern.matchEntire(text) ?: return null
            val (major, minor, patch) = match.destructured
            return ReleaseVersion(major.toInt(), minor.toInt(), patch.toInt())
        }
    }
}

internal class GitHubRelease(
    val version: ReleaseVersion,
    val bytes: Long,
    val sha256: String,
    val notes: String,
)

internal class UpdateProblem(message: String) : IOException(message)

internal class ReleaseHttpResponse(
    val status: Int,
    val location: String? = null,
    val contentRange: String? = null,
    val body: InputStream? = null,
    private val disconnect: () -> Unit = {},
) : Closeable {
    override fun close() {
        try { body?.close() } finally { disconnect() }
    }
}

internal fun interface ReleaseTransport {
    fun get(uri: URI, accept: String, range: String?): ReleaseHttpResponse
}

private object GitHubHttp : ReleaseTransport {
    override fun get(uri: URI, accept: String, range: String?): ReleaseHttpResponse {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("User-Agent", "HearTrace-Android")
            if (range != null) connection.setRequestProperty("Range", "bytes=$range")
            val status = connection.responseCode
            return ReleaseHttpResponse(status, connection.getHeaderField("Location"), connection.getHeaderField("Content-Range"),
                if (status == 200 || status == 206) connection.inputStream else null, connection::disconnect)
        } catch (error: Exception) {
            connection.disconnect()
            throw error
        }
    }
}

internal class GitHubUpdates(private val repo: String, private val transport: ReleaseTransport = GitHubHttp) {
    init { require(repo.matches(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*"))) }

    val releasesPage = "https://github.com/$repo/releases"

    fun check(installedVersion: String): GitHubRelease? {
        val installed = ReleaseVersion.parse(installedVersion) ?: throw UpdateProblem("无法识别本机版本号。")
        val latest = URI("$releasesPage/latest")
        val version = transport.get(latest, "text/html", null).use {
            if (it.status == 404) throw UpdateProblem("GitHub 暂未发布正式版本。")
            if (it.status !in redirectStatus) {
                checkStatus(it.status)
                throw UpdateProblem("GitHub 未返回正式版本标签。")
            }
            val target = it.location?.let { location -> runCatching { latest.resolve(location) }.getOrNull() }
            val decoded = target?.path?.substringAfterLast('/')?.takeIf { tag -> tag.startsWith('v') }
                ?.drop(1)?.let(ReleaseVersion::parse)
            if (decoded == null || target != URI("$releasesPage/tag/v$decoded")) {
                throw UpdateProblem("GitHub 最新版本没有指向此仓库的正式标签。")
            }
            decoded
        }
        if (version <= installed) return null

        val meta = fetchAsset(assetUri(version, "HearTrace.update.json"), "application/json") { parseMetadata(readMetadata(it)) }
        if (meta.optString("version") != version.toString()) throw UpdateProblem("更新清单与 GitHub 发布标签不符。")
        val bytes = meta.optLong("bytes", -1)
        val digest = meta.optString("sha256")
        if (bytes !in 1..maxApkSize || !digest.matches(shaPattern)) throw UpdateProblem("GitHub 安装包缺少有效的大小或 SHA-256。")
        return GitHubRelease(version, bytes, digest.lowercase(Locale.ROOT), meta.optString("notes").take(1500))
    }

    fun download(release: GitHubRelease, destination: File, onProgress: (Int) -> Unit = {}) {
        try {
            downloadRanges(resolveAsset(assetUri(release.version, "HearTrace-${release.version}.apk")), destination, release, onProgress)
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    private fun <T> fetchAsset(address: URI, accept: String, consume: (InputStream) -> T): T {
        val uri = resolveAsset(address)
        transport.get(uri, accept, null).use { response ->
            checkStatus(response.status)
            return consume(response.body ?: throw UpdateProblem("GitHub 未返回下载内容。"))
        }
    }

    private fun resolveAsset(address: URI): URI {
        transport.get(address, "application/octet-stream", null).use { response ->
            if (response.status in redirectStatus) {
                val redirect = response.location?.let { runCatching { URI(it) }.getOrNull() }
                if (redirect == null || !isAssetHost(redirect)) throw UpdateProblem("GitHub 下载跳转地址不受信任。")
                return redirect
            }
            checkStatus(response.status)
            throw UpdateProblem("GitHub 未返回资产跳转。")
        }
    }

    private fun assetUri(version: ReleaseVersion, fileName: String) = URI("$releasesPage/download/v$version/$fileName")

    private fun isAssetHost(uri: URI) = uri.scheme == "https" && uri.host in cdnHosts &&
        uri.port in setOf(-1, 443) && uri.userInfo == null && uri.fragment == null

    private fun checkStatus(status: Int) {
        if (status in setOf(403, 429)) throw UpdateProblem("GitHub 暂时限制访问，请稍后重试。")
        if (status != 200) throw UpdateProblem("GitHub 请求失败（HTTP $status）。")
    }

    private fun readMetadata(body: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val size = body.read(buffer)
            if (size < 0) break
            if (output.size() + size > 512 * 1024) throw UpdateProblem("GitHub 版本信息超出大小限制。")
            output.write(buffer, 0, size)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    private fun parseMetadata(raw: String): JSONObject = try {
        JSONObject(raw)
    } catch (_: org.json.JSONException) {
        throw UpdateProblem("无法识别 GitHub 版本信息。")
    }

    private fun downloadRanges(uri: URI, file: File, release: GitHubRelease, onProgress: (Int) -> Unit) {
        val sha256 = MessageDigest.getInstance("SHA-256")
        file.outputStream().buffered().use { output ->
            var received = 0L
            while (received < release.bytes) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                val end = minOf(received + chunkBytes, release.bytes) - 1
                val range = "$received-$end"
                var chunk: ByteArray? = null
                for (attempt in 0..2) {
                    try {
                        chunk = readRange(uri, range, release.bytes, (end - received + 1).toInt())
                        break
                    } catch (error: IOException) {
                        if (Thread.currentThread().isInterrupted || error is UpdateProblem || attempt == 2) throw error
                    }
                }
                val verifiedRange = checkNotNull(chunk)
                sha256.update(verifiedRange)
                output.write(verifiedRange)
                received += verifiedRange.size
                onProgress((received * 100 / release.bytes).toInt())
            }
        }
        val actual = sha256.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        if (actual != release.sha256) throw UpdateProblem("安装包 SHA-256 校验失败。")
    }

    private fun readRange(uri: URI, range: String, total: Long, length: Int): ByteArray {
        transport.get(uri, "application/octet-stream", range).use { response ->
            if (response.status != 206 || response.contentRange != "bytes $range/$total") {
                throw UpdateProblem("GitHub 分段下载的响应范围不匹配。")
            }
            val body = response.body ?: throw UpdateProblem("GitHub 未返回安装包内容。")
            val bytes = ByteArray(length)
            var position = 0
            while (position < length) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                val size = body.read(bytes, position, length - position)
                if (size <= 0) throw UpdateProblem("安装包分段下载不完整。")
                position += size
            }
            if (body.read() != -1) throw UpdateProblem("GitHub 返回的安装包分段超过请求范围。")
            return bytes
        }
    }

    private companion object {
        const val maxApkSize = 64L * 1024 * 1024
        const val chunkBytes = 256L * 1024
        val shaPattern = Regex("[0-9a-fA-F]{64}")
        val redirectStatus = setOf(301, 302, 303, 307, 308)
        val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    }
}
