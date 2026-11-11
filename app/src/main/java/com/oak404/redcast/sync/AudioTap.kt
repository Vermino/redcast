package com.oak404.redcast.sync

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Listens to the phone's own player: ExoPlayer hands it the decoded sound on
 * its playback thread (through a [TeeAudioProcessor] ahead of the volume, so
 * muting the clip doesn't stop the toy), and it keeps a short history of
 * intensities for the screen's thread to read.
 *
 * The sound is decoded a little before it's heard, so [intensityAt] looks
 * back [LATENCY_MS] to line the toy up with the speaker.
 */
@OptIn(UnstableApi::class)
class AudioTap : TeeAudioProcessor.AudioBufferSink {

    private var follower = LoudnessFollower()
    private var followerResponse = LoudnessFollower.BALANCED

    /** How much the toy jumps with each sound (0 steady, 1 punchy); set from any thread. */
    @Volatile
    var response = LoudnessFollower.BALANCED
    private val times = LongArray(HISTORY)
    private val values = FloatArray(HISTORY)
    private var head = 0
    private var count = 0

    private var sampleRate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var sum = 0.0
    private var frames = 0

    /** When the last block of sound came through, in [SystemClock.elapsedRealtime] time. */
    @Volatile
    var lastHeardAt = 0L
        private set

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        sampleRate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        sum = 0.0
        frames = 0
        follower.reset()
        synchronized(this) { count = 0 }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (sampleRate <= 0 || channels <= 0) return
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        when (encoding) {
            C.ENCODING_PCM_16BIT -> while (data.remaining() >= 2 * channels) {
                var mix = 0f
                repeat(channels) { mix += data.short / 32768f }
                addFrame(mix / channels)
            }
            C.ENCODING_PCM_FLOAT -> while (data.remaining() >= 4 * channels) {
                var mix = 0f
                repeat(channels) { mix += data.float }
                addFrame(mix / channels)
            }
            else -> return
        }
    }

    private fun addFrame(sample: Float) {
        sum += sample * sample
        frames += 1
        val blockFrames = sampleRate * BLOCK_MS / 1000
        if (frames < blockFrames) return
        if (response != followerResponse) {
            followerResponse = response
            follower = LoudnessFollower(response)
        }
        val rms = sqrt(sum / frames).toFloat()
        val value = follower.add(rms, frames * 1000f / sampleRate)
        sum = 0.0
        frames = 0
        val now = SystemClock.elapsedRealtime()
        lastHeardAt = now
        synchronized(this) {
            times[head] = now
            values[head] = value
            head = (head + 1) % HISTORY
            count = minOf(count + 1, HISTORY)
        }
    }

    /**
     * The intensity of the sound heard at [now], or null if none came through around then.
     * [leadMs] reads that much less far back, to send the toy what is about to be heard; it can
     * only reach as far as what has been decoded, so at most [LATENCY_MS].
     */
    fun intensityAt(now: Long = SystemClock.elapsedRealtime(), leadMs: Long = 0): Float? = synchronized(this) {
        val target = now - (LATENCY_MS - leadMs).coerceIn(0, LATENCY_MS)

        var best: Float? = null
        for (i in 0 until count) {
            val index = (head - 1 - i + HISTORY) % HISTORY
            if (times[index] <= target) {
                if (target - times[index] < STALE_MS) best = values[index]
                break
            }
        }
        best
    }

    companion object {
        const val BLOCK_MS = 25
        /** About how far the decoded sound runs ahead of the speaker (the audio track's buffer). */
        const val LATENCY_MS = 200L
        private const val STALE_MS = 400L
        /** Two seconds of blocks. */
        private const val HISTORY = 80
    }
}
