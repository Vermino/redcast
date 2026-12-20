package com.oak404.redcast

import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.GifPage
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.settingsFrom
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screen shape and clip length as filters on the feed itself (issue #16). */
class ClipFilterTest {

    private fun clip(id: String, width: Int = 0, height: Int = 0, length: Double = 10.0) =
        Gif(id, "user", "", "", "", "", length, emptyList(), width, height)

    private fun tall(id: String, length: Double = 10.0) = clip(id, 1080, 1920, length)
    private fun wide(id: String, length: Double = 10.0) = clip(id, 1920, 1080, length)

    private fun Feed.ids() = items.value.map { it.id }

    @Test
    fun lengthAndShapeAreSavedAndOldSettingsStillLoad() {
        val settings = Settings(matchOrientation = true, minClipSec = 15, maxClipSec = 60)
        assertEquals(settings, settingsFrom(JSONObject(settings.toJson().toString())))
        // Settings written before these existed load with no bounds.
        val old = Settings(checkForUpdates = false).toJson().apply {
            remove("minClipSec")
            remove("maxClipSec")
        }
        val read = settingsFrom(JSONObject(old.toString()))
        assertEquals(Settings(checkForUpdates = false), read)
    }

    @Test
    fun soundOnlyIsSavedAndOldSettingsStillLoad() {
        val settings = Settings(soundOnly = true)
        assertEquals(settings, settingsFrom(JSONObject(settings.toJson().toString())))
        val old = Settings(minClipSec = 15).toJson().apply { remove("soundOnly") }
        assertEquals(Settings(minClipSec = 15), settingsFrom(JSONObject(old.toString())))
    }

    @Test
    fun soundOnlyLeavesOutSilentClipsAndKeepsUnknownOnes() {
        val filter = ClipFilter.of(Settings(soundOnly = true), portrait = true, casting = false)
        assertEquals(ClipFilter(soundOnly = true), filter)
        assertTrue(filter.active)
        assertTrue(filter.passes(clip("loud").copy(hasAudio = true)))
        assertTrue(filter.passes(clip("unknown")))
        assertFalse(filter.passes(clip("silent").copy(hasAudio = false)))
        // It applies on the TV too, and off it changes nothing.
        assertTrue(ClipFilter.of(Settings(soundOnly = true), portrait = true, casting = true).soundOnly)
        assertTrue(ClipFilter().passes(clip("silent").copy(hasAudio = false)))
    }

    @Test
    fun soundOnlySpendsTheSamePageBudgetAsTheOtherFilters(): Unit = runBlocking {
        val asked = mutableListOf<Int>()
        val feed = Feed(FeedSource.Trending) { page ->
            asked += page
            GifPage(List(40) { tall("p$page-$it").copy(hasAudio = false) }, pages = Int.MAX_VALUE)
        }
        feed.setFilter(ClipFilter(soundOnly = true))
        feed.loadMore()
        feed.loadMore()
        assertEquals(listOf(1, 2, 3, 4, 5), asked)
        assertTrue(feed.held.value)
        assertTrue(feed.ids().isEmpty())
    }

    @Test
    fun aCapBelowTheMinimumIsDroppedRatherThanShowingNothing() {
        val read = settingsFrom(JSONObject().put("minClipSec", 30).put("maxClipSec", 15))
        assertEquals(30, read.minClipSec)
        assertEquals(0, read.maxClipSec)
        assertEquals(0, settingsFrom(JSONObject().put("minClipSec", -5)).minClipSec)
    }

    @Test
    fun fiveSecondMinimumKeepsTheBoundaryAndUnknownDurations() {
        val filter = ClipFilter.of(Settings(minClipSec = 5), portrait = true, casting = false)
        assertFalse(filter.passes(tall("short", 4.99)))
        assertTrue(filter.passes(tall("exact", 5.0)))
        assertTrue(filter.passes(tall("unknown", 0.0)))
    }

    @Test
    fun lengthBoundsGoByTheWholeSecondsTheGalleryShows() {
        val filter = ClipFilter(minSec = 15, maxSec = 30)
        assertFalse(filter.passes(clip("a", length = 14.9)))
        assertTrue(filter.passes(clip("b", length = 15.0)))
        // Shown as "30s", so it fits a 30 s cap.
        assertTrue(filter.passes(clip("c", length = 30.9)))
        assertFalse(filter.passes(clip("d", length = 31.0)))
        // A clip of unknown length is not left out.
        assertTrue(filter.passes(clip("e", length = 0.0)))
    }

    @Test
    fun squareAndUnsizedClipsShowInBothOrientations() {
        for (portrait in listOf(true, false)) {
            val filter = ClipFilter(portrait = portrait)
            assertTrue(filter.passes(clip("square", 720, 720)))
            assertTrue(filter.passes(clip("unsized")))
        }
        assertFalse(ClipFilter(portrait = false).passes(tall("t")))
        assertFalse(ClipFilter(portrait = true).passes(wide("w")))
    }

    @Test
    fun whileCastingLengthStillAppliesAndTheTvCountsAsWide() {
        val settings = Settings(matchOrientation = true, minClipSec = 15)
        assertEquals(ClipFilter(portrait = true, minSec = 15), ClipFilter.of(settings, portrait = true, casting = false))
        assertEquals(ClipFilter(portrait = false, minSec = 15), ClipFilter.of(settings, portrait = true, casting = true))
        // Shape off: no shape either way, and the length stays.
        val noShape = ClipFilter.of(settings.copy(matchOrientation = false), portrait = true, casting = true)
        assertEquals(ClipFilter(minSec = 15), noShape)
        // A further minimum, such as a toy's, adds on top.
        assertEquals(30, ClipFilter.of(settings, portrait = true, casting = false, extraMinSec = 30).minSec)
    }

    @Test
    fun aFilteredFeedShowsOnlyFittingClipsAndReFiltersWhatsLoaded(): Unit = runBlocking {
        val feed = Feed(FeedSource.Trending) { GifPage(listOf(tall("t1"), wide("w1"), tall("t2"), wide("w2")), pages = 1) }
        feed.setFilter(ClipFilter(portrait = false))
        feed.ensureLoaded(10)
        assertEquals(listOf("w1", "w2"), feed.ids())
        assertEquals(2, feed.filteredOut.value)
        // The phone turns upright.
        feed.setFilter(ClipFilter(portrait = true))
        assertEquals(listOf("t1", "t2"), feed.ids())
        feed.setFilter(ClipFilter())
        assertEquals(listOf("t1", "w1", "t2", "w2"), feed.ids())
    }

    @Test
    fun thePinnedClipStaysWhateverTheFilter(): Unit = runBlocking {
        val feed = Feed(FeedSource.Trending) { GifPage(listOf(tall("t1"), wide("w1"), tall("t2")), pages = 1) }
        feed.setFilter(ClipFilter(portrait = true))
        feed.ensureLoaded(10)
        feed.pin("t1")
        feed.setFilter(ClipFilter(portrait = false))
        assertEquals(listOf("t1", "w1"), feed.ids())
        feed.pin(null)
        assertEquals(listOf("w1"), feed.ids())
    }

    @Test
    fun aReFilterKeepsThePlaceAtTheNextClipStillShown(): Unit = runBlocking {
        val feed = Feed(FeedSource.Trending) {
            GifPage(listOf(tall("t1"), wide("w1"), tall("t2"), tall("t3"), wide("w2"), tall("t4")), pages = 1)
        }
        feed.ensureLoaded(10)
        feed.setFilter(ClipFilter(portrait = false))
        // The top tile was t2, which is upright: the place goes on to w2, the next wide clip.
        assertEquals(1, feed.placeOf("t2", feed.ids()))
        assertEquals(0, feed.placeOf("w1", feed.ids()))
        // Past the last wide clip, it stays with the last one before.
        assertEquals(1, feed.placeOf("t4", feed.ids()))
        feed.rememberScroll(2, 0, "t3")
        assertEquals(1, feed.scrollIndexIn(feed.ids()))
    }

    @Test
    fun aStrictFilterFetchesABoundedNumberOfPagesThenHolds(): Unit = runBlocking {
        val asked = mutableListOf<Int>()
        // Endless pages of upright clips, with a single wide one on page 3.
        val feed = Feed(FeedSource.Trending) { page ->
            asked += page
            GifPage(List(40) { if (page == 3 && it == 0) wide("w$page") else tall("p$page-$it") }, pages = Int.MAX_VALUE)
        }
        feed.setFilter(ClipFilter(portrait = false))
        feed.loadMore()
        assertEquals(listOf(1, 2, 3, 4, 5), asked)
        assertEquals(listOf("w3"), feed.ids())
        assertTrue(feed.held.value)
        assertFalse(feed.exhausted.value)

        // Held: the gallery or the cast queue asking again sends nothing.
        feed.loadMore()
        feed.ensureLoaded(20)
        assertEquals(5, asked.size)

        // The viewer asks for more: another bounded run.
        feed.lookFurther()
        assertEquals(10, asked.size)

        // A change of filter lets loading go on, and shows what is loaded at once.
        feed.setFilter(ClipFilter(portrait = true))
        assertFalse(feed.held.value)
        assertTrue(feed.ids().size > 300)
    }

    @Test
    fun aFilteredLoadGoesOnToAboutAScreenfulThenStops(): Unit = runBlocking {
        val asked = mutableListOf<Int>()
        // Every page has five wide clips among the upright ones.
        val feed = Feed(FeedSource.Trending) { page ->
            asked += page
            GifPage(List(40) { if (it < 5) wide("w$page-$it") else tall("p$page-$it") }, pages = Int.MAX_VALUE)
        }
        feed.setFilter(ClipFilter(portrait = false))
        feed.loadMore()
        assertEquals(listOf(1, 2, 3), asked)
        assertEquals(15, feed.ids().size)
        assertFalse(feed.held.value)
    }

    @Test
    fun unfilteredALoadIsStillOnePage(): Unit = runBlocking {
        val asked = mutableListOf<Int>()
        val feed = Feed(FeedSource.Trending) { page ->
            asked += page
            GifPage(List(40) { tall("p$page-$it") }, pages = Int.MAX_VALUE)
        }
        feed.loadMore()
        assertEquals(listOf(1), asked)
    }

    @Test
    fun aShuffledFeedKeepsTheFilter(): Unit = runBlocking {
        val feed = Feed(FeedSource.Trending) { GifPage(listOf(tall("t1"), wide("w1")), pages = 1) }
        feed.setFilter(ClipFilter(portrait = false))
        val shuffled = feed.shuffled()
        shuffled.ensureLoaded(2)
        assertEquals(listOf("w1"), shuffled.ids())
    }
}
