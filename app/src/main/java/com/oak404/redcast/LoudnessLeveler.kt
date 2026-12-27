package com.oak404.redcast

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Evens out loudness from clip to clip: a quiet clip is turned up and a loud one down, toward
 * one level, by up to [MAX_BOOST] either way. It turns down fast when the sound gets louder, so
 * a loud clip after a quiet one doesn't blast, and turns up slowly, so quiet moments within a
 * clip aren't pumped up. Silence leaves the gain where it was, and a soft limiter keeps the
 * boosted sound from clipping.
 */
class LoudnessLeveler(sampleRate: Int, private val channels: Int) {

    private val attack = coefficient(sampleRate, ATTACK_S)
    private val release = coefficient(sampleRate, RELEASE_S)
    private var envelope = TARGET * TARGET
    private var gain = 1f

    /** Levels 16-bit little-endian PCM from [input] into [output], whole frames at a time. */
    fun process(input: ByteBuffer, output: ByteBuffer) {
        val src = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val dst = output.order(ByteOrder.LITTLE_ENDIAN)
        val frame = FloatArray(channels)
        val frameBytes = channels * 2
        while (src.remaining() >= frameBytes) {
            var power = 0f
            for (c in 0 until channels) {
                val sample = src.short / FULL_SCALE
                frame[c] = sample
                power += sample * sample
            }
            val g = gainFor(power / channels)
            for (c in 0 until channels) {
                dst.putShort((limit(frame[c] * g) * MAX_SHORT).toInt().toShort())
            }
        }
        // A stray partial frame can't be levelled; it passes through as it is.
        while (src.hasRemaining()) dst.put(src.get())
        input.position(input.limit())
    }

    private fun gainFor(power: Float): Float {
        // Silence, or near it, says nothing about how loud the clip is.
        if (power < GATE_POWER) return gain
        envelope += (power - envelope) * if (power > envelope) attack else release
        gain = (TARGET / sqrt(envelope)).coerceIn(1f / MAX_BOOST, MAX_BOOST)
        return gain
    }

    private fun limit(sample: Float): Float {
        val level = abs(sample)
        if (level <= KNEE) return sample
        return sign(sample) * (KNEE + (1f - KNEE) * tanh((level - KNEE) / (1f - KNEE)))
    }

    private companion object {
        /** About -20 dBFS: room above it for peaks, before the limiter. */
        const val TARGET = 0.1f
        /** 12 dB. */
        const val MAX_BOOST = 4f
        const val ATTACK_S = 0.05f
        const val RELEASE_S = 1.2f
        /** About -50 dBFS. */
        const val GATE_POWER = 1e-5f
        const val KNEE = 0.8f
        const val FULL_SCALE = 32768f
        const val MAX_SHORT = 32767f

        fun coefficient(sampleRate: Int, seconds: Float) = 1f - exp(-1f / (sampleRate * seconds))
    }
}

/** Runs [LoudnessLeveler] in the player while [enabled] says so, and passes sound through untouched when not. */
@OptIn(UnstableApi::class)
class LevelingAudioProcessor(private val enabled: () -> Boolean) : BaseAudioProcessor() {

    private var leveler: LoudnessLeveler? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val output = replaceOutputBuffer(size)
        val active = leveler
        if (active != null && enabled()) {
            active.process(inputBuffer, output)
        } else {
            output.put(inputBuffer)
        }
        output.flip()
    }

    // A seek or a new format starts from an even level, rather than one set by whatever came before.
    override fun onFlush() {
        val format = inputAudioFormat
        leveler = if (format.encoding == C.ENCODING_PCM_16BIT) LoudnessLeveler(format.sampleRate, format.channelCount) else null
    }

    override fun onReset() {
        leveler = null
    }
}
