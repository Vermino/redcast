package com.oak404.redcast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class LoudnessLevelerTest {

    private val rate = 48_000

    /** A stereo tone of [amplitude] (1 is full scale) lasting [seconds], as 16-bit PCM. */
    private fun tone(amplitude: Double, seconds: Double): ShortArray {
        val frames = (rate * seconds).toInt()
        return ShortArray(frames * 2) { i -> (sin(2 * PI * 440 * (i / 2) / rate) * amplitude * 32767).toInt().toShort() }
    }

    private fun run(leveler: LoudnessLeveler, samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { input.putShort(it) }
        input.flip()
        val output = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        leveler.process(input, output)
        output.flip()
        return ShortArray(samples.size) { output.short }
    }

    private fun db(samples: ShortArray): Double {
        val rms = sqrt(samples.sumOf { (it / 32768.0) * (it / 32768.0) } / samples.size)
        return 20 * log10(rms)
    }

    private fun tail(samples: ShortArray, seconds: Double) = samples.copyOfRange(samples.size - (rate * seconds).toInt() * 2, samples.size)

    @Test
    fun aQuietClipAndALoudOneEndUpNearTheSameLevel() {
        val leveler = LoudnessLeveler(rate, 2)
        val quiet = run(leveler, tone(0.04, 4.0))
        val loud = run(leveler, tone(0.7, 2.0))
        // 25 dB apart going in.
        val apart = abs(db(tail(quiet, 0.5)) - db(tail(loud, 0.5)))
        assertTrue("still $apart dB apart", apart < 6)
    }

    @Test
    fun aLoudClipAfterAQuietOneIsTurnedDownWithinAMoment() {
        val leveler = LoudnessLeveler(rate, 2)
        run(leveler, tone(0.04, 4.0))
        val loud = run(leveler, tone(0.7, 1.0))
        // A fifth of a second in, it's well under what it would have been with the quiet clip's boost.
        val early = loud.copyOfRange((rate * 0.2).toInt() * 2, (rate * 0.3).toInt() * 2)
        assertTrue(db(early) < db(tone(0.7, 0.1)))
        assertTrue(loud.all { it.toInt() in -32767..32767 })
    }

    @Test
    fun silenceDoesNotWindTheGainUp() {
        val leveler = LoudnessLeveler(rate, 2)
        run(leveler, tone(0.1, 1.0))
        run(leveler, ShortArray(rate * 2 * 3))
        val after = run(leveler, tone(0.1, 0.2))
        assertEquals(db(tone(0.1, 0.2)), db(after), 1.5)
    }
}
