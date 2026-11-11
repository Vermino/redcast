package com.oak404.redcast.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.AppTheme
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.SearchQuery
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Taste
import com.oak404.redcast.data.ToyMode
import com.oak404.redcast.data.toJson
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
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
 * Walks every page at phone size with a toy remembered (not connected), checking that each one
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
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()
    private val out = File("build/screens").apply { mkdirs() }

    @Before
    fun launch() {
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(fake).build()
        val taste = Taste(
            tagScores = mapOf("Beach" to 9.0, "Sunset" to 6.0, "Asian" to 2.0),
            pinnedTags = listOf("Blonde"),
        )
        val clip = Gif("clipzero", "user0", "https://m/a.mp4", "https://m/a.mp4", "", "", 12.0, listOf("Blonde", "Beach"))
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false, theme = AppTheme.Dark, toyMode = ToyMode.Motion).toJson().toString())
            .putString("taste", taste.toJson().toString())
            .commit()
        // A toy that was paired before and is switched off now.
        app.getSharedPreferences("toys", Context.MODE_PRIVATE).edit()
            .putString("toys", """[{"address":"AA:BB:CC:DD:EE:01","name":"LVS-Gravity01"}]""")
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
        compose.onNodeWithContentDescription("Toy, not connected").assertExists()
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
        compose.onNodeWithText("Toys").performClick()
        // Robolectric has no Bluetooth LE, so the page says so instead of walking through pairing.
        waitForText("Bluetooth LE isn't available on this phone")
        shot("07-settings-toys")

        // The toy sheet from the header, outside the player.
        compose.onNodeWithContentDescription("Toy, not connected").performClick()
        waitForText("My toys")
        compose.onNodeWithText("Max strength").assertExists()
        shot("08-toy-sheet")
    }

    @Test
    fun thePlayerItsSheetsAndTheManualPad() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
        // A toy is remembered, so its button is on the rail; nothing asks to set one up.
        waitFor { compose.onAllNodesWithContentDescription("Start toy").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Like").assertExists()
        compose.onNodeWithContentDescription("Save to a list").assertExists()
        shot("10-player")

        // Start it (no toy connected, so it only previews): the status chip shows top left.
        // A running toy's icon, and the pad, redraw every frame, so from here the test steps the clock itself.
        compose.onNodeWithContentDescription("Start toy").performClick()
        compose.mainClock.autoAdvance = false
        waitFor { compose.onAllNodesWithContentDescription("Stop toy").fetchSemanticsNodes().isNotEmpty() }
        waitFor { compose.onAllNodesWithText("preview", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("12-player-toy-running")

        compose.onNodeWithText("preview", substring = true).performClick()
        waitForText("My toys")
        shot("13-toy-sheet-in-player")
        compose.onNodeWithText("Manual").performClick()
        waitFor { compose.onAllNodesWithTag("manual-pad").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Hold").assertExists()
        compose.onNodeWithText("Loop").assertExists()
        // The toy that is remembered isn't connected, so there is one lane to go by.
        compose.onNodeWithText("Power").assertExists()
        shot("14-manual-pad")

        compose.onNodeWithText("Follow the clip").performClick()
        waitFor { compose.onAllNodesWithTag("manual-pad").fetchSemanticsNodes().isEmpty() }
        assertTrue(compose.onAllNodesWithContentDescription("Stop toy").fetchSemanticsNodes().isNotEmpty())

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
