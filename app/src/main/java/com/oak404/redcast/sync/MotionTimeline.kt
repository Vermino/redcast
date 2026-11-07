package com.oak404.redcast.sync

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How much moves between two small grey frames of the same size: the mean
 * change per cell, after taking out any change shared by the whole frame, so
 * a fade or a flash of light doesn't count as motion.
 */
fun motionEnergy(previous: FloatArray, current: FloatArray): Float {
    require(previous.size == current.size) { "frames differ in size" }
    if (current.isEmpty()) return 0f
    var shared = 0f
    for (i in current.indices) shared += current[i] - previous[i]
    shared /= current.size
    var total = 0f
    for (i in current.indices) total += abs(current[i] - previous[i] - shared)
    return total / current.size
}

/**
 * A clip's motion as toy intensity (0-1) over time, built before it plays and
 * read at the player's position. [bpm] is the strongest repeating motion
 * found, or null when the clip has no steady rhythm.
 */
class MotionTimeline(
    /** One intensity per [STEP_MS], from the clip's start. */
    val levels: FloatArray,
    val bpm: Int?,
) {
    val durationMs: Long get() = levels.size * STEP_MS

    /** The intensity at [positionMs] into the clip. */
    fun intensityAt(positionMs: Long): Float {
        if (levels.isEmpty() || positionMs < 0) return 0f
        val exact = positionMs.toFloat() / STEP_MS
        val index = exact.toInt()
        if (index >= levels.lastIndex) return levels.last()
        val part = exact - index
        return levels[index] * (1 - part) + levels[index + 1] * part
    }

    companion object {
        const val STEP_MS = 50L
        /** Rhythms looked for: a motion every 0.3 s (200 a minute) to every 2.5 s (24 a minute). */
        const val MIN_PERIOD_MS = 300L
        const val MAX_PERIOD_MS = 2_500L
        /** How alike the motion must be one period on for it to count as a rhythm. */
        const val RHYTHM_STRENGTH = 0.3f
        /** Below this much change per cell (of 0-255) between frames, a clip is still, not quietly moving. */
        const val MIN_RANGE = 2f

        /**
         * Build a timeline from motion [energy] measured at [timesMs] (rising)
         * over a clip [durationMs] long.
         */
        fun build(timesMs: LongArray, energy: FloatArray, durationMs: Long): MotionTimeline {
            require(timesMs.size == energy.size) { "times and energy differ in length" }
            val steps = (durationMs / STEP_MS).toInt().coerceAtLeast(1)
            if (energy.size < 2) return MotionTimeline(FloatArray(steps), null)

            val even = resample(timesMs, energy, steps)
            // Each clip on its own scale: its quietest tenth is nothing, its busiest twentieth is full.
            val floor = percentile(even, 0.10f)
            val top = percentile(even, 0.95f)
            val range = maxOf(top - floor, MIN_RANGE)
            val normal = FloatArray(steps) { ((even[it] - floor) / range).coerceIn(0f, 1f) }

            val period = rhythmPeriod(normal)
            // Keep each stroke's pulse but smooth the flicker between frames;
            // under it, a slower envelope for how hard the scene is going overall.
            val shortSteps = if (period != null) (period / 4).coerceIn(2, 5) else 3
            val longSteps = ((period ?: 10) * 2).coerceIn(10, 40)
            val short = movingAverage(normal, shortSteps)
            val envelope = movingAverage(normal, longSteps)
            val levels = FloatArray(steps) { (0.5f * short[it] + 0.5f * envelope[it]).coerceIn(0f, 1f) }
            val bpm = period?.let { (60_000f / (it * STEP_MS)).roundToInt() }
            return MotionTimeline(levels, bpm)
        }

        /** Linear interpolation onto one value per step. */
        internal fun resample(timesMs: LongArray, values: FloatArray, steps: Int): FloatArray {
            val out = FloatArray(steps)
            var j = 0
            for (i in 0 until steps) {
                val t = i * STEP_MS
                while (j < timesMs.size - 2 && timesMs[j + 1] < t) j++
                val t0 = timesMs[j]
                val t1 = timesMs[j + 1]
                out[i] = when {
                    t <= t0 -> values[j]
                    t >= t1 -> values[j + 1]
                    else -> values[j] + (values[j + 1] - values[j]) * (t - t0).toFloat() / (t1 - t0)
                }
            }
            return out
        }

        internal fun percentile(values: FloatArray, fraction: Float): Float {
            val sorted = values.sortedArray()
            return sorted[((sorted.size - 1) * fraction).roundToInt()]
        }

        /** Centred mean over [window] steps. */
        internal fun movingAverage(values: FloatArray, window: Int): FloatArray {
            val half = window / 2
            return FloatArray(values.size) { i ->
                val from = maxOf(0, i - half)
                val to = minOf(values.lastIndex, i + half)
                var sum = 0f
                for (k in from..to) sum += values[k]
                sum / (to - from + 1)
            }
        }

        /**
         * The dominant period in steps, by autocorrelation: the lag at which
         * the motion best matches itself, if it matches well enough.
         */
        internal fun rhythmPeriod(values: FloatArray): Int? {
            val minLag = (MIN_PERIOD_MS / STEP_MS).toInt()
            val maxLag = minOf((MAX_PERIOD_MS / STEP_MS).toInt(), values.size / 3)
            if (maxLag <= minLag) return null
            val mean = values.average().toFloat()
            val centred = FloatArray(values.size) { values[it] - mean }
            var zero = 0f
            for (v in centred) zero += v * v
            if (zero <= 1e-6f) return null
            val scores = FloatArray(maxLag + 1)
            for (lag in minLag..maxLag) {
                var sum = 0f
                for (i in 0 until centred.size - lag) sum += centred[i] * centred[i + lag]
                // Per overlapping pair, so long lags aren't marked down for overlapping less.
                scores[lag] = sum / (centred.size - lag) / (zero / centred.size)
            }
            // The first strong peak, not a multiple of it: a beat every 0.5 s also matches at 1 s.
            // A true peak, higher than the lags either side, so smooth motion
            // fading out from lag 0 isn't mistaken for a rhythm.
            for (lag in minLag + 1 until maxLag) {
                val peak = scores[lag] >= RHYTHM_STRENGTH &&
                    scores[lag] > scores[lag - 1] &&
                    scores[lag] >= scores[lag + 1]
                if (peak) return lag
            }
            return null
        }
    }
}
