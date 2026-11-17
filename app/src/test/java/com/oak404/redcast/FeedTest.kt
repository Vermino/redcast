package com.oak404.redcast

import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.GifPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedTest {

    private fun gif(id: String) = Gif(id, "someone", "", "", "", "", 5.0, emptyList())

    private fun likedFeed(vararg ids: String) =
        Feed(FeedSource.Liked) { GifPage(ids.map(::gif), pages = 1) }

    private fun Feed.ids() = items.value.map { it.id }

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

    private fun clip(id: String, sec: Double) = Gif(id, "someone", "", "", "", "", sec, emptyList())

    @Test
    fun aFilteredFeedKeepsTheTappedClipInPlaceAndOnlyLongerOnesAround(): Unit = runBlocking {
        val pages = listOf(
            listOf(clip("a", 6.0), clip("b", 40.0), clip("c", 8.0)),
            listOf(clip("d", 7.0), clip("e", 5.0)),
            listOf(clip("f", 60.0)),
        )
        val feed = Feed(FeedSource.Liked) { page -> GifPage(pages[page - 1], pages = pages.size) }
        feed.ensureLoaded(3)
        val long = feed.filtered(clip("c", 8.0)) { it.durationSec >= 30 }
        // b came before the tapped clip, so it stays before it: the next clip is never one from higher up.
        assertEquals(listOf("b", "c"), long.ids())
        // The next page has nothing long enough, so it reads on to the one after.
        long.loadMore()
        assertEquals(listOf("b", "c", "f"), long.ids())
        // The full listing is untouched.
        assertEquals(listOf("a", "b", "c"), feed.ids())
    }
}
