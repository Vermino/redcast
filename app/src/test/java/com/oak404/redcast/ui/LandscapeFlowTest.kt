package com.oak404.redcast.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToIndexAction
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
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.FeedLayout
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.settingsFrom
import okhttp3.OkHttpClient
import org.json.JSONObject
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

private const val UPRIGHT = "w411dp-h891dp-port-420dpi"
private const val SIDEWAYS = "w891dp-h411dp-land-420dpi"

/**
 * The gallery on a screen on its side (issue #17): its own column count and wide tiles, a
 * staggered grid and a list that fit the short side, the bars out of the way, and the place kept
 * when the phone turns. Upright stays as it was. Runs the real app against [FakeRedgifs].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = SIDEWAYS)
class LandscapeFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    /** Every third clip is wide, the rest upright. */
    private val clips = List(90) { i ->
        val wide = i % 3 == 0
        FakeRedgifs.Clip(
            id = "clip$i",
            user = "u$i",
            tags = listOf("Asian"),
            created = FakeRedgifs.NOW - i,
            width = if (wide) 1920 else 1080,
            height = if (wide) 1080 else 1920,
            duration = 12.0,
        )
    }

    @Before
    fun launch() {
        fake.clips = clips
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(fake).build()
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putBoolean("sort_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false).toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun theGridHasItsOwnColumnsAndWideTiles() {
        openTrending()
        checkGrid(columns = 4, shape = 16f / 9f)

        app.library.updateSettings { it.copy(landscapeColumns = 6) }
        waitFor { topRow().size == 6 }
        checkGrid(columns = 6, shape = 16f / 9f)

        app.library.updateSettings { it.copy(landscapeColumns = 3, columns = 2) }
        waitFor { topRow().size == 3 }
        checkGrid(columns = 3, shape = 16f / 9f)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun uprightTheGridAndTheBarsAreAsTheyWere() {
        openTrending()
        // The landscape count has no say upright.
        app.library.updateSettings { it.copy(landscapeColumns = 6) }
        compose.waitForIdle()
        checkGrid(columns = 3, shape = 9f / 16f)

        // 64dp app bar, 48dp tabs, 48dp filter row, with bottom navigation under the grid.
        assertEquals(dp(112 + 48), gallery().top, 1f)
        assertTrue(place("Any length").top >= dp(112))
        assertEquals(0f, gallery().left, 1f)
        assertEquals(screenWidth(), gallery().right, 1f)
        listOf("Feeds", "Explore", "Library").forEach { assertTrue(it, place(it).top >= gallery().bottom) }

        // The top bar stays put as the page scrolls.
        drag(up = true)
        assertEquals(dp(112 + 48), gallery().top, 1f)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun uprightTheStaggeredGridAndTheListAreAsTheyWere() {
        openTrending()
        layout(FeedLayout.Staggered)
        waitFor { shape("u1") != null && kotlin.math.abs(shape("u1")!! - 9f / 16f) < 0.01f }
        assertEquals(3, topRow().size)

        layout(FeedLayout.List)
        waitFor { tile("u0")?.let { it.size.width > screenWidth() - dp(16) } == true }
        assertEquals(16f / 9f, shape("u0")!!, 0.01f)
    }

    @Test
    fun theStaggeredGridKeepsEachShapeButNoTileIsTallerThanWide() {
        openTrending()
        layout(FeedLayout.Staggered)
        // u1 is an upright clip, shown square; u0 and u3 are wide ones, shown as they are.
        waitFor { shape("u1")?.let { kotlin.math.abs(it - 1f) < 0.01f } == true }
        assertEquals(16f / 9f, shape("u0")!!, 0.02f)
        assertEquals(4, topRow().size)
        tileNodes().forEach { (node, user) ->
            assertTrue(user, node.size.width >= node.size.height - 1)
            assertTrue("$user fits the gallery's height", node.size.height <= gallery().height)
        }

        app.library.updateSettings { it.copy(landscapeColumns = 6) }
        waitFor { topRow().size == 6 }
    }

    @Test
    fun theListShowsAWholeClipInTheMiddle() {
        openTrending()
        layout(FeedLayout.List)
        waitFor { shape("u0")?.let { kotlin.math.abs(it - 16f / 9f) < 0.01f } == true && tile("u0")!!.size.width < gallery().width / 1.5f }
        checkCard("u0", 16f / 9f)
        // An upright clip too: narrow, whole and centred.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.waitForIdle()
        checkCard("u1", 9f / 16f)
    }

    @Test
    @Config(qualifiers = "w640dp-h260dp-land")
    fun aShortLandscapeListLeavesSpaceForTheCaption() {
        openTrending()
        layout(FeedLayout.List)
        waitFor { tile("u0")?.boundsInRoot?.height?.let { it > dp(50) } == true && shown("u0 · 12s") }
        checkCard("u0", 16f / 9f)
    }

    @Test
    fun theBarsLeaveTheShortSideToTheGallery() {
        openTrending()
        // The bottom bar's places are a rail down the left, and nothing sits under the gallery.
        listOf("Feeds", "Explore", "Library").forEach { assertTrue(it, place(it).right <= gallery().left) }
        assertEquals(screenHeight(), gallery().bottom, 1f)
        // 48dp app bar, 48dp tabs and 48dp filter row.
        assertEquals(dp(96 + 48), gallery().top, 1f)
        assertTrue(place("Any length").top >= dp(96))

        // Scrolling down slides the top bar away; scrolling back brings it in.
        drag(up = true)
        waitFor { gallery().top <= dp(48 + 48) + 1f }
        drag(up = false)
        waitFor { gallery().top >= dp(96 + 48) - 1f }
        compose.onNodeWithContentDescription("Search").assertExists()

        // Slid away, then turned upright and back: each way starts with the top bar showing.
        drag(up = true)
        waitFor { gallery().top <= dp(48 + 48) + 1f }
        turnPhone(landscape = false)
        waitFor { screenWidth() < screenHeight() && kotlin.math.abs(gallery().top - dp(112 + 48)) <= 1f }
        assertTrue(place("Library").top >= gallery().bottom)
        turnPhone(landscape = true)
        waitFor { screenWidth() > screenHeight() && kotlin.math.abs(gallery().top - dp(96 + 48)) <= 1f }

        compose.onNodeWithText("Library").performClick()
        waitFor { shown("Saved searches") }
        compose.onNodeWithText("Explore").performClick()
        waitFor { shown("Popular tags") }
    }

    @Test
    fun aPageWithNothingToScrollStillBringsTheTopBarBack() {
        openTrending()
        drag(up = true)
        waitFor { gallery().top <= dp(48 + 48) + 1f }
        // Signed out, For You is only a message. The top bar is still away, over the tabs.
        compose.onNodeWithText("For You").performClick()
        waitFor { shown("Sign in to see your feeds") }
        val hidden = compose.onNodeWithText("For You").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("Sign in to see your feeds").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + dp(120))
        }
        waitFor { compose.onNodeWithText("For You").fetchSemanticsNode().boundsInRoot.top >= hidden + dp(47) }
    }

    @Test
    fun aCreatorsGridIsTheSameOne() {
        openTrending()
        layout(FeedLayout.List)
        waitFor { shown("u0 · 12s") }
        compose.onNodeWithText("u0 · 12s").performClick()
        waitFor { shown("Hide creator") }
        layout(FeedLayout.Grid)
        waitFor { shape("u0")?.let { kotlin.math.abs(it - 16f / 9f) < 0.02f } == true }
        // Four columns wide, though this creator has only the one clip.
        assertTrue(tile("u0")!!.size.width < gallery().width / 3.5f)
        assertTrue(tile("u0")!!.size.width > gallery().width / 4.5f)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun turningThePhoneAndBackAgainStaysAtTheSameClipInTheGrid() {
        checkPlaceKept(FeedLayout.Grid)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun turningThePhoneAndBackAgainStaysAtTheSameClipInTheStaggeredGrid() {
        checkPlaceKept(FeedLayout.Staggered)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun turningThePhoneAndBackAgainStaysAtTheSameClipInTheList() {
        checkPlaceKept(FeedLayout.List)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun scrollingAfterATurnTracksTheNewAnchorWhenEveryClipIsSquare() {
        fake.clips = clips.take(36).map { it.copy(width = 720, height = 720) }
        app.library.updateSettings { it.copy(matchOrientation = true) }
        scenario.onActivity { androidx.lifecycle.ViewModelProvider(it)[MainViewModel::class.java].openTag("Asian") }
        waitFor { tiles().firstOrNull() == "u0" }
        compose.waitForIdle()
        turnPhone(landscape = true)
        waitFor { screenWidth() > screenHeight() && topRow().size == 4 }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(16)
        waitFor { "u16" in topRow() }
        turnPhone(landscape = false)
        waitFor { screenWidth() < screenHeight() && "u16" in topRow() }
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun matchingTheScreenTheLandscapeGalleryHoldsOnlyWideClips() {
        openTrending()
        app.library.updateSettings { it.copy(matchOrientation = true) }
        waitFor { tiles().take(3) == listOf("u1", "u2", "u4") }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        compose.waitForIdle()
        val anchor = topRow().first()
        val next = clips.drop(clips.indexOfFirst { it.user == anchor }).first { it.width > it.height }.user

        turnPhone(landscape = true)
        waitFor { screenWidth() > screenHeight() && next in topRow() }
        assertEquals(4, topRow().size)
        tileNodes().forEach { (node, user) ->
            assertEquals("$user is wide", 0, user.removePrefix("u").toInt() % 3)
            assertEquals(user, 16f / 9f, node.size.width.toFloat() / node.size.height, 0.02f)
        }
    }

    @Test
    fun theLandscapeColumnsAreChosenOnTheAppearancePage() {
        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitFor { shown("Appearance") }
        compose.onNodeWithText("Appearance").performClick()
        waitFor { shown("Columns in landscape") }
        compose.onNodeWithText("6").performScrollTo().performClick()
        waitFor { app.library.settings.value.landscapeColumns == 6 }
        assertEquals(3, app.library.settings.value.columns)
    }

    @Test
    fun theLandscapeColumnsSurviveExportAndImport() {
        app.library.updateSettings { it.copy(columns = 2, landscapeColumns = 5) }
        val file = JSONObject(app.library.exportJson().toString())
        val other = Library(OtherPhone(app))
        other.importJson(file)
        assertEquals(2, other.settings.value.columns)
        assertEquals(5, other.settings.value.landscapeColumns)
    }

    @Test
    fun settingsSavedBeforeThisOneStillLoadAndOutOfRangeCountsAreHeld() {
        val before = Settings(columns = 2, layout = FeedLayout.Staggered, minClipSec = 15)
        val saved = before.toJson().apply { remove("landscapeColumns") }
        assertEquals(before, settingsFrom(saved))
        assertEquals(4, settingsFrom(saved).landscapeColumns)
        assertEquals(3, settingsFrom(JSONObject().put("landscapeColumns", 1)).landscapeColumns)
        assertEquals(6, settingsFrom(JSONObject().put("landscapeColumns", 40)).landscapeColumns)
    }

    /** A context whose preferences are separate from the app's, standing in for another phone. */
    private class OtherPhone(base: Context) : android.content.ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("landscape-$name", mode)
        override fun getFilesDir(): java.io.File = java.io.File(super.getFilesDir(), "landscape").apply { mkdirs() }
    }

    /**
     * Scrolled down in [layout], upright, the clip at the top is still on the top row after the
     * phone turns, and after turning back and forth it hasn't crept anywhere.
     */
    private fun checkPlaceKept(layout: FeedLayout) {
        openTrending()
        layout(layout)
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(if (layout == FeedLayout.List) 10 else 21)
        compose.waitForIdle()
        val anchor = topRow().first()
        assertTrue("scrolled down to $anchor", clips.indexOfFirst { it.user == anchor } > 5)

        repeat(3) { turn ->
            turnPhone(landscape = true)
            waitFor { screenWidth() > screenHeight() }
            waitFor { anchor in topRow() }
            turnPhone(landscape = false)
            waitFor { screenWidth() < screenHeight() }
            compose.waitForIdle()
            assertEquals("after turn ${turn + 1}", anchor, topRow().first())
        }
    }

    private fun openTrending() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { tiles().isNotEmpty() }
    }

    private fun layout(layout: FeedLayout) = app.library.updateSettings { it.copy(layout = layout) }

    private fun checkGrid(columns: Int, shape: Float) {
        waitFor { topRow().size == columns }
        // The first row holds the first clips, in order, each [shape] wide for its height.
        assertEquals(List(columns) { "u$it" }, topRow())
        tileNodes().forEach { (node, user) ->
            assertEquals(user, shape, node.size.width.toFloat() / node.size.height, 0.02f)
        }
        // And they share the width between them.
        val width = tile("u0")!!.size.width
        assertTrue("$columns tiles of $width fill ${gallery().width}", width * columns > gallery().width - dp(40))
    }

    private fun checkCard(user: String, shape: Float) {
        val card = tile(user)!!
        val list = gallery()
        assertEquals(shape, shape(user)!!, 0.01f)
        assertTrue("$user starts in view", card.boundsInRoot.top >= list.top - 1f)
        assertEquals("$user is whole", card.size.height.toFloat(), card.boundsInRoot.height, 1f)
        assertTrue("room for the caption", card.boundsInRoot.bottom + dp(28) <= list.bottom)
        assertEquals("$user is centred", list.center.x, card.boundsInRoot.center.x, 2f)
    }

    private fun drag(up: Boolean) {
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            if (up) swipeUp(startY = height * 0.9f, endY = height * 0.2f, durationMillis = 400)
            else swipeDown(startY = height * 0.2f, endY = height * 0.9f, durationMillis = 400)
        }
        compose.waitForIdle()
    }

    private fun gallery() = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot

    private fun place(label: String) = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot

    private fun dp(value: Int): Float = value * app.resources.displayMetrics.density

    private fun screenWidth(): Float = compose.onRoot().fetchSemanticsNode().size.width.toFloat()

    private fun screenHeight(): Float = compose.onRoot().fetchSemanticsNode().size.height.toFloat()

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun tile(user: String): SemanticsNode? = tileNodes().firstOrNull { it.second == user }?.first

    /** Width over height of [user]'s tile, or null while it isn't in view. */
    private fun shape(user: String): Float? = tile(user)?.let { it.size.width.toFloat() / it.size.height }

    private fun tiles(): List<String> = tileNodes().map { it.second }

    /** The row of tiles at the top edge of the gallery. */
    private fun topRow(): List<String> {
        val line = gallery().top + dp(6)
        return tileNodes().filter { it.first.boundsInRoot.top <= line && it.first.boundsInRoot.bottom > line }.map { it.second }
    }

    /** The tiles at least partly in view, in reading order. */
    private fun tileNodes(): List<Pair<SemanticsNode, String>> =
        descendants(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
            .mapNotNull { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                description?.takeIf { it.startsWith("Video by ") }?.let { node to it.removePrefix("Video by ") }
            }
            .filter { it.first.boundsInRoot.height > 0f }
            .sortedWith(compareBy({ it.first.boundsInRoot.top }, { it.first.boundsInRoot.left }))

    private fun descendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { listOf(it) + descendants(it) }

    /** What the system does for an activity that handles the turn itself: new resources, then the views told. */
    private fun turnPhone(landscape: Boolean) {
        RuntimeEnvironment.setQualifiers(if (landscape) SIDEWAYS else UPRIGHT)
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
                    "Timed out. Tiles: ${tiles()}\nScreen:\n" + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 12),
                )
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }
}
