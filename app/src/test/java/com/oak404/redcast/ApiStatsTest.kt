package com.oak404.redcast

import com.oak404.redcast.data.ApiStats
import com.oak404.redcast.ui.FakeRedgifs
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiStatsTest {

    @Test
    fun endpointsLoseIdsNamesAndQueries() {
        fun path(url: String) = ApiStats.endpointOf(url.toHttpUrl()).path
        assertEquals("/v2/gifs/search", path("https://api.redgifs.com/v2/gifs/search?tags=a&page=2"))
        assertEquals("/v2/users/{name}/search", path("https://api.redgifs.com/v2/users/someone/search?order=new"))
        assertEquals("/v1/users/{name}", path("https://api.redgifs.com/v1/users/someone"))
        assertEquals("/v2/recommend/gifs/{id}/quick", path("https://api.redgifs.com/v2/recommend/gifs/abc/quick"))
        assertEquals("/v2/gifs/{id}/like", path("https://api.redgifs.com/v2/gifs/abc/like"))
        assertEquals("/v1/me/follows/{name}", path("https://api.redgifs.com/v1/me/follows/someone"))
        assertEquals("/*.mp4", path("https://media.redgifs.com/SomeClipName.mp4"))
        assertEquals("media.redgifs.com", ApiStats.endpointOf("https://media.redgifs.com/x.jpg".toHttpUrl()).host)
    }

    @Test
    fun countsRequestsAndKeepsEachRateLimitWithItsWait() {
        val fake = FakeRedgifs().apply { rateLimitNext = 1; retryAfter = "7" }
        val stats = ApiStats { 1234L }
        val http = OkHttpClient.Builder().addInterceptor(stats).addInterceptor(fake).build()
        repeat(2) {
            http.newCall(Request.Builder().url("https://api.redgifs.com/v2/gifs/search?tags=Beach").build()).execute().close()
        }
        http.newCall(Request.Builder().url("https://api.redgifs.com/v2/tags/trending").build()).execute().close()

        val snapshot = stats.snapshot.value
        assertEquals(2, snapshot.counts[ApiStats.Endpoint("api.redgifs.com", "/v2/gifs/search")])
        assertEquals(3, snapshot.total)
        assertEquals(1, snapshot.rateLimitCount)
        assertEquals(
            ApiStats.RateLimit(1234L, ApiStats.Endpoint("api.redgifs.com", "/v2/gifs/search"), "7"),
            snapshot.rateLimits.single(),
        )
    }
}
