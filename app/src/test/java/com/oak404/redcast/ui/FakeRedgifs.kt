package com.oak404.redcast.ui

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import com.oak404.redcast.auth.Session

/**
 * Answers the app's requests the way RedGIFs does, from a few made-up clips, so UI tests run
 * without the network. Every request is recorded in [requests].
 */
class FakeRedgifs : Interceptor {

    data class Clip(
        val id: String,
        val user: String,
        val tags: List<String>,
        val created: Long,
        val width: Int = 0,
        val height: Int = 0,
        val duration: Double = 8.0,
        val likes: Long = 0,
        val views: Long = 0,
        /** Left out of the reply when null, as when the site doesn't say. */
        val hasAudio: Boolean? = null,
    )

    var clips = listOf(
        Clip("clipzero", "user0", listOf("Blonde", "Beach", "Sunset"), NOW + 1000),
        Clip("clipone", "user1", listOf("Blonde"), NOW + 900),
        Clip("cliptwo", "user2", listOf("Asian"), NOW + 800),
        Clip("clipthree", "user3", listOf("Asian", "Beach"), NOW + 700),
    )

    /** How many clips the site says carry each tag. */
    var tagSizes = mapOf("Blonde" to 1_400_000L, "Beach" to 40_000L, "Sunset" to 2_000L, "Asian" to 900_000L)

    /** When set, clip listings come back in a shape the app doesn't know. */
    var listingsChanged = false

    /** What the site recommends after any clip; these needn't be in [clips]. */
    var recommended = emptyList<Clip>()

    /** While set, searches are answered with a server error. */
    @Volatile
    var searchesFail = false

    val requests = CopyOnWriteArrayList<okhttp3.HttpUrl>()
    val likes = CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile var accountLikes: List<Clip> = emptyList()
    val serverLikes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile var loseNextLikeReply = false
    @Volatile private var account: String? = null

    fun signIn(session: Session, name: String) {
        account = name
        val claims = JSONObject().put("sub", name).put("exp", NOW + 86_400)
        session.onUserTokenCaptured("x." + Base64.getUrlEncoder().encodeToString(claims.toString().toByteArray()) + ".x")
    }

    /** When each of [requests] arrived, in ms of [System.nanoTime], in the same order. */
    val requestTimesMs = CopyOnWriteArrayList<Long>()

    /** This many more API requests (the guest sign-in aside) are answered 429 with [retryAfter]. */
    var rateLimitNext = 0
    var limitedPath: String? = null
    @Volatile var beforeReply: ((okhttp3.HttpUrl) -> Unit)? = null
    var retryAfter: String? = "1"

    /** Requests answered 429, in order. */
    val limited = CopyOnWriteArrayList<okhttp3.HttpUrl>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        synchronized(this) {
            requests += url
            requestTimesMs += System.nanoTime() / 1_000_000
        }
        val like = url.encodedPath.startsWith("/v2/gifs/") && url.encodedPath.endsWith("/like")
        if (like) likes.add(url.pathSegments[2] to chain.request().method)
        beforeReply?.invoke(url)
        if (like && rateLimitNext == 0) {
            val id = url.pathSegments[2]
            if (chain.request().method == "PUT") {
                if (serverLikes.add(id) && accountLikes.none { it.id == id }) {
                    accountLikes = listOf(Clip(id, id, listOf("tag-$id"), NOW)) + accountLikes
                }
            } else {
                serverLikes.remove(id)
                accountLikes = accountLikes.filterNot { it.id == id }
            }
            if (loseNextLikeReply) {
                loseNextLikeReply = false
                throw java.io.IOException("Reply dropped")
            }
        }
        if (url.host == "api.redgifs.com" && url.encodedPath != "/v2/auth/temporary" &&
            (limitedPath == null || url.encodedPath == limitedPath) && takeRateLimit()
        ) {
            limited += url
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(429)
                .message("Too Many Requests")
                .apply { retryAfter?.let { header("Retry-After", it) } }
                .body("".toResponseBody("application/json".toMediaType()))
                .build()
        }
        if (searchesFail && url.encodedPath == "/v2/gifs/search") {
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(500)
                .message("Server Error")
                .body("".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val body: Any? = when {
            url.host != "api.redgifs.com" -> null
            like -> JSONObject()
            url.encodedPath == "/v1/me" -> JSONObject().put("username", account)
            url.encodedPath == "/v2/feeds/liked" -> page(accountLikes, url)
            url.encodedPath == "/v2/me/following" -> JSONObject().put("users", JSONArray())
            url.encodedPath == "/v2/auth/temporary" -> JSONObject().put("token", TOKEN)
            url.encodedPath == "/v2/tags/trending" -> JSONObject().put(
                "tags",
                JSONArray(tagSizes.map { (name, count) -> JSONObject().put("name", name).put("count", count) }),
            )
            url.encodedPath == "/v2/search/suggest" -> {
                val query = url.queryParameter("query").orEmpty()
                JSONArray(
                    tagSizes.filterKeys { it.contains(query, ignoreCase = true) }
                        .map { (name, count) -> JSONObject().put("type", "tag").put("text", name).put("gifs", count) },
                )
            }
            listingsChanged -> JSONObject().put("results", JSONArray())
            url.encodedPath == "/v2/feeds/trending/popular" -> page(clips, url)
            url.encodedPath == "/v2/gifs/search" -> {
                val wanted = url.queryParameter("tags")?.split(",")?.filter { it.isNotBlank() }.orEmpty()
                val found = clips.filter { clip -> wanted.all { it in clip.tags } }
                val sorted = when (url.queryParameter("order")) {
                    "latest" -> found.sortedByDescending { it.created }
                    // The site's "top" lists clips by views.
                    "top" -> found.sortedByDescending { it.views }
                    else -> found
                }
                page(sorted, url)
            }
            url.encodedPath.startsWith("/v2/users/") && url.encodedPath.endsWith("/search") -> {
                val user = url.pathSegments[2]
                page(clips.filter { it.user == user }.sortedByDescending { it.created }, url)
            }
            url.encodedPath.startsWith("/v2/gifs/") && url.pathSegments.size == 3 ->
                clips.find { it.id == url.pathSegments.last() }?.let { JSONObject().put("gif", clipJson(it)) }
            url.encodedPath.startsWith("/v2/recommend/") ->
                JSONObject().put("gifs", JSONArray(recommended.map(::clipJson)))
            else -> null
        }
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(if (body == null) 404 else 200)
            .message(if (body == null) "Not Found" else "OK")
            .body((body?.toString() ?: "").toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Synchronized
    private fun takeRateLimit(): Boolean = (rateLimitNext > 0).also { if (it) rateLimitNext-- }

    /** Requests to the API itself, the guest sign-in included. */
    fun apiRequests(): List<okhttp3.HttpUrl> = requests.filter { it.host == "api.redgifs.com" }

    /** Searches made for clips with every one of these tags. */
    fun searchesFor(vararg tags: String): List<okhttp3.HttpUrl> =
        requests.filter { it.encodedPath == "/v2/gifs/search" && it.queryParameter("tags") == tags.joinToString(",") }

    private fun page(found: List<Clip>, url: okhttp3.HttpUrl): JSONObject {
        val count = url.queryParameter("count")?.toInt() ?: 40
        val page = url.queryParameter("page")?.toInt() ?: 1
        val pages = maxOf(1, (found.size + count - 1) / count)
        return JSONObject()
            .put("page", page)
            .put("pages", pages)
            .put("total", found.size)
            .put("gifs", JSONArray(found.drop((page - 1) * count).take(count).map(::clipJson)))
            .put("tags", JSONArray(found.flatMap { it.tags }.distinct()))
    }

    private fun clipJson(clip: Clip) = JSONObject()
        .put("id", clip.id)
        .put("type", 1)
        .put("userName", clip.user)
        .put("duration", clip.duration)
        .put("createDate", clip.created)
        .put("likes", clip.likes)
        .put("views", clip.views)
        .put("hasAudio", clip.hasAudio)
        .put("width", clip.width)
        .put("height", clip.height)
        .put("tags", JSONArray(clip.tags))
        .put(
            "urls",
            JSONObject()
                .put("hd", "https://media.redgifs.com/${clip.id}.mp4")
                .put("sd", "https://media.redgifs.com/${clip.id}-mobile.mp4")
                .put("poster", "https://media.redgifs.com/${clip.id}-poster.jpg")
                .put("thumbnail", "https://media.redgifs.com/${clip.id}-mobile.jpg"),
        )

    companion object {
        val NOW = System.currentTimeMillis() / 1000

        /** A guest token the app accepts: only its expiry and subject are read. */
        private val TOKEN = run {
            val encoder = Base64.getUrlEncoder().withoutPadding()
            val claims = JSONObject().put("sub", "client/test").put("exp", NOW + 86_400).toString()
            "e30.${encoder.encodeToString(claims.toByteArray())}.sig"
        }
    }
}
