package com.oak404.redcast.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.GifPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SimilarPageTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ifPlaybackTakesTheOnlyPickTheSheetFetchesAnotherPage() {
        val requests = mutableListOf<Int>()
        val current = mutableStateOf("seed")
        fun clip(id: String) = Gif(id, id, "", "", "", "", 8.0, emptyList())
        val feed = Feed(FeedSource.Similar(clip("seed"), emptyList())) { page ->
            requests.add(page)
            GifPage(listOf(clip("pick$page")), 2)
        }
        compose.setContent { SimilarClips(feed, setOf("seed", current.value)) {} }
        compose.onNodeWithContentDescription("Similar video by pick1").assertExists()
        compose.runOnIdle { current.value = "pick1" }
        compose.onNodeWithContentDescription("Similar video by pick2").assertExists()
        compose.onNodeWithContentDescription("Similar video by pick1").assertDoesNotExist()
        assertEquals(listOf(1, 2), requests)
    }
}
