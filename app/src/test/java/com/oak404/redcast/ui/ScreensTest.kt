package com.oak404.redcast.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.AppTheme
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.SearchQuery
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Taste
import com.oak404.redcast.data.toJson
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Walks every page at phone size, checking that each one
 * comes up, and draws them to `build/screens` so a change to the layout can be looked at without
 * a phone. Runs against [FakeRedgifs], so the pictures have no clips in them, only their frames.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private val media = FakeClipFiles(seconds = 90)
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()
    private val out = File("build/screens").apply { mkdirs() }

    @Before
    fun launch() {
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(media).addInterceptor(fake).build()
        val taste = Taste(
            baseTags = mapOf("Beach" to 9.0, "Sunset" to 6.0, "Asian" to 2.0),
            pinnedTags = listOf("Blonde"),
        )
        val clip = Gif("clipzero", "user0", "https://m/a.mp4", "https://m/a.mp4", "", "", 12.0, listOf("Blonde", "Beach"))
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putString("settings", Settings(tapToPause = true, hideAfterSec = 0, checkForUpdates = false, theme = AppTheme.Dark).toJson().toString())
            .putString("taste", taste.toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        app.library.addToList("Favourites", clip)
        app.library.saveSearch(SearchQuery(tags = listOf("Blonde", "Beach")), 100)
    }

    @After
    fun close() {
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun everyPageComesUp() {
        // Feeds: My Mix with the viewer's own tags, then Trending with clips.
        waitForText("Beach")
        compose.onNodeWithContentDescription("Pinned").assertExists()
        shot("01-feeds-my-mix")
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        shot("02-feeds-trending")

        compose.onNodeWithText("Explore").performClick()
        waitForText("Popular tags")
        shot("03-explore")

        compose.onNodeWithText("Library", substring = true).performClick()
        waitForText("Saved searches")
        compose.onNodeWithText("Favourites").assertExists()
        shot("04-library")
        compose.onNodeWithText("History").performClick()
        waitForText("Clear history")
        shot("05-history")
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitForText("Muted and hidden")
        shot("06-settings")
        SettingsPage.entries.forEachIndexed { index, page ->
            compose.onNodeWithText(page.title).performScrollTo().assertIsDisplayed().performClick()
            waitFor { compose.onAllNodesWithText(page.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Back").assertIsDisplayed()
            shot("07-settings-${index + 1}-${page.name.lowercase()}")
            compose.onNodeWithContentDescription("Back").performClick()
            waitForText("Muted and hidden")
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-320dpi")
    fun timelineAndRailRemainReachableInLandscape() {
        openPausedPlayer()
        for (label in listOf("Like", "Save to a list", "Mute", "Autoscroll on, tap to loop this video", "More options", "Clip timeline")) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed()
        }
        shot("11-player-landscape")
    }

    private fun openPausedPlayer() {
        media.stallAfter("clipzero-mobile.mp4", .5)
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
        waitFor { media.requests.isNotEmpty() }
        compose.onRoot().performTouchInput { click(center) }
        // Advance past the double-tap window before looking for the pause icon.
        compose.mainClock.advanceTimeBy(500)
        waitFor { compose.onAllNodesWithContentDescription("Paused").fetchSemanticsNodes().isNotEmpty() }
        media.letGo()
        val bar = compose.onNodeWithContentDescription("Clip timeline")
        fun progress() = bar.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        waitFor {
            compose.mainClock.advanceTimeBy(100)
            progress() != null
        }
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(.4f) }
        waitFor {
            compose.mainClock.advanceTimeBy(100)
            (progress()?.current ?: 0f) in 0.39f..0.41f
        }
    }

    @Test
    fun thePlayerAndItsClipSheet() {
        openPausedPlayer()
        compose.onNodeWithContentDescription("Like").assertExists()
        compose.onNodeWithContentDescription("Save to a list").assertExists()
        shot("10-player")

        compose.onNodeWithContentDescription("More options").performClick()
        waitForText("Sleep timer")
        compose.onNodeWithText("Hide this video").assertExists()
        shot("15-clip-menu")
    }

    /** Every window on screen (the page, and a sheet or dialog over it) as its own picture. */
    private fun shot(name: String) {
        // Let a sheet finish sliding in when the test is stepping the clock itself.
        if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val roots = compose.onAllNodes(isRoot())
        repeat(roots.fetchSemanticsNodes().size) { index ->
            runCatching {
                val bitmap = roots[index].captureToImage().asAndroidBitmap()
                File(out, "$name-$index.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    private fun waitForText(text: String) =
        waitFor { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                runCatching {
                    val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
                    File(out, "timeout.txt").writeText(
                        List(roots.fetchSemanticsNodes().size) { roots[it].printToString(maxDepth = 40) }.joinToString("\n=====\n"),
                    )
                }
                throw AssertionError("Timed out. Requests:\n" + fake.requests.joinToString("\n"))
            }
            if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(100)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }
}
