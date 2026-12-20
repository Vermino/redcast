package com.oak404.redcast.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.cast.CastQueuePlan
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The player's Similar panel (issue #33): it opens from the rail, the clip tapped in it plays
 * next, and the feed carries on after it, by swiping, by autoscroll and in the list the TV's
 * queue is built from. Runs the real app against [FakeRedgifs]; there is no receiver, so what is
 * sent to a real one isn't covered here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimilarPanelFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    // Half a second of each clip, short of what the player needs to start, so none runs out and
    // moves on by itself; the autoscroll test brings its own.
    private var media = FakeClipFiles()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    private fun clip(id: String, user: String, order: Int, width: Int = 1080, height: Int = 1920, tag: String = "Beach") =
        FakeRedgifs.Clip(id, user, listOf(tag), FakeRedgifs.NOW - order, width, height, duration = 12.0 + order)

    private val feedClips = List(5) { clip("clip$it", "user$it", it) }

    @Before
    fun setUp() {
        fake.clips = feedClips
        // Not in the feed, so only the panel can bring them in.
        fake.recommended = listOf(clip("extraone", "extra1", 20), clip("extratwo", "extra2", 21))
        RedcastApp.httpForTests = OkHttpClient.Builder()
            .addInterceptor { chain -> media.intercept(chain) }
            .addInterceptor(fake)
            .build()
    }

    @After
    fun close() {
        media.letGo()
        app.cast.pretendConnectedForTests(null)
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun discoverUsesLatestMatchesAndSameCreatorReusesTheProfile() {
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        compose.onNodeWithText("Discover").performClick()
        waitFor { fake.searchesFor("Beach").any { it.queryParameter("order") == "latest" } }
        waitFor { offered("extra1") }
        compose.onNodeWithText("Same creator").performClick()
        waitFor { onViewModel { (it.backStack.lastOrNull() as? Route.Creator)?.userName == "user0" } }
        assertTrue(!panelOpen())
    }

    @Test
    fun aSeedWithoutTagsUsesQuickPicksWithoutAnEmptySearch() {
        fake.clips = listOf(feedClips.first().copy(tags = emptyList()))
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        assertTrue(fake.requests.none { it.encodedPath == "/v2/gifs/search" })
    }

    @Test
    fun closingThePlayerDuringTagLookupDoesNotOpenAStaleListing() {
        val release = java.util.concurrent.CountDownLatch(1)
        openThePlayer()
        fake.beforeReply = {
            if (it.encodedPath == "/v2/search/suggest") release.await(6, java.util.concurrent.TimeUnit.SECONDS)
        }
        try {
            compose.onNodeWithContentDescription("More options").performClick()
            waitFor { shows("More like this") }
            compose.onNodeWithText("More like this").performClick()
            waitFor { onViewModel { it.findingSimilar } }
            compose.onNodeWithContentDescription("Back").performClick()
            waitFor { onViewModel { it.backStack.isEmpty() } }
        } finally { release.countDown() }
        waitFor { !onViewModel { it.findingSimilar } }
        assertTrue(onViewModel { it.backStack.isEmpty() })
    }

    @Test
    fun thePickedClipPlaysNextAndThenTheFeedCarriesOn() {
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        assertTrue("the clip on screen isn't offered", !offered("user0"))
        shot("20-similar-panel")

        pick("extra1")
        waitFor { !panelOpen() }
        // Without leaving the feed or the clip being watched.
        assertEquals(1, onViewModel { it.backStack.size })
        assertEquals("user0", watching())
        assertEquals(listOf("user0", "extra1", "user1", "user2", "user3", "user4"), feed())

        swipeTo("extra1")
        swipeTo("user1")
        swipeTo("user2")
    }

    @Test
    fun autoscrollGoesToThePickedClipAndOn() {
        media = FakeClipFiles(seconds = 3)
        (feedClips + fake.recommended).forEach { stall(it.id) }
        openThePlayer(stall = false)
        openThePanel()
        waitFor { offered("extra2") }
        pick("extra2")
        waitFor { !panelOpen() }
        assertEquals(listOf("user0"), history())

        // Only the clip on screen arrives whole and runs out, so the player moves on once.
        letGo("clip0")
        waitFor(30_000) { watching() != "user0" }
        assertEquals("extra2", watching())

        letGo("extratwo")
        waitFor(30_000) { watching() != "extra2" }
        assertEquals("user1", watching())
    }

    @Test
    fun aClipFurtherDownTheFeedIsMovedUpNotShownTwice() {
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        pick("user3")
        waitFor { !panelOpen() }
        assertEquals(listOf("user0", "user3", "user1", "user2", "user4"), feed())
        swipeTo("user3")
        swipeTo("user1")
    }

    @Test
    fun aClipAlreadyWatchedCanBeQueuedAgainWithoutLosingThePlace() {
        openThePlayer()
        swipeTo("user1")
        swipeTo("user2")
        openThePanel()
        waitFor { offered("extra1") }
        pick("user0")
        waitFor { !panelOpen() }
        assertEquals(listOf("user1", "user2", "user0", "user3", "user4"), feed())
        idleFor(1_000)
        assertEquals("user2", watching())
        assertEquals("clip2", onViewModel { vm -> vm.trendingPlayerClip() })

        swipeTo("user0")
        swipeTo("user3")
    }

    @Test
    fun theLastClipPickedPlaysFirst() {
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        pick("extra1")
        waitFor { !panelOpen() }
        openThePanel()
        waitFor { offered("extra2") }
        pick("extra2")
        waitFor { !panelOpen() }
        assertEquals(listOf("user0", "extra2", "extra1", "user1"), feed().take(4))
        swipeTo("extra2")
        swipeTo("extra1")
        swipeTo("user1")
    }

    @Test
    fun whileCastingThePickIsNextInTheTvsQueue() {
        app.cast.pretendConnectedForTests("Living room TV")
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        pick("extra1")
        waitFor { !panelOpen() }

        // The queue after the clip at 0 is built from the feed from 1 on.
        val list = feed()
        val queued = CastQueuePlan.nextIndices(1, list.size, exhausted = true).map { list[it] }
        assertEquals(listOf("extra1", "user1", "user2", "user3", "user4"), queued.take(5))
        swipeTo("extra1")
        swipeTo("user1")
    }

    @Test
    fun theFiltersApplyToWhatThePanelOffers() {
        fake.recommended = listOf(clip("wideone", "wide1", 20, 1920, 1080), clip("tallone", "tall1", 21))
        openThePlayer(Settings(checkForUpdates = false, matchOrientation = true))
        openThePanel()
        waitFor { offered("tall1") }
        assertTrue(!offered("wide1"))
    }

    @Test
    fun aFailedSearchSaysSoAndCanBeTriedAgain() {
        openThePlayer()
        fake.searchesFail = true
        openThePanel()
        waitFor { shows("Try again") }
        assertTrue(offered("extra1"))
        shot("21-similar-panel-failed")

        fake.searchesFail = false
        compose.onNodeWithText("Try again").performClick()
        waitFor { offered("extra1") && offered("user1") && !shows("Try again") }
    }

    @Test
    fun tagMatchesSurviveAServiceRecommendationFailure() {
        openThePlayer()
        fake.beforeReply = { if (it.encodedPath.startsWith("/v2/recommend/")) throw java.io.IOException("service down") }
        openThePanel()
        waitFor { offered("user1") }
        assertTrue(!offered("extra1"))
    }

    @Test
    fun withNothingSimilarThePanelSaysSo() {
        fake.recommended = emptyList()
        fake.clips = listOf(clip("lonely", "user0", 0, tag = "Rare"))
        openThePlayer()
        openThePanel()
        waitFor { shows("No similar clips found.") }
        shot("22-similar-panel-empty")
    }

    @Test
    fun backClosesThePanelAndReopeningItAsksNothingNew() {
        openThePlayer()
        openThePanel()
        waitFor { offered("extra1") }
        idleFor(500)
        val asked = fake.apiRequests().size

        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor { !panelOpen() }
        assertEquals(1, onViewModel { it.backStack.size })

        openThePanel()
        waitFor { offered("extra1") }
        idleFor(500)
        assertEquals(asked, fake.apiRequests().size)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun onItsSideEveryRailButtonStillFitsAndThePanelWorks() {
        openThePlayer()
        shot("23-player-landscape")
        listOf("Like", "Save to a list", "Mute", "Similar clips", "More options").forEach {
            compose.onNodeWithContentDescription(it).assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        }
        compose.onNodeWithContentDescription("Looping", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Autoscroll on", substring = true).assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        openThePanel()
        waitFor { offered("extra1") }
        shot("24-similar-panel-landscape")
        pick("extra1")
        waitFor { !panelOpen() }
        assertEquals("extra1", feed()[1])
    }

    private fun openThePlayer(settings: Settings = Settings(checkForUpdates = false), stall: Boolean = true) {
        if (stall) (fake.clips + fake.recommended).forEach { stall(it.id) }
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putBoolean("sort_hint_seen", true)
            .putString("settings", settings.toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitFor { history().lastOrNull() == "user0" && shows("user0") }
    }

    private fun stall(id: String) {
        media.stallAfter("$id.mp4", seconds = 0.5)
        media.stallAfter("$id-mobile.mp4", seconds = 0.5)
    }

    private fun letGo(id: String) {
        media.letGo("$id.mp4")
        media.letGo("$id-mobile.mp4")
    }

    private fun openThePanel() {
        compose.onNodeWithContentDescription("Similar clips").performClick()
        waitFor { panelOpen() }
    }

    private fun panelOpen() = compose.onAllNodesWithTag("similar-panel").fetchSemanticsNodes().isNotEmpty()

    private fun card(user: String) = hasContentDescription("Similar video by $user")

    /** Whether the panel offers a clip by [user], scrolling its row to look for it. */
    private fun offered(user: String): Boolean {
        val row = compose.onAllNodes(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag("similar-panel")))
        if (row.fetchSemanticsNodes().isEmpty()) return false
        return runCatching { row[0].performScrollToNode(card(user)) }.isSuccess
    }

    private fun pick(user: String) {
        waitFor { offered(user) }
        compose.onNodeWithContentDescription("Similar video by $user").performClick()
    }

    private fun swipeTo(user: String) {
        val before = watching()
        compose.onRoot().performTouchInput { swipeUp() }
        waitFor { watching() != before }
        assertEquals(user, watching())
    }

    /** Who made the clip the player last settled on. */
    private fun watching(): String? = history().lastOrNull()

    /** The clips watched, in the order first settled on; one watched again moves to the end. */
    private fun history(): List<String> = app.library.history.value.map { it.userName }.reversed()

    /** The Trending feed the player is walking, by who made each clip. */
    private fun feed(): List<String> = onViewModel { vm -> vm.feedFor(HomeTab.Trending).items.value.map { it.userName } }

    /** The clip a new Cast session would pick up from: the one the player is on. */
    private fun MainViewModel.trendingPlayerClip(): String? =
        (backStack.lastOrNull() as? Route.Player)?.let { it.feed.items.value.getOrNull(it.startIndex)?.id }

    private fun <T> onViewModel(block: (MainViewModel) -> T): T {
        var result: T? = null
        scenario.onActivity { result = block(ViewModelProvider(it)[MainViewModel::class.java]) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** The screen as a picture in `build/screens`, so the layout can be looked at without a phone. */
    private fun shot(name: String) {
        idleFor(400)
        val out = File("build/screens").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun idleFor(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) step()
    }

    private fun step() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        Thread.sleep(20)
    }

    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError(
                    "Timed out. History: ${history()}\nRequests:\n${fake.requests.joinToString("\n")}" +
                        "\nScreen:\n" + compose.onRoot(useUnmergedTree = true).printToString(),
                )
            }
            step()
        }
    }
}
