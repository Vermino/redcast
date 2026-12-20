package com.oak404.redcast

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.auth.Session
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Feeds
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.RedgifsApi
import com.oak404.redcast.data.TagSizes
import com.oak404.redcast.ui.FakeRedgifs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Replies kept for a few minutes, identical requests joined, tag sizes kept on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ApiCacheTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val fake = FakeRedgifs()
    private val http = OkHttpClient.Builder().addInterceptor(fake).build()
    private var nowMs = 0L
    private val api = RedgifsApi(Session(context, http), http, cacheClockMs = { nowMs })

    private fun hits(path: String) = fake.requests.count { it.encodedPath == path }

    @Test
    fun aPageAskedForAgainSoonIsNotFetchedAgain(): Unit = runBlocking {
        api.feed(FeedSource.Tag("Beach"), 1)
        nowMs += 2 * 60_000
        api.feed(FeedSource.Tag("Beach"), 1)
        assertEquals(1, hits("/v2/gifs/search"))

        // Another page, or the same one a while later, is asked for.
        api.feed(FeedSource.Tag("Beach"), 2)
        nowMs += 2 * 60_000
        api.feed(FeedSource.Tag("Beach"), 1)
        assertEquals(3, hits("/v2/gifs/search"))
    }

    @Test
    fun aCheckForNewClipsAlwaysAsks(): Unit = runBlocking {
        api.feed(FeedSource.Tag("Beach"), 1)
        api.feed(FeedSource.Tag("Beach"), 1, fresh = true)
        assertEquals(2, hits("/v2/gifs/search"))
    }

    @Test
    fun identicalRequestsAtOnceGoOutOnce(): Unit = runBlocking {
        List(6) { async(Dispatchers.Default) { api.trendingTags() } }.awaitAll()
        List(6) { async(Dispatchers.Default) { api.count(com.oak404.redcast.data.SearchQuery(tags = listOf("Asian"))) } }.awaitAll()
        assertEquals(1, hits("/v2/tags/trending"))
        assertEquals(1, hits("/v2/gifs/search"))
    }

    @Test
    fun suggestionsAndTagSizesAreKeptToo(): Unit = runBlocking {
        api.suggestions("Beach")
        api.tagSize("Beach")
        assertEquals(1, hits("/v2/search/suggest"))
    }

    @Test
    fun tagSizesOutliveTheSession(): Unit = runBlocking {
        val prefs = context.getSharedPreferences("tag_sizes_test", Context.MODE_PRIVATE)
        val clip = Gif("c", "u", "", "", "", "", 5.0, listOf("Blonde", "Beach", "Sunset"))
        Feeds(api, Library(context), TagSizes(prefs)).similarTags(clip)
        assertEquals(3, hits("/v2/search/suggest"))

        // A new start of the app: new objects, nothing kept in memory.
        val again = RedgifsApi(Session(context, http), http)
        Feeds(again, Library(context), TagSizes(prefs)).similarTags(clip)
        assertEquals(3, hits("/v2/search/suggest"))
    }
}
