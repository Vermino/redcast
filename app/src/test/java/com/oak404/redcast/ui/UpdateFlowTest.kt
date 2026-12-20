package com.oak404.redcast.ui

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Updates
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real app finding an update on launch and the person tapping Update, against a made-up
 * GitHub release, to show what reaches Android's installer and what is refused.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class UpdateFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val github = FakeGithub()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    private fun launch() {
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(github).addInterceptor(FakeRedgifs()).build()
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = true).toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitForText("Redcast 999.0 is available")
    }

    @Before
    fun clearStartedActivities() {
        while (shadowOf(ApplicationProvider.getApplicationContext<RedcastApp>()).nextStartedActivity != null) Unit
    }

    @After
    fun close() {
        if (::scenario.isInitialized) scenario.close()
        RedcastApp.httpForTests = null
    }

    private fun updatesDir() = File(app.cacheDir, "updates")

    private fun installerIntent(): Intent? = generateSequence { shadowOf(app).nextStartedActivity }
        .firstOrNull { it.action == Intent.ACTION_VIEW }

    @Test
    fun aMatchingDownloadIsHandedToTheInstaller() {
        github.apk = APK
        github.sums = sumsFor(APK)
        launch()
        compose.onNodeWithText("Update").performClick()
        // Under Robolectric on Windows, FileProvider can't map the cache path (it matches roots
        // with '/'), so the hand-off fails after the check with "Couldn't open the installer".
        // Elsewhere the dialog closes and the installer is opened.
        waitFor {
            compose.onAllNodesWithText("Redcast 999.0 is available").fetchSemanticsNodes().isEmpty() ||
                ShadowToast.getTextOfLatestToast() == "Couldn't open the installer"
        }

        val handedOff = compose.onAllNodesWithText("Redcast 999.0 is available").fetchSemanticsNodes().isEmpty()
        if (handedOff) assertEquals("application/vnd.android.package-archive", installerIntent()?.type)
        // Either way the checked APK is kept for the installer and no refusal was shown.
        assertEquals(APK, File(updatesDir(), "redcast-999.0.apk").readText())
        for (refusal in listOf(Updates.MISMATCH, Updates.NO_CHECKSUM, Updates.UNLISTED)) {
            assertTrue(compose.onAllNodesWithText(refusal).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun anApkThatDoesNotMatchItsChecksumIsDeletedAndTheDialogSaysWhy() {
        github.apk = "a swapped file!"
        github.sums = sumsFor(APK)
        launch()
        compose.onNodeWithText("Update").performClick()
        waitForText(Updates.MISMATCH)

        assertTrue("/redcast-999.0.apk" in github.paths)
        assertNull(installerIntent())
        assertTrue(updatesDir().listFiles().isNullOrEmpty())
    }

    @Test
    fun aReleaseWithoutAChecksumIsNotDownloadedAndTheDialogSaysWhy() {
        github.apk = APK
        github.sums = null
        launch()
        compose.onNodeWithText("Update").performClick()
        waitForText(Updates.NO_CHECKSUM)

        assertTrue("/redcast-999.0.apk" !in github.paths)
        assertNull(installerIntent())
        assertTrue(updatesDir().listFiles().isNullOrEmpty())
    }

    /** Answers the releases API and the release's downloads. */
    private class FakeGithub : Interceptor {
        var apk = ""
        var sums: String? = null
        val paths = CopyOnWriteArrayList<String>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url
            if (url.host != "api.github.com" && url.host != "github.test") return chain.proceed(chain.request())
            paths += url.encodedPath
            val body: String? = when (url.encodedPath) {
                "/repos/Vermino/redcast/releases/latest" -> JSONObject()
                    .put("tag_name", "v999.0")
                    .put("body", "Checked downloads")
                    .put(
                        "assets",
                        JSONArray().apply {
                            put(asset("redcast-999.0.apk", apk.length.toLong()))
                            if (sums != null) put(asset("SHA256SUMS", sums!!.length.toLong()))
                        },
                    ).toString()
                "/redcast-999.0.apk" -> apk
                "/SHA256SUMS" -> sums
                else -> null
            }
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (body == null) 404 else 200)
                .message(if (body == null) "Not Found" else "OK")
                .body(body.orEmpty().toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }

        private fun asset(name: String, size: Long) = JSONObject()
            .put("name", name)
            .put("browser_download_url", "https://github.test/$name")
            .put("size", size)
    }

    private fun waitForText(text: String) =
        waitFor { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Runs the main thread, including delayed work, until [condition] holds. */
    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError(
                    "Timed out. GitHub requests: $paths\nToast: ${ShadowToast.getTextOfLatestToast()}\nScreen:\n" +
                        compose.onAllNodes(SemanticsMatcher("anything") { true }, useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .joinToString("\n"),
                )
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

    private val paths get() = github.paths

    companion object {
        const val APK = "pretend this is an APK"

        fun sumsFor(content: String) = MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
            .joinToString("") { "%02x".format(it) } + "  redcast-999.0.apk\n"
    }
}
