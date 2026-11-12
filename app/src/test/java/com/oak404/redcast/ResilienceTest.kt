package com.oak404.redcast

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.auth.Session
import com.oak404.redcast.auth.TokenCapture
import com.oak404.redcast.data.ApiException
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Feeds
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.RedgifsApi
import com.oak404.redcast.data.Signal
import com.oak404.redcast.ui.FakeRedgifs
import kotlinx.coroutines.runBlocking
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
        return Feeds(RedgifsApi(Session(context, http), http), library) to library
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
        val api = RedgifsApi(Session(context, http), http)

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
