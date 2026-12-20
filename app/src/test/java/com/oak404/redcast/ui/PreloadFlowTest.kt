package com.oak404.redcast.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.Settings
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import java.time.Duration

/**
 * The real app's player and preloader against a fake RedGIFs that serves playable clips.
 *
 * Robolectric's audio output swallows sound far faster than it would play, so the tests of what is
 * fetched ahead pause the clip first, which leaves the player holding a steady buffer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class PreloadFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private val media = FakeClipFiles()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()
    private val network get() = shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)

    @Before
    fun setUp() {
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(media).addInterceptor(fake).build()
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false).toJson().toString())
            .commit()
    }

    @After
    fun close() {
        scenario?.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun tappingTheTimelineSeeksThePausedClipWithoutChangingTheFeed() {
        openTheFirstClipPaused("clipzero-mobile.mp4")
        media.letGo()
        val bar = compose.onNodeWithContentDescription("Clip timeline")
        fun progress() = bar.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        waitFor { progress() != null }
        bar.performTouchInput { click(center) }
        waitFor { (progress()?.current ?: 0f) in 0.49f..0.51f }
        compose.onNodeWithContentDescription("Paused").assertExists()
        compose.onNodeWithText("user0").assertExists()
        assertEquals(listOf("clipzero"), app.library.taste.value.seen)

        // An interrupted drag must not seek the phone when a receiver takes over.
        bar.performTouchInput { down(centerLeft) }
        app.cast.pretendConnectedForTests("Test TV")
        waitFor { progress() == null }
        bar.performTouchInput { up() }
        app.cast.pretendConnectedForTests(null)
        waitFor { (progress()?.current ?: 0f) in 0.49f..0.51f }
    }

    @Test
    fun preloadingWaitsWhileTheClipOnScreenIsBuffering() {
        onWifi()
        openTheFirstClipPaused("clipzero.mp4")
        letRun(3_000)
        assertEquals(listOf("clipzero.mp4"), media.files())

        media.letGo()
        waitFor { media.startsFetched().isNotEmpty() }
    }

    @Test
    fun onWifiTheNextClipsAreFetchedAhead() {
        onWifi()
        openTheFirstClipPaused("clipzero.mp4")
        media.letGo()
        val next = listOf("clipone.mp4", "cliptwo.mp4", "clipthree.mp4")
        // The starts of the next ones in order, and then the rest of each.
        waitFor { next.all { clip -> media.requestsFor(clip).size == 2 } }
        assertEquals(next, media.startsFetched())
        assertEquals(List(3) { "bytes=1500000-" }, next.map { media.requestsFor(it).last().range })
    }

    @Test
    fun onAMeteredConnectionOnlyTheNextClipsStartIsFetched() {
        // Robolectric's own network is a mobile one, so the app plays SD.
        openTheFirstClipPaused("clipzero-mobile.mp4")
        media.letGo()
        waitFor { media.startsFetched().isNotEmpty() }
        letRun(3_000)
        assertEquals(listOf("clipzero-mobile.mp4", "clipone-mobile.mp4"), media.files())
        assertEquals(listOf("bytes=0-1499999"), media.requestsFor("clipone-mobile.mp4").map { it.range })
    }

    @Test
    fun dataSaverFetchesNothingAhead() {
        onWifi()
        network.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        openTheFirstClipPaused("clipzero.mp4")
        media.letGo()
        letRun(3_000)
        assertEquals(listOf("clipzero.mp4"), media.files())
    }

    @Test
    fun aStallInHdCarriesOnInSdFromTheSameSpot() {
        onWifi()
        // Enough to start playing, then no more. Twenty seconds in is far enough that the player
        // asks the SD file for that part of it, rather than reading its way there from the top.
        media.stallAfter("clipzero.mp4", seconds = 20.0)
        openTheFirstClip()
        waitFor(20_000) { media.requestsFor("clipzero-mobile.mp4").any { media.startOf(it) > 0 } }
        val resumedAt = media.requestsFor("clipzero-mobile.mp4").map(media::startOf).first { it > 0 }
        assertTrue(
            "resumed at byte $resumedAt",
            resumedAt in media.bytesIn(seconds = 15.0)..media.bytesIn(seconds = 20.0),
        )
        // Still on the same clip.
        compose.onNodeWithText("user0").assertExists()
    }

    private fun onWifi() = network.setActiveNetworkInfo(
        ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true),
    )

    /**
     * Opens the first clip, holding its [file] back until the player has been paused. The caller
     * lets it go.
     */
    private fun openTheFirstClipPaused(file: String) {
        // Half a second of sound, short of the second the player needs to start.
        media.stallAfter(file, seconds = 0.5)
        openTheFirstClip()
        compose.onRoot().performTouchInput { click(center) }
        waitFor { compose.onAllNodesWithContentDescription("Paused").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openTheFirstClip() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitFor { media.requests.isNotEmpty() }
    }

    /**
     * Lets the app run for [ms], both by its own clock and by the wall clock that the preloader's
     * wait before fetching goes by.
     */
    private fun letRun(ms: Long) {
        val until = System.currentTimeMillis() + ms
        var left = ms
        waitFor(ms + 30_000) {
            val done = left <= 0 && System.currentTimeMillis() >= until
            left -= 100
            done
        }
    }

    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out. Media requests:\n" + media.requests.joinToString("\n"))
            }
            compose.mainClock.advanceTimeBy(100)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }
}
