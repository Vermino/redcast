package com.oak404.redcast.ui

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stands in for the media host in UI tests: every clip is [seconds] of silence, as a WAV file
 * the real player can play, and any one of them can be made to stop arriving part of the way
 * through. Everything else goes on to the next interceptor.
 */
class FakeClipFiles(private val seconds: Int = SECONDS) : Interceptor {

    data class Request(val file: String, val range: String?)

    private val clip = wav(seconds)

    val requests = CopyOnWriteArrayList<Request>()
    private val stalls = ConcurrentHashMap<String, Int>()

    /** Sends only the first [seconds] of [file], then nothing until [letGo]. */
    fun stallAfter(file: String, seconds: Double) {
        stalls[file] = bytesIn(seconds)
    }

    /** How far into a file its first [seconds] reach. */
    fun bytesIn(seconds: Double): Int = HEADER + (seconds * BYTES_PER_SECOND).toInt()

    fun letGo() = stalls.clear()

    /** Lets just [file] arrive. */
    fun letGo(file: String) {
        stalls -= file
    }

    fun requestsFor(file: String): List<Request> = requests.filter { it.file == file }

    /** Every clip asked for, in the order first asked. */
    fun files(): List<String> = requests.map { it.file }.distinct()

    /** The clips whose start the preloader asked for: it alone asks for a set length from the top. */
    fun startsFetched(): List<String> =
        requests.filter { it.range?.matches(Regex("bytes=0-\\d+")) == true }.map { it.file }.distinct()

    /** The first byte [request] asked for. */
    fun startOf(request: Request): Long =
        request.range?.removePrefix("bytes=")?.substringBefore('-')?.toLong() ?: 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (url.host != "media.redgifs.com" || !url.encodedPath.endsWith(".mp4")) {
            return chain.proceed(chain.request())
        }
        val file = url.pathSegments.last()
        val range = chain.request().header("Range")
        val request = Request(file, range)
        requests += request
        val first = startOf(request).toInt()
        val last = range?.substringAfter('-')?.toIntOrNull()?.coerceAtMost(clip.size - 1) ?: (clip.size - 1)
        val type = "audio/wav".toMediaType()
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(if (range == null) 200 else 206)
            .message("OK")
            .apply { if (range != null) header("Content-Range", "bytes $first-$last/${clip.size}") }
            .header("Content-Length", "${last - first + 1}")
            .body(Body(file, first, last + 1).buffer().asResponseBody(type, (last - first + 1).toLong()))
            .build()
    }

    private inner class Body(private val file: String, private var at: Int, private val end: Int) : Source {
        @Volatile
        private var closed = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (at >= end) return -1
            while (at >= (stalls[file] ?: Int.MAX_VALUE)) {
                if (closed) throw IOException("closed")
                try {
                    Thread.sleep(10)
                } catch (_: InterruptedException) {
                    throw InterruptedIOException()
                }
            }
            val count = minOf(byteCount, (minOf(end, stalls[file] ?: end) - at).toLong(), 8_192L).toInt()
            sink.write(clip, at, count)
            at += count
            return count.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            closed = true
        }
    }

    private companion object {
        // Longer than the player buffers ahead, so it leaves the clips after this one alone.
        const val SECONDS = 600
        const val RATE = 8_000
        const val BYTES_PER_SECOND = RATE * 2
        const val HEADER = 44

        /** Mono 16-bit PCM: the simplest thing the player's extractors read. */
        fun wav(seconds: Int): ByteArray = ByteBuffer.allocate(HEADER + seconds * BYTES_PER_SECOND).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(capacity() - 8)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(RATE)
            putInt(BYTES_PER_SECOND)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(capacity() - HEADER)
        }.array()
    }
}
