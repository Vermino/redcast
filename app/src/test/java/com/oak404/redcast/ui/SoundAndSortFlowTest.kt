package com.oak404.redcast.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.SearchOrder
import com.oak404.redcast.data.SearchQuery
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
import java.time.Duration

/**
 * "With sound only" and the extra sort orders (issue #29). Runs the real app against
 * [FakeRedgifs] and checks that the gallery shows the stated clips in the stated order and the
 * player walks the same list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class SoundAndSortFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    /**
     * Ninety clips whose length, likes and views each run in an order of their own. Every third
     * one is silent, and every seventh of the rest doesn't say.
     */
    private val clips = List(90) { i ->
        FakeRedgifs.Clip(
            id = "clip$i",
            user = "u$i",
            tags = listOf("Asian"),
            created = FakeRedgifs.NOW - i,
            width = 1080,
            height = 1920,
            duration = 5.0 + (i * 37) % 91,
            likes = 10L + (i * 53) % 97 * 10,
            views = 1000L + (i * 29) % 101 * 1000,
            hasAudio = when {
                i % 3 == 1 -> false
                i % 7 == 0 -> null
                else -> true
            },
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
        app.cast.pretendConnectedForTests(null)
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun withSoundOnlyTheGalleryAndThePlayerWalkTheSameClips() {
        soundOnly()
        compose.onNodeWithText("Trending").performClick()
        val heard = clips.filter { it.hasAudio != false }
        // Clips that don't say are among them.
        assertTrue(heard.take(8).any { it.hasAudio == null })
        checkGalleryAndPlayerAgree(heard.map { it.user }, steps = 8)
    }

    @Test
    fun soundOnlyStillAppliesWhileCasting() {
        soundOnly()
        app.cast.pretendConnectedForTests("Living room TV")
        compose.onNodeWithText("Trending").performClick()
        checkGalleryAndPlayerAgree(clips.filter { it.hasAudio != false }.map { it.user }, steps = 6)
    }

    @Test
    fun soundOnlyIsSetOnThePlaybackPageAndReachesAFeedAlreadyOpen() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { tiles().isNotEmpty() }
        assertEquals(clips.take(tiles().size).map { it.user }, tiles())

        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitFor { compose.onAllNodesWithText("Playback").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Playback").performClick()
        waitFor { compose.onAllNodesWithText("With sound only").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("With sound only").performScrollTo().performClick()
        waitFor { app.library.settings.value.soundOnly }

        // Settings, then the account menu's page, back to the feed that was open.
        repeat(2) { scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() } }
        val heard = clips.filter { it.hasAudio != false }.map { it.user }
        waitFor { tiles().isNotEmpty() && tiles() == heard.take(tiles().size) }
    }

    @Test
    fun aStrictSoundFilterStopsAtThePageBudget() {
        fake.clips = List(400) { clips[0].copy(id = "mute$it", user = "m$it", hasAudio = false) }
        soundOnly()
        searchAsian(SearchOrder.Longest)
        waitFor { compose.onAllNodesWithText("Look further").fetchSemanticsNodes().isNotEmpty() }
        // Sorting on the phone asks for nothing beyond the filter's own five pages.
        assertEquals(listOf("1", "2", "3", "4", "5"), pagesAsked())
    }

    @Test
    fun longestComesFirst() = checkOrder(SearchOrder.Longest, "trending") { page ->
        page.sortedByDescending { it.duration }
    }

    @Test
    fun shortestComesFirst() = checkOrder(SearchOrder.Shortest, "trending") { page ->
        page.sortedBy { it.duration }
    }

    @Test
    fun mostLikedSortsTheMostViewedResultsByLikes() = checkOrder(SearchOrder.MostLiked, "top") { page ->
        page.sortedByDescending { it.likes }
    }

    @Test
    fun likesPerViewComesHighestFirst() = checkOrder(SearchOrder.LikesPerView, "trending") { page ->
        page.sortedByDescending { it.likes.toDouble() / it.views }
    }

    @Test
    fun mostViewedIsTheSitesOwnOrder() = checkOrder(SearchOrder.AllTime, "top") { page -> page }

    @Test
    fun aLaterPageIsSortedOnItsOwnAndAddedAfterTheFirst() {
        searchAsian(SearchOrder.Longest)
        val first = clips.take(40).sortedByDescending { it.duration }.map { it.user }
        val second = clips.drop(40).take(40).sortedByDescending { it.duration }.map { it.user }
        waitFor { tiles().isNotEmpty() }
        assertEquals(first.take(tiles().size), tiles())

        waitFor { "2" in pagesAsked() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(38)
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(39)
        // The last of the first page, then the second page's own order, in reading order.
        val expected = first.drop(39) + second
        waitFor { second[0] in tiles() }
        val shown = tiles().dropWhile { it != first[39] }
        assertEquals(expected.take(shown.size), shown)
    }

    @Test
    fun aSearchSavedBeforeTheNewOrdersStillOpens() {
        val saved = org.json.JSONObject().put("tags", org.json.JSONArray(listOf("Asian"))).put("order", "AllTime")
        assertEquals(SearchOrder.AllTime, SearchQuery.fromJson(saved).order)
        SearchOrder.entries.forEach { order ->
            val query = SearchQuery(tags = listOf("Asian"), order = order)
            assertEquals(query, SearchQuery.fromRecent(query.toRecent()))
        }
    }

    private fun soundOnly() {
        app.library.updateSettings { it.copy(soundOnly = true) }
        compose.waitForIdle()
    }

    /** Builds a search for the Asian tag in [order] through the search bar. */
    private fun searchAsian(order: SearchOrder) {
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("asi")
        waitFor { compose.onAllNodesWithText("Asian").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Asian").performClick()
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Newest")))
            .performScrollToIndex(order.ordinal)
        compose.onNodeWithText(order.label).performClick()
        compose.waitForIdle()
        // The builder says when the phone does the sorting, and nothing when the site does.
        assertEquals(order.note != null, phoneSortNoteShown())
        compose.onNodeWithText("Search Asian").performClick()
    }

    /**
     * A search in [order] asks the site for [apiOrder] and shows its first page as [arrange]
     * puts it, in the gallery and the player alike. It asks for no more pages than a search in
     * the site's own order does: the first, and the one the gallery reads ahead.
     */
    private fun checkOrder(
        order: SearchOrder,
        apiOrder: String,
        arrange: (List<FakeRedgifs.Clip>) -> List<FakeRedgifs.Clip>,
    ) {
        searchAsian(order)
        val served = if (apiOrder == "top") clips.sortedByDescending { it.views } else clips
        val expected = arrange(served.take(40)).map { it.user }
        waitFor { tiles().isNotEmpty() && "2" in pagesAsked() }
        // A different order from the site's default, or this would prove nothing.
        assertTrue(expected.take(9) != clips.take(9).map { it.user })
        assertEquals(order.note != null, phoneSortNoteShown())
        checkGalleryAndPlayerAgree(expected, steps = 6)
        assertEquals(setOf(apiOrder), listingRequests().map { it.queryParameter("order") }.toSet())
        assertEquals(listOf("1", "2"), pagesAsked())
    }

    private fun phoneSortNoteShown(): Boolean =
        compose.onAllNodesWithText("Sorted on your phone", substring = true).fetchSemanticsNodes().isNotEmpty()

    /** The searches that asked for a page of clips, leaving out any that only count them. */
    private fun listingRequests() = fake.searchesFor("Asian").filter { it.queryParameter("count") != "1" }

    private fun pagesAsked(): List<String?> = listingRequests().map { it.queryParameter("page") }

    /**
     * The gallery shows exactly [expected], in order, and opening its first tile then swiping
     * [steps] times visits the next tiles one by one.
     */
    private fun checkGalleryAndPlayerAgree(expected: List<String>, steps: Int) {
        waitFor { tiles().isNotEmpty() }
        val shown = tiles()
        assertEquals(expected.take(shown.size), shown)

        compose.onNodeWithContentDescription("Video by ${expected[0]}").performClick()
        waitFor { app.library.history.value.firstOrNull()?.userName == expected[0] }
        repeat(steps) { step ->
            compose.onRoot().performTouchInput { swipeUp() }
            waitFor { app.library.history.value.firstOrNull()?.userName == expected[step + 1] }
        }
        val visited = app.library.history.value.map { it.userName }.reversed()
        assertEquals(expected.take(steps + 1), visited)
    }

    /** The users of the tiles on screen, top to bottom and left to right. */
    private fun tiles(): List<String> =
        descendants(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
            .mapNotNull { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                description?.takeIf { it.startsWith("Video by ") }?.let { node to it.removePrefix("Video by ") }
            }
            // Only tiles at least partly in view, in reading order.
            .filter { it.first.boundsInRoot.bottom > 0f && it.first.boundsInRoot.top < viewHeight() }
            .sortedWith(compareBy({ it.first.boundsInRoot.top }, { it.first.boundsInRoot.left }))
            .map { it.second }

    private fun viewHeight(): Float = compose.onRoot().fetchSemanticsNode().size.height.toFloat()

    private fun descendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { listOf(it) + descendants(it) }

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
