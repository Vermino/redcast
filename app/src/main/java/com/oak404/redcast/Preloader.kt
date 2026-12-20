package com.oak404.redcast

import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Fetches the clips after the one playing into the player's disk cache, so swiping to them
 * starts from the phone instead of the network. Only one batch runs at a time: a new one takes
 * the old one's place, stopping what it was fetching.
 *
 * It gives way to playback. [hold] makes it wait while the clip on screen is short of buffer, and
 * it leaves alone any clip a player has open through [playerSources], so the two never download
 * the same clip side by side.
 */
@OptIn(UnstableApi::class)
class Preloader(cache: Cache, upstream: DataSource.Factory) {

    private val forPlayers = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)

    private val forPreloading = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory { PoliteSource(upstream.createDataSource()) }

    /** What players read through: the same cache, telling the preloader what they have open. */
    val playerSources = DataSource.Factory { PlayerSource(forPlayers.createDataSource()) }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var batch: Job? = null

    private val held = MutableStateFlow(false)

    /** Guards [playing] and [fetching]. */
    private val lock = ReentrantLock()
    private val fetchEnded = lock.newCondition()

    /** How many player sources have each URL open. */
    private val playing = HashMap<String, Int>()

    /** What is being downloaded right now, if anything. */
    private var fetching: Fetch? = null

    /** The preloader asks nothing of the media host before this, after it has said to slow down. */
    @Volatile
    private var resumeAt = TimeSource.Monotonic.markNow()

    private class Fetch(val url: String, val writer: CacheWriter) {
        var interrupted = false
    }

    /** Whether a batch still has work to do, and whether something is coming down right now. */
    @get:VisibleForTesting
    val busy: Boolean get() = batch?.isCompleted == false

    @get:VisibleForTesting
    val downloading: Boolean get() = lock.withLock { fetching != null }

    /**
     * Caches the start of each of the first [PreloadPlan.clips] of [urls] in turn, so every one of
     * them can start at once, and then the whole of the first [PreloadPlan.whole], so the nearest
     * play through without waiting.
     */
    fun preload(urls: List<String>, plan: PreloadPlan) {
        cancelBatch()
        val next = urls.take(plan.clips)
        if (next.isEmpty()) return
        batch = scope.launch {
            delay(plan.settleMs)
            for (url in next) fetch(url, plan.headBytes)
            for (url in next.take(plan.whole)) fetch(url, null)
        }
    }

    /** While held, nothing is downloaded. Letting go carries on from what is cached already. */
    fun hold(hold: Boolean) {
        lock.withLock {
            held.value = hold
            if (hold) interrupt()
        }
    }

    /** Drops the batch, and any hold on it. */
    fun cancel() {
        cancelBatch()
        held.value = false
    }

    private fun cancelBatch() {
        batch?.cancel()
        lock.withLock { interrupt() }
    }

    /** Stops the download in hand. Call with [lock] held. */
    private fun interrupt() {
        fetching?.let {
            it.interrupted = true
            it.writer.cancel()
        }
    }

    private suspend fun fetch(url: String, bytes: Long?) {
        val job = currentCoroutineContext().job
        while (true) {
            delay(-resumeAt.elapsedNow())
            held.first { !it }
            val spec = DataSpec.Builder()
                .setUri(url)
                .setLength(bytes ?: C.LENGTH_UNSET.toLong())
                .build()
            val attempt = lock.withLock {
                job.ensureActive()
                // A player that has the clip open is downloading it into the cache itself.
                if (url in playing) return
                if (held.value) {
                    null
                } else {
                    // Whatever is cached already is skipped, so the whole pass picks up where the
                    // start left off, and an interrupted download where it stopped.
                    Fetch(url, CacheWriter(forPreloading.createDataSource(), spec, null, null)).also { fetching = it }
                }
            } ?: continue
            try {
                attempt.writer.cache()
                return
            } catch (_: IOException) {
                // Interrupted, or told to slow down: go round again. Otherwise a clip that won't
                // load now is the player's problem when it gets there.
                if (!attempt.interrupted && resumeAt.hasPassedNow()) return
            } finally {
                lock.withLock {
                    fetching = null
                    fetchEnded.signalAll()
                }
            }
        }
    }

    /**
     * Records that a player is opening [url]. If the preloader is downloading it, stops that and
     * waits a moment for it to let go of the cache, so the player's download is the one kept.
     */
    private fun playerOpened(url: String) {
        lock.withLock {
            playing.merge(url, 1, Int::plus)
            var left = TimeUnit.MILLISECONDS.toNanos(HANDOVER_MS)
            while (fetching?.url == url && left > 0) {
                interrupt()
                left = try {
                    fetchEnded.awaitNanos(left)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            }
        }
    }

    private fun playerClosed(url: String) {
        lock.withLock { playing.computeIfPresent(url) { _, open -> if (open > 1) open - 1 else null } }
    }

    /**
     * The preloader's way to the media host. A 429 starts a cool-off, during which nothing more is
     * sent: that includes the second request [CacheWriter] makes when its first one fails.
     */
    private inner class PoliteSource(private val source: DataSource) : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            if (!resumeAt.hasPassedNow()) throw IOException("Waiting before asking the media host again")
            try {
                return source.open(dataSpec)
            } catch (e: InvalidResponseCodeException) {
                if (e.responseCode == TOO_MANY_REQUESTS) {
                    val retryAfter = e.headerFields.entries
                        .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()
                    resumeAt = TimeSource.Monotonic.markNow() + PreloadPolicy.coolOffMs(retryAfter).milliseconds
                }
                throw e
            }
        }

        // Spelled out because delegation leaves a Java default method to the interface.
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    }

    private inner class PlayerSource(private val source: DataSource) : DataSource by source {
        private var url: String? = null

        override fun open(dataSpec: DataSpec): Long {
            val opening = dataSpec.uri.toString()
            // Noted first, so close() undoes it even if opening fails.
            url = opening
            playerOpened(opening)
            return source.open(dataSpec)
        }

        // Spelled out because delegation leaves a Java default method to the interface.
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

        override fun close() {
            try {
                source.close()
            } finally {
                url?.let(::playerClosed)
                url = null
            }
        }
    }

    private companion object {
        const val TOO_MANY_REQUESTS = 429

        /** The longest a player waits for the preloader to let go of a clip. */
        const val HANDOVER_MS = 1_000L
    }
}
