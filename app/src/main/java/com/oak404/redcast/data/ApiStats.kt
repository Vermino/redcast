package com.oak404.redcast.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Counts every request the app makes, by host and endpoint, and keeps each 429 with the wait
 * it asked for, so where the rate limit bites can be read off the phone instead of guessed.
 *
 * It sits first on the app's one HTTP client, so API calls, the guest sign-in, thumbnails and
 * video all pass through it. Endpoints are kept without ids, names or queries: a count says
 * which kind of request it was, never which clip or creator.
 */
class ApiStats(private val wallMs: () -> Long = System::currentTimeMillis) : Interceptor {

    data class Endpoint(val host: String, val path: String)

    data class RateLimit(val atMs: Long, val endpoint: Endpoint, val retryAfter: String?)

    data class Snapshot(
        val sinceMs: Long,
        val counts: Map<Endpoint, Int> = emptyMap(),
        val rateLimits: List<RateLimit> = emptyList(),
        /** Every 429 this session, including those no longer kept in [rateLimits]. */
        val rateLimitCount: Int = 0,
    ) {
        val total: Int get() = counts.values.sum()
    }

    private val _snapshot = MutableStateFlow(Snapshot(wallMs()))
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    override fun intercept(chain: Interceptor.Chain): Response {
        val endpoint = endpointOf(chain.request().url)
        _snapshot.update { it.copy(counts = it.counts + (endpoint to (it.counts[endpoint] ?: 0) + 1)) }
        val response = chain.proceed(chain.request())
        if (response.code == 429) {
            val limit = RateLimit(wallMs(), endpoint, response.header("Retry-After"))
            _snapshot.update {
                it.copy(rateLimits = (it.rateLimits + limit).takeLast(MAX_KEPT), rateLimitCount = it.rateLimitCount + 1)
            }
        }
        return response
    }

    fun reset() {
        _snapshot.value = Snapshot(wallMs())
    }

    companion object {
        private const val MAX_KEPT = 50

        /** [url]'s host and path with ids, names, file names and the query taken out. */
        fun endpointOf(url: HttpUrl): Endpoint {
            val segments = url.pathSegments.filter { it.isNotEmpty() }
            if (url.host != "api.redgifs.com") {
                // Media: only the kind of file, never its name.
                val ext = segments.lastOrNull()?.substringAfterLast('.', "")?.takeIf { it.length in 1..4 }
                return Endpoint(url.host, if (ext != null) "/*.$ext" else "/*")
            }
            val path = segments.mapIndexed { i, segment ->
                when (segments.getOrNull(i - 1)) {
                    "users", "follows" -> "{name}"
                    "gifs" -> if (segment == "search") segment else "{id}"
                    else -> segment
                }
            }
            return Endpoint(url.host, "/" + path.joinToString("/"))
        }
    }
}
