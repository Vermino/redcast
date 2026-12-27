package com.oak404.redcast

import com.oak404.redcast.data.Release
import com.oak404.redcast.data.UpdateRejected
import com.oak404.redcast.data.Updates
import com.oak404.redcast.data.checksumFor
import com.oak404.redcast.data.isNewer
import com.oak404.redcast.data.parseRelease
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

class UpdatesTest {

    private val server = MockWebServer()

    @After
    fun stop() = server.shutdown()

    private fun releaseJson(tag: String = "v1.3", vararg assets: String = arrayOf("redcast-1.3.apk")) = JSONObject()
        .put("tag_name", tag)
        .put("body", "Faster casting")
        .put(
            "assets",
            JSONArray().also { array ->
                assets.forEach { array.put(JSONObject().put("name", it).put("browser_download_url", "https://x/$it").put("size", 10)) }
            },
        )

    @Test
    fun readsTheVersionNotesAndApk() {
        val release = parseRelease(releaseJson())!!
        assertEquals("1.3", release.version)
        assertEquals("Faster casting", release.notes)
        assertEquals("https://x/redcast-1.3.apk", release.apkUrl)
        assertEquals(10, release.apkBytes)
    }

    @Test
    fun aReplyThatIsntAReleaseIsAnErrorNotACrash(): Unit = runBlocking {
        // What a captive portal sends back: 200, and a page of its own.
        server.enqueue(MockResponse().setBody("<html>Sign in to the Wi-Fi</html>"))
        server.start()
        try {
            Updates(OkHttpClient(), server.url("/latest").toString()).latest()
            fail("expected an IOException")
        } catch (_: IOException) {
        }
    }

    @Test
    fun ignoresDraftsPrereleasesAndReleasesWithoutAnApk() {

        assertNull(parseRelease(releaseJson().put("draft", true)))
        assertNull(parseRelease(releaseJson().put("prerelease", true)))
        assertNull(parseRelease(releaseJson("v1.3", "notes.txt")))
    }

    @Test
    fun comparesVersionsByNumberNotText() {
        assertTrue(isNewer("1.10", "1.9"))
        assertTrue(isNewer("1.2.1", "1.2"))
        assertTrue(isNewer("v2.0", "1.9.9"))
        assertFalse(isNewer("1.2", "1.2"))
        assertFalse(isNewer("1.2", "1.2.0"))
        assertFalse(isNewer("1.1", "1.2"))
    }

    @Test
    fun noReleaseYetIsNotAnError(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(Updates(OkHttpClient(), server.url("/latest").toString()).latest())
    }

    @Test
    fun picksUpTheChecksumsFileAndTheApkName() {
        val release = parseRelease(releaseJson("v1.3", "redcast-1.3.apk", "SHA256SUMS"))!!
        assertEquals("redcast-1.3.apk", release.apkName)
        assertEquals("https://x/SHA256SUMS", release.checksumsUrl)
        assertNull(parseRelease(releaseJson())!!.checksumsUrl)
    }

    @Test
    fun readsSha256sumLinesInTextAndBinaryMode() {
        val text = "${"ab".repeat(32)}  redcast-1.3.apk\n"
        val binary = "${"AB".repeat(32)} *redcast-1.3.apk\r\n"
        val expected = ByteArray(32) { 0xab.toByte() }
        assertArrayEquals(expected, checksumFor(text, "redcast-1.3.apk"))
        assertArrayEquals(expected, checksumFor(binary, "redcast-1.3.apk"))
        assertNull(checksumFor(text, "redcast-1.4.apk"))
        assertNull(checksumFor("not a checksum file", "redcast-1.3.apk"))
        // Two different digests for the same name: neither can be trusted.
        assertNull(checksumFor(text + "${"cd".repeat(32)}  redcast-1.3.apk\n", "redcast-1.3.apk"))
    }

    /** Serves [apk] at /redcast-1.3.apk and [sums] (when given) at /SHA256SUMS. */
    private fun serve(apk: String, sums: String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/redcast-1.3.apk" -> MockResponse().setBody(apk)
                "/SHA256SUMS" -> if (sums != null) MockResponse().setBody(sums) else MockResponse().setResponseCode(404)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    private fun sumsFor(content: String, name: String = "redcast-1.3.apk") =
        MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
            .joinToString("") { "%02x".format(it) } + "  $name\n"

    private fun release(withChecksum: Boolean = true, bytes: Long = 10) = Release(
        "1.3", "", server.url("/redcast-1.3.apk").toString(), bytes,
        checksumsUrl = if (withChecksum) server.url("/SHA256SUMS").toString() else null,
    )

    private fun tempDir(): File = Files.createTempDirectory("updates").toFile()

    @Test
    fun downloadsWithProgressWhenTheChecksumMatches(): Unit = runBlocking {
        serve("0123456789", sumsFor("0123456789"))
        val dir = tempDir()
        val progress = mutableListOf<Float>()
        val file = Updates(OkHttpClient()).download(release(), dir) { progress += it }
        assertEquals("0123456789", file.readText())
        assertEquals(1f, progress.last())
        dir.deleteRecursively()
    }

    @Test
    fun anApkWhoseHashDoesNotMatchIsDeletedAndRefused(): Unit = runBlocking {
        // Same size as the published file, different bytes: a swapped or corrupted download.
        serve("9876543210", sumsFor("0123456789"))
        val dir = tempDir()
        try {
            Updates(OkHttpClient()).download(release(), dir) {}
            fail("expected the download to be refused")
        } catch (e: UpdateRejected) {
            assertEquals(Updates.MISMATCH, e.message)
            assertTrue(dir.listFiles().isNullOrEmpty())
        }
        dir.deleteRecursively()
    }

    @Test
    fun aReleaseWithoutAChecksumIsRefusedBeforeDownloading(): Unit = runBlocking {
        serve("0123456789", sums = null)
        val dir = tempDir()
        try {
            Updates(OkHttpClient()).download(release(withChecksum = false), dir) {}
            fail("expected the release to be refused")
        } catch (e: UpdateRejected) {
            assertEquals(Updates.NO_CHECKSUM, e.message)
            assertEquals(0, server.requestCount)
            assertTrue(dir.listFiles().isNullOrEmpty())
        }
        dir.deleteRecursively()
    }

    @Test
    fun aChecksumFileThatDoesNotListTheApkIsRefused(): Unit = runBlocking {
        serve("0123456789", sumsFor("0123456789", name = "something-else.apk"))
        val dir = tempDir()
        try {
            Updates(OkHttpClient()).download(release(), dir) {}
            fail("expected the release to be refused")
        } catch (e: UpdateRejected) {
            assertEquals(Updates.UNLISTED, e.message)
            assertTrue(dir.listFiles().isNullOrEmpty())
        }
        dir.deleteRecursively()
    }

    @Test
    fun aShortDownloadIsRejected(): Unit = runBlocking {
        serve("01234", sumsFor("0123456789"))
        val dir = tempDir()
        try {
            Updates(OkHttpClient()).download(release(), dir) {}
            fail("expected a failure")
        } catch (_: IOException) {
            assertTrue(dir.listFiles().isNullOrEmpty())
        }
        dir.deleteRecursively()
    }
}
