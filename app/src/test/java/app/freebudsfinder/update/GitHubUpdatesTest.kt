package app.freebudsfinder.update

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI

class GitHubUpdatesTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun comparesVersionComponentsNumerically() {
        val transport = responses(latest(), releaseMetadata())
        assertEquals("0.10.0", client(transport).check("0.2.9")?.version.toString())
        assertEquals(listOf("$releasesUrl/latest", manifestUrl), transport.uris.map(URI::toString))
        assertNull(client(responses(latest())).check("0.10.0"))
        assertNull(client(responses(latest())).check("1.0.0"))
        assertNull(ReleaseVersion.parse("0.010.0"))
        assertNull(ReleaseVersion.parse("0.10.0-rc.1"))
    }

    @Test fun requiresReleaseManifestWithMatchingVersionSizeAndChecksum() {
        for ((field, invalid) in listOf("version" to "0.10.1", "sha256" to "", "bytes" to 0,
            "bytes" to (64L * 1024 * 1024 + 1))) {
            assertThrows(UpdateProblem::class.java) { client(responses(latest(), json(metadata().put(field, invalid)))).check("0.1.0") }
        }
    }

    @Test fun acceptsOnlyStableTagRedirectsInTheConfiguredRepository() {
        for (target in listOf("https://github.com/other/freebuds-finder/releases/tag/v0.10.0", "$releasesUrl/tag/v0.10.0-rc.1",
            "$releasesUrl/tag/v0.10.0?unexpected=1", "https://example.invalid/tag/v0.10.0")) {
            val transport = responses(ReleaseHttpResponse(302, target))
            assertThrows(UpdateProblem::class.java) { client(transport).check("0.2.0") }
            assertEquals(1, transport.uris.size)
        }
    }

    @Test fun usesRestrictedCdnRedirectAndChecksExactFile() {
        val transport = responses(latest(), ReleaseHttpResponse(302, cdn), releaseMetadata(), ReleaseHttpResponse(302, cdn), apk(sample))
        val client = client(transport)
        val release = checkNotNull(client.check("0.2.0"))
        val destination = files.newFile()
        val progress = mutableListOf<Int>()
        client.download(release, destination) { progress.add(it) }
        assertArrayEquals(sample, destination.readBytes())
        assertEquals(listOf(manifestUrl, cdn, apkUrl, cdn), transport.uris.drop(1).map(URI::toString))
        assertEquals(100, progress.last())
    }

    @Test fun rejectsUntrustedRedirectsWithoutContactingTheTarget() {
        for (location in listOf("http://release-assets.githubusercontent.com/fake", "https://release-assets.githubusercontent.com.other.invalid/fake",
            "https://github.com/another/project/releases/download/v0.10.0/file.apk", "https://evil@release-assets.githubusercontent.com/fake")) {
            val transport = responses(latest(), releaseMetadata(), ReleaseHttpResponse(302, location))
            val client = client(transport)
            val target = File(files.root, "outside.apk")
            assertThrows(UpdateProblem::class.java) { client.download(checkNotNull(client.check("0.2.0")), target) }
            assertEquals(3, transport.uris.size)
            assertFalse(target.exists())
        }
    }

    @Test fun rejectsTruncatedOversizedOrTamperedBytes() {
        for (bytes in listOf(sample.copyOf(2), sample + byteArrayOf(48), "923456789".toByteArray())) {
            val client = client(responses(latest(), releaseMetadata(), apk(bytes)))
            val download = files.newFile()
            assertThrows(UpdateProblem::class.java) { client.download(checkNotNull(client.check("0.2.0")), download) }
            assertFalse(download.exists())
        }
    }

    @Test fun handlesApiErrorsAndBoundsMetadataReads() {
        val limit = assertThrows(UpdateProblem::class.java) { client(responses(ReleaseHttpResponse(429))).check("0.2.0") }
        assertTrue(limit.message!!.contains("限制"))
        val missing = assertThrows(UpdateProblem::class.java) { client(responses(ReleaseHttpResponse(404))).check("0.2.0") }
        assertTrue(missing.message!!.contains("暂未发布"))
        val big = assertThrows(UpdateProblem::class.java) {
            client(responses(latest(), ReleaseHttpResponse(200, body = ByteArrayInputStream(ByteArray(512 * 1024 + 1))))).check("0.2.0")
        }
        assertTrue(big.message!!.contains("大小限制"))
    }

    private fun metadata() = JSONObject().put("version", "0.10.0").put("notes", "Changelog")
        .put("bytes", sample.size).put("sha256", digest)
    private fun latest() = ReleaseHttpResponse(302, "$releasesUrl/tag/v0.10.0")
    private fun releaseMetadata() = json(metadata())
    private fun json(payload: JSONObject) = ReleaseHttpResponse(200, body = payload.toString().byteInputStream())
    private fun apk(bytes: ByteArray) = ReleaseHttpResponse(200, body = ByteArrayInputStream(bytes))
    private fun client(transport: ReleaseTransport) = GitHubUpdates("example/freebuds-finder", transport)
    private fun responses(vararg responses: ReleaseHttpResponse) = ScriptedTransport(responses.toList())

    private class ScriptedTransport(responses: List<ReleaseHttpResponse>) : ReleaseTransport {
        private val pending = ArrayDeque(responses)
        val uris = mutableListOf<URI>()
        override fun get(uri: URI, accept: String): ReleaseHttpResponse {
            uris += uri
            return pending.removeFirst()
        }
    }

    private companion object {
        val sample = "123456789".toByteArray()
        const val digest = "15e2b0d3c33891ebb0f1ef609ec419420c20e320ce94c65fbc8c3312448eb225"
        const val releasesUrl = "https://github.com/example/freebuds-finder/releases"
        const val manifestUrl = "$releasesUrl/download/v0.10.0/FreeBudsFinder.update.json"
        const val apkUrl = "$releasesUrl/download/v0.10.0/FreeBudsFinder-0.10.0.apk"
        const val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/fixture?response-content-type=application%2Foctet-stream"
    }
}
