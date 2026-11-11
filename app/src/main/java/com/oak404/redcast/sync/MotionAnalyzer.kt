package com.oak404.redcast.sync

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import com.oak404.redcast.data.MotionArea
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Reads a clip's motion before it plays: it fetches the small (SD) file,
 * decodes every frame on the phone's video decoder, shrinks about
 * [FRAMES_PER_SECOND] of them a second to a [GRID]-cell grey grid, and
 * measures how much changes between each and the last ([motionEnergy]).
 * RedGIFs clips are a minute at most, so this takes a few seconds.
 */
class MotionAnalyzer(
    private val http: OkHttpClient,
    private val workDir: File,
    /**
     * Opens a clip's bytes, if given: the app reads through the player's disk cache, so a clip
     * the player already has (or will want) isn't fetched twice. Without it, straight from [http].
     */
    private val open: ((String) -> InputStream)? = null,
) {

    /** The clip at [url] as a [MotionTimeline], or an [IOException]. */
    suspend fun analyze(url: String, area: MotionArea): MotionTimeline = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        val file = File.createTempFile("motion", ".mp4", workDir)
        try {
            val started = SystemClock.elapsedRealtime()
            download(url, file)
            val fetched = SystemClock.elapsedRealtime()
            decode(file, area).also {
                Log.d(TAG, "read ${file.length() / 1024} KB in ${fetched - started} ms, decoded in ${SystemClock.elapsedRealtime() - fetched} ms, bpm ${it.bpm}")
            }
        } finally {
            file.delete()
        }
    }

    private fun download(url: String, file: File) {
        if (open != null) {
            open.invoke(url).use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_BYTES) throw IOException("Clip too large to read")
                        out.write(buffer, 0, read)
                    }
                }
            }
            return
        }
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Couldn't fetch the clip (${response.code})")
            val body = response.body ?: throw IOException("Empty clip")
            if (body.contentLength() > MAX_BYTES) throw IOException("Clip too large to read")
            file.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
    }

    private suspend fun decode(file: File, area: MotionArea): MotionTimeline {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("No video in the clip")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // Not real time: as fast as the decoder goes.
            format.setInteger(MediaFormat.KEY_PRIORITY, 1)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            val times = ArrayList<Long>()
            val energy = ArrayList<Float>()
            val slideY = ArrayList<Float>()
            val slideX = ArrayList<Float>()
            var previous: Shrunk? = null
            var lastSampledUs = Long.MIN_VALUE / 2
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastUs = 0L
            var gridNanos = 0L
            while (!outputDone) {
                coroutineContext.ensureActive()
                // Keep the decoder full: every free input buffer gets a sample before waiting on output.
                while (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(0)
                    if (inIndex < 0) break
                    val buffer = codec.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                val us = info.presentationTimeUs
                if (info.size > 0 && us - lastSampledUs >= SAMPLE_GAP_US) {
                    val gridStart = System.nanoTime()
                    val grid = codec.getOutputImage(outIndex)?.use { image -> shrink(image, area) }
                    gridNanos += System.nanoTime() - gridStart
                    if (grid != null) {
                        previous?.let {
                            times += us / 1000
                            energy += motionEnergy(it.grid, grid.grid)
                            slideY += profileShift(it.rows, grid.rows, MAX_SLIDE)
                            slideX += profileShift(it.columns, grid.columns, MAX_SLIDE)
                        }
                        previous = grid
                        lastSampledUs = us
                        lastUs = us
                    }
                }
                codec.releaseOutputBuffer(outIndex, false)
            }
            Log.d(TAG, "${codec.name}: ${energy.size} frames sampled, ${gridNanos / 1_000_000} ms shrinking them")
            if (energy.isEmpty()) throw IOException("Couldn't read the clip's frames")
            return MotionTimeline.build(
                times.toLongArray(),
                energy.toFloatArray(),
                maxOf(durationMs, lastUs / 1000),
                slideY.toFloatArray(),
                slideX.toFloatArray(),
            )
        } catch (e: IllegalStateException) {
            throw IOException("The decoder failed on this clip", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("The decoder can't read this clip", e)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /** One frame shrunk: a grey [GRID] by [GRID] grid, and its brightness per row and per column. */
    private class Shrunk(val grid: FloatArray, val rows: FloatArray, val columns: FloatArray)

    /** The brightness plane over [area], averaged down to a grid and to row and column profiles. */
    private fun shrink(image: android.media.Image, area: MotionArea): Shrunk {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val crop = image.cropRect
        var left = crop.left
        var top = crop.top
        var width = crop.width()
        var height = crop.height()
        if (area == MotionArea.Center) {
            left += width / 5
            top += height / 5
            width = width * 3 / 5
            height = height * 3 / 5
        }
        val sums = FloatArray(GRID * GRID)
        val counts = IntArray(GRID * GRID)
        val rowSums = FloatArray(PROFILE)
        val rowCounts = IntArray(PROFILE)
        val columnSums = FloatArray(PROFILE)
        val columnCounts = IntArray(PROFILE)
        // Every few pixels is plenty for a 24x24 grid.
        val step = maxOf(1, minOf(width, height) / (GRID * 4))
        var y = 0
        while (y < height) {
            val cellY = y * GRID / height
            val row = (top + y) * rowStride
            var x = 0
            while (x < width) {
                val cell = cellY * GRID + x * GRID / width
                val value = (buffer.get(row + (left + x) * pixelStride).toInt() and 0xFF).toFloat()
                sums[cell] += value
                counts[cell] += 1
                val rowBin = y * PROFILE / height
                val columnBin = x * PROFILE / width
                rowSums[rowBin] += value
                rowCounts[rowBin] += 1
                columnSums[columnBin] += value
                columnCounts[columnBin] += 1
                x += step
            }
            y += step
        }
        return Shrunk(
            FloatArray(GRID * GRID) { if (counts[it] > 0) sums[it] / counts[it] else 0f },
            FloatArray(PROFILE) { if (rowCounts[it] > 0) rowSums[it] / rowCounts[it] else 0f },
            FloatArray(PROFILE) { if (columnCounts[it] > 0) columnSums[it] / columnCounts[it] else 0f },
        )
    }

    companion object {
        private const val TAG = "RedcastMotion"
        const val GRID = 24
        /** Rows and columns each averaged into this many bins for tracking slides. */
        const val PROFILE = 96
        /** The furthest a slide is looked for between frames, in bins (about 8% of the frame). */
        const val MAX_SLIDE = 8
        const val FRAMES_PER_SECOND = 15
        private const val SAMPLE_GAP_US = 1_000_000L / FRAMES_PER_SECOND - 5_000L
        private const val TIMEOUT_US = 10_000L
        /** SD clips of a minute are a few MB; anything far bigger isn't one. */
        private const val MAX_BYTES = 60L * 1024 * 1024
    }
}
