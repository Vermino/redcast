package com.oak404.redcast.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Signal
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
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
 * How many requests the app makes to open on My Mix and scroll through three pages of it,
 * against a [FakeRedgifs] with plenty of clips for every tag and creator in the mix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class RequestBudgetTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    @Before
    fun launch() {
        fake.clips = List(480) { i ->
            FakeRedgifs.Clip(
                "clip$i",
                "user${i % 12}",
                listOf("Tag${i % 8}", "Tag${(i / 8) % 8}", "Tag${(i / 64) % 8}").distinct(),
                FakeRedgifs.NOW - i,
            )
        }
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(fake).build()
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false).toJson().toString())
            .commit()
        // A taste with five tags and four creators ahead of the rest: a full My Mix.
        app.library.updateTaste { taste ->
            (0 until 5).fold(taste) { t, i ->
                val liked = Gif("liked$i", "user${i % 4}", "", "", "", "", 5.0, listOf("Tag$i"))
                (0..(5 - i)).fold(t) { acc, _ -> acc.record(liked, Signal.Liked) }
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun openingOnMyMixAndScrollingThreePagesStaysWithinBudget() {
        lateinit var viewModel: MainViewModel
        scenario.onActivity { viewModel = ViewModelProvider(it)[MainViewModel::class.java] }
        waitFor { viewModel.mix.items.value.isNotEmpty() && !viewModel.mix.loading.value }
        val firstPage = viewModel.mix.items.value.size

        // Reaching the end of the grid asks the feed for its next page; twice is three pages.
        repeat(2) { runBlocking { viewModel.mix.loadMore() } }
        // Let launch's delayed work (new-clip counts, the tag row) run as well.
        idleFor(3_000)

        val api = fake.apiRequests()
        val byEndpoint = api.groupingBy { com.oak404.redcast.data.ApiStats.endpointOf(it).path }.eachCount()
        println("MY_MIX_BUDGET requests=${api.size} clips=${viewModel.mix.items.value.size} firstPage=$firstPage $byEndpoint")
        assertTrue(viewModel.mix.items.value.size > firstPage)
        assertTrue("made ${api.size} requests: $byEndpoint", api.size <= MAX_REQUESTS)
    }

    @Test
    fun refreshRotatesTheMixWithinFourRequestsPerPage() {
        lateinit var vm: MainViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
        waitFor { vm.mix.items.value.size >= 30 && !vm.mix.loading.value }
        val first = vm.mix
        val old = first.items.value.take(30).map { it.id }.toSet()
        val before = fake.apiRequests().size
        compose.onNodeWithContentDescription("Refresh My Mix").performClick()
        waitFor { vm.mix !== first && vm.mix.items.value.size >= 30 && !vm.mix.loading.value }
        val refreshed = vm.mix
        val next = refreshed.items.value.take(30).map { it.id }.toSet()
        assertTrue("refresh changed ${(next - old).size} clips", (next - old).size >= 24)
        assertTrue(fake.apiRequests().drop(before).count { it.encodedPath != "/v2/tags/trending" } <= 8)
        // Let the Material refresh indicator finish hiding before pulling again.
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithTag("mix-gallery").performTouchInput {
            swipeDown(startY = height * .2f, endY = height * .85f, durationMillis = 600)
        }
        compose.mainClock.advanceTimeBy(600)
        waitFor { vm.mix !== refreshed && vm.mix.items.value.size >= 30 && !vm.mix.loading.value }
        val pulled = vm.mix.items.value.take(30).map { it.id }.toSet()
        assertTrue("pull changed ${(pulled - next).size} clips", (pulled - next).size >= 24)
        println("MIX_FRESHNESS button=${(next - old).size}/30 pull=${(pulled - next).size}/30")
    }

    @Test
    fun settingsShowRequestsPerEndpointAndEachRateLimit() {
        fake.rateLimitNext = 1
        fake.retryAfter = "1"
        lateinit var viewModel: MainViewModel
        scenario.onActivity { viewModel = ViewModelProvider(it)[MainViewModel::class.java] }
        waitFor { viewModel.mix.items.value.isNotEmpty() && !viewModel.mix.loading.value }

        scenario.onActivity { viewModel.openSettings(SettingsPage.About) }
        compose.onNodeWithText("Requests this session").performScrollTo().performClick()
        waitFor { compose.onAllNodesWithText("1 limited by RedGIFs", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("api.redgifs.com/v2/gifs/search").assertExists()
        compose.onNodeWithText("api.redgifs.com/v2/users/{name}/search").assertExists()
        compose.onNodeWithText("wait 1s").assertExists()
    }

    private fun idleFor(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

    private fun waitFor(timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out. Requests:\n" + fake.requests.joinToString("\n"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

    private companion object {
        /**
         * 38 on main before issue #15 (nine requests a My Mix page), 18 after it (four a page);
         * the numbers are on the issue. A little room, so the cut stays in place.
         */
        const val MAX_REQUESTS = 20
    }
}
