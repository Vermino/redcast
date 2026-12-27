package com.oak404.redcast

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * A media host that counts what it is asked for. Every file is [size] bytes of nothing, handed
 * out [CHUNK] bytes at a time.
 */
class FakeMedia(private val size: Long = SIZE) : DataSource.Factory {

    /** Every request made, in order. */
    val opens = CopyOnWriteArrayList<DataSpec>()
    private val served = ConcurrentHashMap<String, AtomicLong>()

    /** Runs before each read, on the reading thread: sleep or wait in it to make a slow host. */
    @Volatile
    var beforeRead: (url: String) -> Unit = {}

    /** While set, every request is turned away with 429 and this Retry-After. */
    @Volatile
    var limitedFor: String? = null

    /** Bytes sent for [url] so far, over every request. */
    fun served(url: String): Long = served[url]?.get() ?: 0

    fun opened(url: String): List<DataSpec> = opens.filter { it.uri.toString() == url }

    override fun createDataSource(): DataSource = object : BaseDataSource(true) {
        private var uri: Uri? = null
        private var left = 0L

        override fun open(dataSpec: DataSpec): Long {
            opens += dataSpec
            limitedFor?.let { retryAfter ->
                throw HttpDataSource.InvalidResponseCodeException(
                    429, "Too Many Requests", null, mapOf("retry-after" to listOf(retryAfter)), dataSpec, ByteArray(0),
                )
            }
            uri = dataSpec.uri
            val rest = size - dataSpec.position
            left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) rest else minOf(rest, dataSpec.length)
            transferStarted(dataSpec)
            return left
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left == 0L) return C.RESULT_END_OF_INPUT
            val url = uri.toString()
            beforeRead(url)
            val count = minOf(left, length.toLong(), CHUNK.toLong()).toInt()
            left -= count
            served.getOrPut(url) { AtomicLong() }.addAndGet(count.toLong())
            return count
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            uri = null
        }
    }

    companion object {
        const val CHUNK = 16 * 1024
        const val SIZE = 4L * 1024 * 1024
    }
}
