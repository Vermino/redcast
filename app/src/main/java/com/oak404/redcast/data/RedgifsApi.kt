package com.oak404.redcast.data

import android.net.Uri
import com.oak404.redcast.auth.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

class ApiException(val status: Int, val code: String?, message: String) : IOException(message)

class SignInRequiredException : IOException("Sign in to see this")

class RedgifsApi(
    private val session: Session,
    private val http: OkHttpClient,
    /** Shared with [Session]'s guest sign-in, so a 429 anywhere stops every request. */
    val gate: ApiGate = ApiGate(),
    cacheClockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {

    private val cache = ReplyCache(cacheClockMs)
    internal val accountVersion get() = session.accountVersion.value

    /** While RedGIFs has asked the app to wait, when requests go again (wall-clock ms). */
    val coolingOffUntil: StateFlow<Long?> get() = gate.coolingOffUntil

    private val _changed = MutableStateFlow<ApiChangedException?>(null)

    /** The last reply Redcast couldn't read, so the app can say RedGIFs changed something. */
    val changed: StateFlow<ApiChangedException?> = _changed.asStateFlow()

    fun dismissChanged() {
        _changed.value = null
    }

    /** [fresh] asks the site even when a recent copy is kept, as a check for new clips must. */
    suspend fun feed(source: ApiFeed, page: Int, count: Int = PAGE_SIZE, fresh: Boolean = false): GifPage = reading {
        val paging = "count=$count&page=$page"
        val path = when (source) {
            FeedSource.Trending -> "v2/feeds/trending/popular?$paging"
            FeedSource.ForYou -> "v2/feeds/for-you?$paging"
            FeedSource.Liked -> "v2/feeds/liked?$paging"
            is FeedSource.Search ->
                "v2/gifs/search?query=${Uri.encode(source.query)}&order=trending&$paging"
            is FeedSource.Tag ->
                "v2/gifs/search?tags=${Uri.encode(source.name)}&order=trending&$paging"
            is FeedSource.Query ->
                "v2/gifs/search?${source.search.apiParams(Uri::encode)}&$paging"
            is FeedSource.CreatorGifs ->
                "v2/users/${Uri.encode(source.userName)}/search?order=${source.order}&$paging"
        }
        // Someone's own feeds change with every like; everything else can be kept a while.
        val keepMs = if (source.requiresUser) 0L else FEED_KEEP_MS
        parseGifPage(call(path, requiresUser = source.requiresUser, keepMs = keepMs, fresh = fresh))
    }

    /** How many clips match [query], capped by the site at 10,000. One tiny request. */
    suspend fun count(query: SearchQuery): Int = reading {
        val json = call("v2/gifs/search?${query.apiParams(Uri::encode)}&count=1&page=1", requiresUser = false, keepMs = COUNT_KEEP_MS)
        if (!json.has("total") && !json.has("pages")) throw ApiChangedException("search results")
        json.optInt("total", json.optInt("pages"))
    }

    suspend fun sharedClip(id: String): Gif = reading {
        val reply = call("v2/gifs/${Uri.encode(id)}", requiresUser = false, keepMs = FEED_KEEP_MS)
        reply.optJSONObject("gif")?.let(::parseGif)
            ?.takeIf { it.id.equals(id, ignoreCase = true) && it.hasSiteMedia() }
            ?: throw IOException("This clip is unavailable")
    }

    suspend fun recommended(gifId: String): List<Gif> = reading {
        parseGifPage(call("v2/recommend/gifs/${Uri.encode(gifId)}/quick", requiresUser = false, keepMs = FEED_KEEP_MS)).gifs
    }

    suspend fun profile(userName: String): Profile = reading {
        parseProfile(call("v1/users/${Uri.encode(userName)}", requiresUser = false, keepMs = PROFILE_KEEP_MS))
    }

    suspend fun trendingTags(): List<TrendingTag> = reading {
        val tags = call("v2/tags/trending", requiresUser = false, keepMs = TAGS_KEEP_MS).optJSONArray("tags")
            ?: throw ApiChangedException("tag list")
        List(tags.length()) { tags.getJSONObject(it) }
            .map { TrendingTag(it.optString("name"), it.optLong("count")) }
    }

    suspend fun suggestions(query: String, limit: Int = MAX_SUGGESTIONS): List<Suggestion> = reading {
        val list = callArray("v2/search/suggest?query=${Uri.encode(query)}", keepMs = TAGS_KEEP_MS)
        List(list.length()) { list.optJSONObject(it) ?: JSONObject() }
            .map { Suggestion(it.optString("text"), it.optString("type") == "tag", it.optLong("gifs")) }
            .filter { it.text.isNotEmpty() }
            .take(limit)
    }

    /** How many clips carry exactly [tag], or null when the site doesn't know the tag. */
    suspend fun tagSize(tag: String): Long? =
        suggestions(tag, limit = Int.MAX_VALUE).firstOrNull { it.isTag && it.text.equals(tag, ignoreCase = true) }?.clips

    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: ApiChangedException) {
        _changed.value = e
        throw e
    } catch (e: JSONException) {
        // A field of the wrong kind deep in a reply: the same news as a missing one, not a crash.
        throw ApiChangedException("replies").also { _changed.value = it }
    }

    suspend fun setFollowing(userName: String, following: Boolean) {
        call(
            "v1/me/follows/${Uri.encode(userName)}",
            requiresUser = true,
            method = if (following) "PUT" else "DELETE",
        )
    }

    suspend fun following(page: Int): List<Creator> = reading {
        parseCreators(call("v2/me/following?count=$PAGE_SIZE&page=$page", requiresUser = true))
    }

    suspend fun myUserName(): String? =
        call("v1/me", requiresUser = true).optString("username").ifEmpty { null }

    internal data class LikeSummary(val newest: String?, val total: Long) {
        fun added(id: String, after: LikeSummary?) = newest != id && after?.newest == id && after.total == total + 1
    }

    /** A bounded observation for an unknown initial state. No account-wide scan. */
    internal suspend fun likeSummary(): LikeSummary? = try {
        val json = call("v2/feeds/liked?count=1&page=1", requiresUser = true)
        val total = json.optLong("total", -1)
        val newest = json.optJSONArray("gifs")?.optJSONObject(0)?.optString("id")?.takeIf(String::isNotEmpty)
        if (total < 0 || (total > 0 && newest == null)) null else LikeSummary(newest, total)
    } catch (_: IOException) { null }

    /** [position] counts from 1, as on the site. */
    suspend fun setLiked(gifId: String, liked: Boolean, from: FeedSource?, position: Int) {
        val body = if (liked) likeBody(from, position) else JSONObject().put("context", JSONObject.NULL)
        call(
            "v2/gifs/${Uri.encode(gifId)}/like",
            requiresUser = true,
            method = if (liked) "PUT" else "DELETE",
            body = body,
        )
    }

    /** [keepMs] above 0 keeps a GET's reply that long, and joins an identical one on its way. */
    private suspend fun call(
        path: String,
        requiresUser: Boolean,
        method: String = "GET",
        body: JSONObject? = null,
        keepMs: Long = 0,
        fresh: Boolean = false,
    ): JSONObject {
        if (method != "GET") return exchange(path, requiresUser, method, body).unwrap().also { cache.clear() }
        if (keepMs <= 0) return exchange(path, requiresUser, method, body).unwrap()
        return cache.get(cacheKey(path, requiresUser), keepMs, fresh) { exchange(path, requiresUser, method, body).unwrap() }
    }

    private suspend fun callArray(path: String, keepMs: Long): JSONArray = cache.get(cacheKey(path, false), keepMs) {
        val reply = exchange(path, requiresUser = false, method = "GET", body = null)
        if (reply.status !in 200..299) reply.unwrap()
        runCatching { JSONArray(reply.text) }.getOrNull() ?: throw ApiChangedException("search suggestions")
    }

    // Signed in or not can change what a listing shows, so the two are kept apart.
    private fun cacheKey(path: String, requiresUser: Boolean) = "$path|$requiresUser|${session.signedIn.value}"

    /** Sends [path], once more after a rate limit's wait, and once more with a new token after a 401. */
    private suspend fun exchange(path: String, requiresUser: Boolean, method: String, body: JSONObject?): Reply {
        val account = if (requiresUser) session.accountVersion.value else null
        var token = token(requiresUser)
        var reply = send(path, token, method, body, account)
        // Rate limited: the gate now holds every request until the wait is over; then one more try.
        if (reply.status == 429) reply = send(path, token, method, body, account)
        if (reply.status != 401) return reply

        // Expired or revoked: get a new token once, then let any second failure surface.
        if (account != null && session.accountVersion.value != account) throw SignInRequiredException()
        session.invalidate(token)
        token = token(requiresUser)
        return send(path, token, method, body, account)
    }

    private suspend fun token(requiresUser: Boolean): String =
        if (requiresUser) session.userToken() ?: throw SignInRequiredException()
        else session.anyToken()

    // Waiting for the gate happens off the main thread along with the request itself.
    private suspend fun send(path: String, token: String, method: String, json: JSONObject?, account: Long?): Reply =
        withContext(Dispatchers.IO) {
            gate.withPermit {
                if (account != null && session.accountVersion.value != account) throw SignInRequiredException()
                sendNow(path, token, method, json).also { reply ->
                    if (account != null && session.accountVersion.value != account) throw SignInRequiredException()
                    // Before the slot is given up, so nothing waiting slips out ahead of the stop.
                    if (reply.status == 429) gate.onRateLimited(reply.retryAfterSec.takeIf { it >= 0 })
                    else if (reply.status in 200..299) gate.onSuccess()
                }
            }
        }

    private fun sendNow(path: String, token: String, method: String, json: JSONObject?): Reply {
        val body = (json ?: if (method == "PUT") JSONObject() else null)?.toString()?.toRequestBody(JSON)
        val request = Request.Builder()
            .url("$API_BASE/$path")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", Session.USER_AGENT)
            .method(method, body)
            .build()
        return http.newCall(request).execute().use { response ->
            Reply(
                response.code,
                response.body?.string().orEmpty(),
                response.header("Retry-After")?.trim()?.toIntOrNull() ?: -1,
            )
        }
    }

    /** [retryAfterSec] is the reply's Retry-After in seconds, or -1 without one. */
    private class Reply(val status: Int, val text: String, val retryAfterSec: Int = -1) {
        fun unwrap(): JSONObject {
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (status in 200..299) {
                // An empty reply is fine for a like or a follow; one that isn't JSON at all is not.
                return json ?: if (text.isBlank()) JSONObject() else throw ApiChangedException("replies")
            }
            if (status == 429) {
                throw ApiException(status, "RateLimited", "RedGIFs is limiting requests. Try again in a minute.")
            }
            val error = json?.optJSONObject("error")
            throw ApiException(
                status,
                error?.optString("code"),
                error?.optString("message").orEmpty().ifEmpty { "Request failed ($status)" },
            )
        }
    }

    companion object {
        const val API_BASE = "https://api.redgifs.com"
        const val PAGE_SIZE = 40
        private const val FEED_KEEP_MS = 3 * 60_000L
        private const val COUNT_KEEP_MS = 5 * 60_000L
        private const val PROFILE_KEEP_MS = 5 * 60_000L
        private const val TAGS_KEEP_MS = 10 * 60_000L
        private const val MAX_SUGGESTIONS = 8
        private val JSON = "application/json".toMediaType()
    }
}

internal fun likeBody(from: FeedSource?, position: Int): JSONObject = JSONObject()
    .put("context", JSONObject.NULL)
    .put("source", from?.likeSource ?: "watch")
    .put("source_id", from?.likeSourceId ?: JSONObject.NULL)
    .put("position", position.coerceAtLeast(1))
