package com.oak404.redcast

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.auth.Session
import com.oak404.redcast.auth.TokenCapture
import com.oak404.redcast.data.ApiException
import com.oak404.redcast.data.ApiGate
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Feeds
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.RedgifsApi
import com.oak404.redcast.data.Signal
import com.oak404.redcast.ui.FakeRedgifs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What happens when the site, the network or the phone's own saved data misbehaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ResilienceTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun gif(id: String, tags: List<String> = listOf("Beach")) =
        Gif(id, "someone", "https://m/$id.mp4", "https://m/$id-mobile.mp4", "https://m/$id.jpg", "https://m/$id-s.jpg", 5.0, tags)


    /** [FakeRedgifs], except that clip searches are answered with [status] while [failing]. */
    private class Flaky(private val status: Int, private val retryAfter: String? = null) : Interceptor {
        val fake = FakeRedgifs()
        var failing = true
        var searches = 0

        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url
            val search = url.encodedPath == "/v2/gifs/search" || url.encodedPath.contains("/users/")
            if (!search) return fake.intercept(chain)
            searches++
            if (!failing) return fake.intercept(chain)
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Nope")
                .apply { retryAfter?.let { header("Retry-After", it) } }
                .body("".toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun feedsOver(flaky: Flaky): Pair<Feeds, Library> {
        val http = OkHttpClient.Builder().addInterceptor(flaky).build()
        val library = Library(context)
        library.updateTaste { it.record(gif("liked", listOf("Blonde", "Beach")), Signal.Liked) }
        return Feeds(RedgifsApi(Session(context, http), http, quickGate()), library) to library
    }

    /** A gate whose stop without a Retry-After is short enough for a test to wait out. */
    private fun quickGate() = ApiGate(limits = ApiGate.Limits(defaultCoolOffMs = 50, minCoolOffMs = 10, rampMs = 0))

    @Test
    fun aRateLimitStopsEveryRequestUntilTheWaitIsOver(): Unit = runBlocking {
        val fake = FakeRedgifs().apply { rateLimitNext = 1; retryAfter = "1" }
        val http = OkHttpClient.Builder().addInterceptor(fake).build()
        val gate = ApiGate()
        val api = RedgifsApi(Session(context, http, gate = gate), http, gate)

        val first = async(Dispatchers.Default) { api.feed(FeedSource.Tag("Beach"), 1) }
        withTimeout(5_000) { while (fake.limited.isEmpty()) delay(5) }
        assertTrue(gate.coolingOffUntil.value != null)
        // Everything else asked for while the app is told to wait: a listing, a profile-free
        // count, and search suggestions (a reply that is a list, not an object).
        val others = listOf(
            async(Dispatchers.Default) { api.feed(FeedSource.Tag("Blonde"), 1).gifs.size },
            async(Dispatchers.Default) { api.count(com.oak404.redcast.data.SearchQuery(tags = listOf("Asian"))) },
            async(Dispatchers.Default) { api.suggestions("bea").size },
        )

        assertEquals(2, first.await().gifs.size)
        others.awaitAll()
        val limitedAt = fake.requestTimesMs[fake.requests.indexOf(fake.limited.single())]
        val after = fake.requestTimesMs.drop(fake.requests.indexOf(fake.limited.single()) + 1)
        assertEquals(4, after.size)
        assertTrue("sent ${after.map { it - limitedAt }} ms after the 429", after.all { it - limitedAt >= 1_000 })
        assertEquals(null, gate.coolingOffUntil.value)
    }

    @Test
    fun aFeedSaysItIsWaitingDuringACoolOffAndWhenItGoesAgain(): Unit = runBlocking {
        val fake = FakeRedgifs().apply { rateLimitNext = 1; retryAfter = "1" }
        val http = OkHttpClient.Builder().addInterceptor(fake).build()
        val gate = ApiGate()
        val feeds = Feeds(RedgifsApi(Session(context, http, gate = gate), http, gate), Library(context))
        val trending = feeds.create(FeedSource.Trending)
        assertEquals(null, feeds.waiting(trending).first())

        val asked = System.currentTimeMillis()
        val loading = launch(Dispatchers.Default) { trending.loadMore() }
        val waiting = withTimeout(5_000) { feeds.waiting(trending).filterNotNull().first() }
        assertTrue("resumes at +${waiting.resumesAtMs - asked} ms", waiting.resumesAtMs - asked in 900..2_000)

        loading.join()
        assertEquals(null, feeds.waiting(trending).first())
        assertEquals(null, trending.error.value)
        assertTrue(trending.items.value.isNotEmpty())
    }

    @Test
    fun aColdRefreshUsesNewClipsAndContinuesAfterTheExtraPageWithoutFetchingTwice() = runBlocking {
        val fake = FakeRedgifs()
        fake.clips = List(120) { FakeRedgifs.Clip("item$it", "creator$it", listOf("Demo"), FakeRedgifs.NOW - it) }
        val http = OkHttpClient.Builder().addInterceptor(fake).build()
        val library = Library(context)
        library.updateTaste { it.copy(seen = listOf("item0"), hiddenGifs = setOf("item3")) }
        val feeds = Feeds(RedgifsApi(Session(context, http), http, quickGate()), library)
        val first = feeds.create(FeedSource.Mix)
        first.loadMore()
        val old = first.items.value.take(30).map { it.id }.toSet()
        val second = feeds.refreshMix(first, 1, emptyList(), false)
        second.loadMore()
        assertEquals(30, (second.items.value.take(30).map { it.id }.toSet() - old).size)
        second.loadMore()
        val ids = second.items.value.map { it.id }
        assertTrue("item0" !in ids && "item3" !in ids)
        assertEquals(118, ids.distinct().size)
        assertTrue(second.exhausted.value)
        val requests = fake.apiRequests().filter { it.encodedPath.endsWith("/popular") }
        assertEquals(listOf("1", "1", "2", "3"), requests.map { it.queryParameter("page") })
    }

    @Test
    fun aRateLimitedMixSaysSoInsteadOfEnding(): Unit = runBlocking {
        val flaky = Flaky(429)
        val (feeds, _) = feedsOver(flaky)
        val mix = feeds.create(FeedSource.Mix)

        mix.loadMore()

        val error = mix.error.value
        assertTrue("got $error", error is ApiException && error.status == 429)
        assertFalse(mix.exhausted.value)

        // And it picks up again once the site lets requests through.
        flaky.failing = false
        mix.loadMore()
        assertEquals(null, mix.error.value)
        assertTrue(mix.items.value.isNotEmpty())
    }

    @Test
    fun aShortRetryAfterIsWaitedOutOnce(): Unit = runBlocking {
        val flaky = Flaky(429, retryAfter = "1")
        val http = OkHttpClient.Builder().addInterceptor(flaky).build()
        val api = RedgifsApi(Session(context, http), http, quickGate())

        val failed = runCatching { api.feed(FeedSource.Tag("Beach"), 1) }.exceptionOrNull()

        assertTrue(failed is ApiException)
        assertEquals(2, flaky.searches)
    }

    @Test
    fun oneUnreadableSavedClipDoesntCostTheRest() {
        val good = gif("good").toJson()
        context.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putString("history", JSONArray().put(good).put("not a clip").put(JSONObject().put("id", 7)).toString())
            .putString("lists", JSONObject().put("Keep", JSONArray().put("junk").put(good)).put("Odd", "not a list").toString())
            .putString("searches", JSONArray().put("beach").put(JSONObject.NULL).toString())
            .commit()

        val library = Library(context)

        assertEquals(listOf("good"), library.history.value.map { it.id })
        assertEquals(listOf("good"), library.lists.value.getValue("Keep").map { it.id })
        assertEquals(emptyList<Gif>(), library.lists.value.getValue("Odd"))
        assertEquals("beach", library.searches.value.first())
    }

    @Test
    fun leavingTheAppSavesWhatWasStillWaiting() {
        val library = Library(context)
        library.addToList("Keep", gif("justsaved"))

        library.flush()

        val saved = java.io.File(context.filesDir, "library/lists.json").takeIf { it.exists() }?.readText()
        assertTrue("got $saved", saved.orEmpty().contains("justsaved"))
    }

    @Test
    fun recordsFromTheOldPreferencesFileAreMovedToFilesOfTheirOwn() {
        val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("age_confirmed", true)
            .putString("lists", JSONObject().put("Keep", JSONArray().put(gif("old").toJson())).toString())
            .putString("history", JSONArray().put(gif("watched").toJson()).toString())
            .putString("searches", JSONArray().put("beach").toString())
            .commit()

        val library = Library(context)
        assertEquals(listOf("old"), library.lists.value.getValue("Keep").map { it.id })
        // A change made before the move must win over the old copy.
        library.addToList("Keep", gif("new"))
        library.flush()

        assertFalse(prefs.contains("lists") || prefs.contains("history") || prefs.contains("searches"))
        assertTrue(prefs.getBoolean("age_confirmed", false))
        val reopened = Library(context)
        assertEquals(listOf("old", "new"), reopened.lists.value.getValue("Keep").map { it.id })
        assertEquals(listOf("watched"), reopened.history.value.map { it.id })
        assertEquals(listOf("beach"), reopened.searches.value)
    }

    @Test
    fun aSaveThatWasCutShortLeavesTheLastGoodCopy() {
        Library(context).apply { addToList("Keep", gif("safe")); flush() }
        // What a write interrupted part-way leaves behind, on old and new Android alike.
        java.io.File(context.filesDir, "library/lists.json.new").writeText("{\"Keep\":[{\"id\":\"half")

        assertEquals(listOf("safe"), Library(context).lists.value.getValue("Keep").map { it.id })
    }

    /** Answers every request with [body], as a block page or a changed API would. */
    private fun answering(body: String) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("text/html".toMediaType()))
            .build()
    }.build()

    @Test
    fun aGuestSignInThatIsntTheUsualReplyFailsLikeAnyRequest(): Unit = runBlocking {
        // Launch asks for the trending tags, and only expects that to fail as an IOException.
        listOf("<html>Checking your browser</html>", "{}", "[]", """{"token":null}""").forEach { body ->
            val http = answering(body)
            val api = RedgifsApi(Session(context, http), http)
            val failure = runCatching { api.trendingTags() }.exceptionOrNull()
            assertTrue("$body gave $failure", failure is java.io.IOException)
        }
    }

    @Test
    fun aReplyWithFieldsOfTheWrongKindSaysTheSiteChanged(): Unit = runBlocking {
        val fake = FakeRedgifs()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.encodedPath != "/v2/tags/trending") return@addInterceptor fake.intercept(chain)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"tags":["Blonde","Beach"]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val api = RedgifsApi(Session(context, http), http)

        val failure = runCatching { api.trendingTags() }.exceptionOrNull()

        assertTrue("got $failure", failure is com.oak404.redcast.data.ApiChangedException)
        assertTrue(api.changed.value != null)
    }

    /** A token the app reads as [subject]'s, running out [validForSec] from now. */
    private fun jwt(subject: String, validForSec: Long): String {
        val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
        val claims = JSONObject().put("sub", subject).put("exp", System.currentTimeMillis() / 1000 + validForSec)
        return "x." + encoder.encodeToString(claims.toString().toByteArray()) + ".x"
    }

    private fun signedInWith(token: String) {
        context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().putString("user_token", token).commit()
    }

    @Test
    fun publicFeedsDontWaitOutASlowRenewal(): Unit = runBlocking {
        signedInWith(jwt("someone", validForSec = -60))
        val http = OkHttpClient.Builder().addInterceptor(FakeRedgifs()).build()
        val fresh = jwt("someone", validForSec = 3600)
        var renewals = 0
        val session = Session(
            context,
            http,
            renewer = {
                renewals++
                kotlinx.coroutines.delay(1_500)
                TokenCapture.Renewal.Renewed(fresh)
            },
            publicWaitMs = 100,
        )

        val started = System.currentTimeMillis()
        val guest = session.anyToken()
        assertTrue("waited ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 1_000)
        assertTrue(guest != fresh)

        // What needs the account still waits for it, on the same renewal rather than a second one.
        assertEquals(fresh, session.userToken())
        assertEquals(fresh, session.anyToken())
        assertEquals(1, renewals)
    }

    @Test
    fun guestLikesFromAnOlderInstallDoNotEarnAnotherVoteAfterReliking() {
        val clip = gif("one", listOf("Leaf"))
        val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
        val scores = JSONObject().put("tags", JSONObject().put("Leaf", 3.0))
            .put("creators", JSONObject().put(clip.userName, 3.0))
        val lists = JSONObject().put("Liked", JSONArray().put(clip.toJson()))
        prefs.edit().putString("taste", scores.toString()).putString("lists", lists.toString()).commit()
        val library = Library(context)
        val initial = library.taste.value
        assertEquals(3.0, initial.tagScores.getValue("Leaf"), 0.0)
        val restored = initial.likeChanged(clip, false).likeChanged(clip, true)
        assertEquals(initial.tagScores, restored.tagScores)
        assertEquals(initial.creatorScores, restored.creatorScores)
    }

    @Test
    fun aClipMovingToTheFirstPageIsNotEnoughToProveANewLike() {
        val before = RedgifsApi.LikeSummary("other", 100)
        assertFalse(before.added("prior", RedgifsApi.LikeSummary("prior", 99)))
        assertFalse(before.added("prior", RedgifsApi.LikeSummary("prior", 100)))
        assertFalse(before.added("prior", RedgifsApi.LikeSummary("another", 101)))
        assertTrue(before.added("new", RedgifsApi.LikeSummary("new", 101)))
    }

    @Test
    fun aRateLimitedLikeCannotRetryAsANewLogin() = runBlocking {
        val fake = FakeRedgifs().apply { rateLimitNext = 1 }
        val http = OkHttpClient.Builder().addInterceptor(fake).build()
        val session = Session(context, http)
        fake.signIn(session, "first")
        val api = RedgifsApi(session, http)
        val result = async { runCatching { api.setLiked("demo", true, null, 1) } }
        withTimeout(5_000) { api.coolingOffUntil.filterNotNull().first() }
        fake.signIn(session, "second")
        assertTrue(result.await().exceptionOrNull() is com.oak404.redcast.data.SignInRequiredException)
        assertEquals(listOf("demo" to "PUT"), fake.likes.toList())
    }

    @Test
    fun aRenewalFinishingAfterANewLoginCannotReplaceTheNewAccount() = runBlocking {
        signedInWith(jwt("old", validForSec = -60))
        val began = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val session = Session(context, OkHttpClient(), renewer = {
            began.complete(Unit)
            release.await()
            TokenCapture.Renewal.Renewed(jwt("old", validForSec = 3600))
        })
        val old = async { session.userToken() }
        began.await()
        val updated = jwt("new", validForSec = 3600)
        session.onUserTokenCaptured(updated)
        release.complete(Unit)
        assertTrue(old.await() == null)
        assertTrue(session.userToken() == updated)
    }

    @Test
    fun signingOutDuringARenewalStaysSignedOut() {
        signedInWith(jwt("someone", validForSec = -60))
        val http = OkHttpClient.Builder().addInterceptor(FakeRedgifs()).build()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val session = Session(
            context,
            http,
            renewer = {
                gate.await()
                TokenCapture.Renewal.Renewed(jwt("someone", validForSec = 3600))
            },
            publicWaitMs = 50,
        )
        runBlocking { session.anyToken() }

        // Signing out clears the WebView's cookies on the main thread, which is this one: let it
        // run from another thread and keep the main thread's queue moving until it is done.
        val signingOut = kotlin.concurrent.thread { runBlocking { session.signOut() } }
        while (signingOut.isAlive) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        gate.complete(Unit)

        assertEquals(null, runBlocking { session.userToken() })
        assertFalse(session.signedIn.value)
    }

    @Test
    fun aSlowPageIsntMistakenForBeingSignedOut() {
        val ended = TokenCapture.Renewal.SessionEnded
        val failed = TokenCapture.Renewal.Failed
        // The site's first requests were a guest's, but the page never finished loading.
        assertEquals(failed, TokenCapture.renewalOutcome(null, sawGuestToken = true, pageLoaded = false))
        assertEquals(ended, TokenCapture.renewalOutcome(null, sawGuestToken = true, pageLoaded = true))
        assertEquals(failed, TokenCapture.renewalOutcome(null, sawGuestToken = false, pageLoaded = true))
        assertEquals(TokenCapture.Renewal.Renewed("t"), TokenCapture.renewalOutcome("t", sawGuestToken = true, pageLoaded = true))
    }
}
