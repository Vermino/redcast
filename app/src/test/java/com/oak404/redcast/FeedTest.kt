package com.oak404.redcast

import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.GifPage
import com.oak404.redcast.data.Taste
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedTest {

    private fun gif(id: String) = Gif(id, "someone", "", "", "", "", 5.0, emptyList())

    private fun likedFeed(vararg ids: String) =
        Feed(FeedSource.Liked) { GifPage(ids.map(::gif), pages = 1) }

    private fun Feed.ids() = items.value.map { it.id }

    @Test
    fun pinAndUnpinOnlyRerankTheUnplayedTailOfMyMix() = runBlocking {
        val clips = listOf(gif("old"), gif("current"), gif("popular").copy(likes = 100), gif("new").copy(tags = listOf("Leaf")))
        val feed = Feed(FeedSource.Mix) { GifPage(clips, 1) }
        feed.ensureLoaded(4)
        feed.rerankUpcoming("current", Taste().togglePinned("Leaf"))
        assertEquals(listOf("old", "current", "new", "popular"), feed.ids())
        feed.rerankUpcoming("current", Taste())
        assertEquals(clips.map { it.id }, feed.ids())
    }

    @Test
    fun retryReplacesProvisionalPicksWithTheCombinedRankedPage() = runBlocking {
        var attempts = 0
        val feed = Feed(FeedSource.Similar(gif("seed"), listOf("Leaf"))) { page ->
            assertEquals(1, page)
            if (++attempts == 1) GifPage(listOf(gif("sparse"), gif("hidden")), 1, retry = java.io.IOException("partial"))
            else GifPage(listOf(gif("new"), gif("sparse").copy(width = 1200)), 1)
        }
        feed.loadMore()
        assertEquals(listOf("sparse", "hidden"), feed.ids())
        assertEquals("partial", feed.error.value?.message)
        feed.loadMore()
        assertEquals(listOf("new", "sparse"), feed.ids())
        assertEquals(1200, feed.items.value.last().width)
        assertEquals(null, feed.error.value)
    }

    @Test
    fun aNewLikeGoesFirstAndOnlyOnce(): Unit = runBlocking {
        val feed = likedFeed("a", "b")
        feed.ensureLoaded(2)
        feed.prepend(gif("c"))
        feed.prepend(gif("c"))
        feed.prepend(gif("a"))
        assertEquals(listOf("c", "a", "b"), feed.ids())
    }

    @Test
    fun aLikeBeforeTheFirstLoadIsntDoubledByIt(): Unit = runBlocking {
        val feed = likedFeed("a", "b")
        feed.prepend(gif("a"))
        feed.ensureLoaded(3)
        assertEquals(listOf("a", "b"), feed.ids())
    }

    @Test
    fun unlikesComeOut(): Unit = runBlocking {
        val feed = likedFeed("a", "b", "c")
        feed.ensureLoaded(3)
        feed.remove(setOf("a", "c"))
        assertEquals(listOf("b"), feed.ids())
    }

    @Test
    fun aClipPlayedNextGoesRightAfterTheOneNamed(): Unit = runBlocking {
        val feed = likedFeed("a", "b", "c")
        feed.ensureLoaded(3)
        assertTrue(feed.playNext(gif("x"), "a"))
        assertEquals(listOf("a", "x", "b", "c"), feed.ids())
        assertTrue(feed.playNext(gif("y"), "c"))
        assertEquals(listOf("a", "x", "b", "c", "y"), feed.ids())
    }

    @Test
    fun aClipTheFeedAlreadyHasMovesRatherThanShowingTwice(): Unit = runBlocking {
        val feed = likedFeed("a", "b", "c", "d")
        feed.ensureLoaded(4)
        // From further on, and from before.
        assertTrue(feed.playNext(gif("d"), "b"))
        assertEquals(listOf("a", "b", "d", "c"), feed.ids())
        assertTrue(feed.playNext(gif("a"), "d"))
        assertEquals(listOf("b", "d", "a", "c"), feed.ids())
    }

    @Test
    fun nothingMovesForAClipThatCantFollow(): Unit = runBlocking {
        val feed = likedFeed("a", "b")
        feed.ensureLoaded(2)
        assertFalse(feed.playNext(gif("b"), "b"))
        assertFalse(feed.playNext(gif("x"), "gone"))
        assertEquals(listOf("a", "b"), feed.ids())
    }

    @Test
    fun aLaterPageCarriesOnWithoutRepeatingAClipPlayedNext(): Unit = runBlocking {
        val feed = pagedFeed(
            FeedSource.Trending,
            listOf(upload("a", 12.3), upload("b", 20.5)),
            listOf(upload("x", 31.7), upload("c", 44.1)),
        )
        feed.ensureLoaded(2)
        feed.playNext(upload("x", 31.7), "a")
        feed.ensureLoaded(4)
        assertEquals(listOf("a", "x", "b", "c"), feed.ids())
    }

    @Test
    fun theFilterStillAppliesToAClipPlayedNext(): Unit = runBlocking {
        val feed = likedFeed("a", "b")
        feed.ensureLoaded(2)
        feed.setFilter(ClipFilter(minSec = 4))
        feed.playNext(Gif("short", "someone", "", "", "", "", 2.0, emptyList()), "a")
        assertEquals(listOf("a", "b"), feed.ids())
        feed.setFilter(ClipFilter())
        assertEquals(listOf("a", "short", "b"), feed.ids())
    }

    /** A clip that [isRepeat][com.oak404.redcast.data.isRepeat] knows again by its [length]. */
    private fun upload(id: String, length: Double) = Gif(
        id, "someone", "", "", "", "", length, listOf("Beach"), width = 1080, height = 1920,
    )

    private fun pagedFeed(source: FeedSource, vararg pages: List<Gif>) =
        Feed(source) { page -> GifPage(pages[page - 1], pages = pages.size) }

    @Test
    fun aReUploadIsLeftOutOnItsOwnPageAndOnLaterOnes(): Unit = runBlocking {
        val feed = pagedFeed(
            FeedSource.Trending,
            listOf(upload("a", 12.3), upload("a-again", 12.3), upload("b", 20.5)),
            listOf(upload("b-again", 20.5), upload("c", 31.7)),
        )
        feed.ensureLoaded(10)
        assertEquals(listOf("a", "b", "c"), feed.ids())
    }

    @Test
    fun aFeedLooksPastAPageOfNothingButRepeats(): Unit = runBlocking {
        val feed = pagedFeed(
            FeedSource.Trending,
            listOf(upload("a", 12.3)),
            listOf(upload("a-again", 12.3)),
            listOf(upload("b", 20.5)),
            listOf(upload("c", 31.7)),
        )
        feed.loadMore()
        feed.loadMore()
        assertEquals(listOf("a", "b"), feed.ids())
    }

    @Test
    fun aClipPutFirstStaysEvenIfItRepeatsOne(): Unit = runBlocking {
        val feed = pagedFeed(FeedSource.Trending, listOf(upload("a", 12.3)))
        feed.ensureLoaded(1)
        feed.prepend(upload("a-again", 12.3))
        assertEquals(listOf("a-again", "a"), feed.ids())
    }

    @Test
    fun aReUploadOfAClipPutFirstIsLeftOutWhenItsPageLoads(): Unit = runBlocking {
        val feed = pagedFeed(FeedSource.Trending, listOf(upload("a", 12.3), upload("b", 20.5)))
        feed.prepend(upload("a-again", 12.3))
        feed.ensureLoaded(2)
        assertEquals(listOf("a-again", "b"), feed.ids())
    }

    @Test
    fun aShuffledFeedLeavesRepeatsOutToo(): Unit = runBlocking {
        val feed = pagedFeed(FeedSource.Trending, listOf(upload("a", 12.3), upload("a-again", 12.3))).shuffled()
        feed.ensureLoaded(2)
        assertEquals(1, feed.ids().size)
    }

    @Test
    fun clipsThePersonGatheredAllShow(): Unit = runBlocking {
        val gathered = listOf(upload("a", 12.3), upload("a-again", 12.3))
        for (source in listOf(FeedSource.Liked, FeedSource.History, FeedSource.SavedList("Faves"))) {
            val feed = pagedFeed(source, gathered)
            feed.ensureLoaded(2)
            assertEquals(source.title, listOf("a", "a-again"), feed.ids())
        }
    }

    @Test
    fun whatASavedListSuggestsDoesntRepeatIt(): Unit = runBlocking {
        val feed = pagedFeed(
            FeedSource.SavedList("Faves"),
            listOf(upload("a", 12.3)),
            listOf(upload("a-again", 12.3), upload("b", 20.5)),
        )
        feed.ensureLoaded(2)
        assertEquals(listOf("a", "b"), feed.ids())
    }
}
