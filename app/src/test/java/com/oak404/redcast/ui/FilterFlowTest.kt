package com.oak404.redcast.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.FeedLayout
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Screen shape and clip length as global filters (issue #16): the gallery shows only fitting
 * clips, and the player's next clip is the gallery's next tile, upright, on its side and while
 * casting. Runs the real app against [FakeRedgifs].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class FilterFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    /** Clip [i]: every third one wide, the rest upright, every fifth one short. */
    private fun clip(i: Int): FakeRedgifs.Clip {
        val wide = i % 3 == 0
        return FakeRedgifs.Clip(
            id = "clip$i",
            user = "u$i",
            tags = listOf("Asian"),
            created = FakeRedgifs.NOW - i,
            width = if (wide) 1920 else 1080,
            height = if (wide) 1080 else 1920,
            duration = if (i % 5 == 4) 4.0 else 12.0,
            hasAudio = when (i % 3) { 1 -> false; 2 -> true; else -> null },
        )
    }

    private val clips = List(90) { clip(it) }
    private fun FakeRedgifs.Clip.isWide() = width > height

    @Before
    fun launch() {
        fake.clips = clips
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(fake).build()
        val settings = Settings(checkForUpdates = false, matchOrientation = true, minClipSec = 5)
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putBoolean("sort_hint_seen", true)
            .putString("settings", settings.toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        app.cast.pretendConnectedForTests(null)
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun soundOnlyCombinesWithShapeAndLengthAndClearsWithThem() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { "u1" in tiles() }
        compose.onNodeWithText("Sound only").performClick()
        waitFor { tiles().firstOrNull() == "u2" && "u1" !in tiles() }
        assertEquals("5s+ · Match screen · Sound only", app.library.settings.value.filterSummary())
        compose.onNodeWithText("Clear filters").performScrollTo().performClick()
        waitFor { "u1" in tiles() && "u4" in tiles() }
        assertTrue(!app.library.settings.value.soundOnly)
    }

    @Test
    fun editLengthInTheGalleryAndRecoverWithoutLosingHiddenCreators() {
        app.library.updateTaste { it.copy(hiddenCreators = setOf("u1")) }
        compose.onNodeWithText("Trending").performClick()
        waitFor { tiles().isNotEmpty() }
        compose.onNodeWithText("5s+").performClick()
        compose.onNodeWithText("45s").performScrollTo().performClick()
        assertEquals(5, app.library.settings.value.minClipSec)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("5s+").performClick()
        compose.onNodeWithText("45s").performScrollTo().performClick()
        compose.onNodeWithText("Apply").performClick()
        waitFor { compose.onAllNodesWithText("Nothing here fits your filters").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit length").performClick()
        compose.onNodeWithText("5s").performScrollTo().performClick()
        compose.onNodeWithText("120s").performScrollTo().performClick()
        compose.onNodeWithText("Apply").performClick()
        waitFor { tiles().isNotEmpty() }
        compose.onNodeWithText("5–120s").assertExists()
        compose.onNodeWithText("Clear filters").performClick()
        waitFor { "u0" in tiles() && "u4" in tiles() }
        assertTrue("u1" !in tiles())
        assertEquals(setOf("u1"), app.library.taste.value.hiddenCreators)
        assertEquals("Any length", app.library.settings.value.filterSummary())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port")
    fun aSmallScreenCanToggleShapeAndEditLength() {
        RuntimeEnvironment.setFontScale(1.5f)
        scenario.recreate()
        compose.onNodeWithText("Trending").performClick()
        compose.onNodeWithText("Match screen").performScrollTo().assertIsDisplayed().performClick()
        waitFor { !app.library.settings.value.matchOrientation }
        compose.onNodeWithText("5s+").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("120s").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Apply").assertIsDisplayed().performClick()
        waitFor { app.library.settings.value.maxClipSec == 120 }
        compose.onNodeWithText("5–120s").assertExists()
        compose.onNodeWithText("Clear filters").performScrollTo().assertIsDisplayed().performClick()
        waitFor { app.library.settings.value.minClipSec == 0 && app.library.settings.value.maxClipSec == 0 }
    }

    @Test
    fun changingFiltersKeepsThePageAlreadyInFlight() {
        waitFor { tiles().isNotEmpty() }
        val release = CountDownLatch(1)
        fake.beforeReply = { url ->
            if (url.encodedPath == "/v2/gifs/search" && url.queryParameter("page") == "1") {
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        try {
            scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openTag("Asian") }
            waitFor { fake.searchesFor("Asian").isNotEmpty() }
            compose.onNodeWithText("Match screen").performClick()
            waitFor { !app.library.settings.value.matchOrientation }
        } finally {
            release.countDown()
        }
        waitFor { tiles().firstOrNull() == "u0" }
        assertEquals(1, fake.searchesFor("Asian").count { it.queryParameter("page") == "1" })
    }

    @Test
    fun aLimitedGalleryExplainsTheWaitAndClearsItWhenResultsArrive() {
        checkWaitIn(FeedLayout.Grid)
    }

    @Test
    fun aLimitedListExplainsTheWaitAndClearsItWhenResultsArrive() {
        checkWaitIn(FeedLayout.List)
    }

    private fun checkWaitIn(layout: FeedLayout) {
        waitFor { tiles().isNotEmpty() }
        app.library.updateSettings { it.copy(layout = layout) }
        fake.limitedPath = "/v2/gifs/search"
        fake.rateLimitNext = 1
        fake.retryAfter = "2"
        scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openTag("Asian") }
        val waiting = compose.onAllNodesWithText("Waiting on RedGIFs", substring = true)
        waitFor { waiting.fetchSemanticsNodes().isNotEmpty() }
        waitFor { waiting.fetchSemanticsNodes().isEmpty() && tiles().isNotEmpty() }
        assertEquals(1, fake.limited.size)
    }

    @Test
    fun playerShowsTheCooldownForItsNextPageAndRecovers() {
        waitFor { tiles().isNotEmpty() }
        scenario.onActivity { activity ->
            val vm = ViewModelProvider(activity)[MainViewModel::class.java]
            vm.openGif(vm.mix, 0)
        }
        waitFor { app.library.history.value.isNotEmpty() }
        fake.limitedPath = "/v2/feeds/trending/popular"
        fake.retryAfter = "2"
        fake.rateLimitNext = 1
        scenario.onActivity { activity ->
            val vm = ViewModelProvider(activity)[MainViewModel::class.java]
            vm.viewModelScope.launch { vm.mix.loadMore() }
        }
        val waiting = compose.onAllNodesWithText("Waiting on RedGIFs", substring = true)
        waitFor { waiting.fetchSemanticsNodes().isNotEmpty() }
        waitFor { waiting.fetchSemanticsNodes().isEmpty() }
        assertEquals(1, fake.limited.size)
    }

    @Test
    fun uprightTheGalleryAndThePlayerWalkTheSameFittingClips() {
        val fitting = clips.filter { !it.isWide() && it.duration >= 5 }.map { it.user }
        checkGalleryAndPlayerAgree(fitting, steps = 6)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun onItsSideTwentyClipsInARowAreAllWide() {
        val fitting = clips.filter { it.isWide() && it.duration >= 5 }.map { it.user }
        assertTrue(fitting.size > 21)
        checkGalleryAndPlayerAgree(fitting, steps = 20)
    }

    @Test
    fun whileCastingTheTvCountsAsWideAndLengthStillApplies() {
        app.cast.pretendConnectedForTests("Living room TV")
        val fitting = clips.filter { it.isWide() && it.duration >= 5 }.map { it.user }
        checkGalleryAndPlayerAgree(fitting, steps = 6)
    }

    @Test
    fun turningThePhoneReFiltersTheGalleryAndKeepsThePlace() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { tiles().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        compose.waitForIdle()
        val anchor = topRow().first()
        assertTrue("scrolled down to $anchor", clips.indexOfFirst { it.user == anchor } > 5)

        turnPhone(landscape = true)
        // The clip at the top is upright, so the place goes to the next wide clip after it.
        val wide = nextFitting(anchor) { it.isWide() }
        waitFor { wide in topRow() }
        assertTrue(tiles().all { user -> clips.first { it.user == user }.isWide() })

        // And back, from whichever clip is now top left.
        val landscapeAnchor = topRow().first()
        turnPhone(landscape = false)
        val upright = nextFitting(landscapeAnchor) { !it.isWide() }
        waitFor { upright in topRow() }
        assertTrue(tiles().none { user -> clips.first { it.user == user }.isWide() })
    }

    @Test
    fun lengthAndShapeAreGeneralPlaybackSettings() {
        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitFor { compose.onAllNodesWithText("Playback").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Playback").performClick()
        waitFor { compose.onAllNodesWithText("Shortest clip").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Match clips to the screen").assertExists()

        compose.onNodeWithText("45s").performScrollTo().performClick()
        waitFor { app.library.settings.value.minClipSec == 45 }
        // A cap can't go below the minimum, so the shorter ones are no longer offered.
        waitFor { compose.onAllNodesWithText("10s").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("120s").performScrollTo().performClick()
        waitFor { app.library.settings.value.maxClipSec == 120 }
    }

    @Test
    fun lengthAndShapeSurviveExportAndImport() {
        app.library.updateSettings { it.copy(matchOrientation = true, minClipSec = 15, maxClipSec = 60, soundOnly = true) }
        val file = org.json.JSONObject(app.library.exportJson().toString())
        val other = com.oak404.redcast.data.Library(OtherPhone(app))
        other.importJson(file)
        val imported = other.settings.value
        assertEquals(true, imported.matchOrientation)
        assertEquals(15, imported.minClipSec)
        assertEquals(60, imported.maxClipSec)
        assertEquals(true, imported.soundOnly)
    }

    /** A context whose preferences are separate from the app's, standing in for another phone. */
    private class OtherPhone(base: Context) : android.content.ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("filters-$name", mode)
        override fun getFilesDir(): java.io.File = java.io.File(super.getFilesDir(), "filters").apply { mkdirs() }
    }

    /** The first clip from [user] on, in the feed's own order, that fits the length and [shape]. */
    private fun nextFitting(user: String, shape: (FakeRedgifs.Clip) -> Boolean): String =
        clips.drop(clips.indexOfFirst { it.user == user }).first { shape(it) && it.duration >= 5 }.user

    /**
     * The gallery shows exactly [fitting], in order, and opening its first tile then swiping
     * [steps] times visits the next tiles one by one.
     */
    private fun checkGalleryAndPlayerAgree(fitting: List<String>, steps: Int) {
        compose.onNodeWithText("Trending").performClick()
        waitFor { tiles().isNotEmpty() }
        val shown = tiles()
        assertEquals(fitting.take(shown.size), shown)

        compose.onNodeWithContentDescription("Video by ${fitting[0]}").performClick()
        waitFor { app.library.history.value.firstOrNull()?.userName == fitting[0] }
        repeat(steps) { step ->
            compose.onRoot().performTouchInput { swipeUp() }
            waitFor { app.library.history.value.firstOrNull()?.userName == fitting[step + 1] }
        }
        val visited = app.library.history.value.map { it.userName }.reversed()
        assertEquals(fitting.take(steps + 1), visited)
    }

    /** The users of the tiles on screen, top to bottom and left to right. */
    private fun tiles(): List<String> = tileNodes().map { it.second }

    /** The row of tiles at the top edge of the gallery. */
    private fun topRow(): List<String> {
        val line = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot.top + 8f
        return tileNodes().filter { it.first.boundsInRoot.top <= line && it.first.boundsInRoot.bottom > line }.map { it.second }
    }

    private fun tileNodes(): List<Pair<SemanticsNode, String>> =
        compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().let { root -> descendants(root) }
            .mapNotNull { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                description?.takeIf { it.startsWith("Video by ") }?.let { node to it.removePrefix("Video by ") }
            }
            // Only tiles at least partly in view, in reading order.
            .filter { it.first.boundsInRoot.bottom > 0f && it.first.boundsInRoot.top < viewHeight() }
            .sortedWith(compareBy({ it.first.boundsInRoot.top }, { it.first.boundsInRoot.left }))

    private fun viewHeight(): Float = compose.onRoot().fetchSemanticsNode().size.height.toFloat()

    private fun descendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { listOf(it) + descendants(it) }

    /** What the system does for an activity that handles the turn itself: new resources, then the views told. */
    private fun turnPhone(landscape: Boolean) {
        RuntimeEnvironment.setQualifiers(if (landscape) "w1280dp-h800dp-land" else "w800dp-h1280dp-port")
        scenario.onActivity { activity ->
            val config = activity.resources.configuration
            activity.onConfigurationChanged(config)
            activity.window.decorView.dispatchConfigurationChanged(config)
        }
    }

    /** Runs the main thread, including delayed work, until [condition] holds. */
    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError(
                    "Timed out. Tiles: ${tiles()}\nHistory: ${app.library.history.value.map { it.userName }}" +
                        "\nScreen:\n" + compose.onRoot(useUnmergedTree = true).printToString(),
                )
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }
}
