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
 * How far the picture slid between two brightness profiles (a frame's rows
 * or columns averaged down to [previous].size bins), in bins, with a
 * fraction: positive when it moved towards the end. Thrusting moves a body
 * up and down or side to side, so tracking this slide follows each stroke
 * one way and back, where [motionEnergy] only sees that something changed.
 */
fun profileShift(previous: FloatArray, current: FloatArray, maxShift: Int): Float {
    require(previous.size == current.size) { "profiles differ in size" }
    val n = current.size
    if (n < maxShift * 3) return 0f
    val meanA = previous.average().toFloat()
    val meanB = current.average().toFloat()
    val costs = FloatArray(maxShift * 2 + 1)
    for (shift in -maxShift..maxShift) {
        var total = 0f
        var pairs = 0
        for (i in maxOf(0, -shift) until minOf(n, n - shift)) {
            total += abs((current[i + shift] - meanB) - (previous[i] - meanA))
            pairs++
        }
        costs[shift + maxShift] = total / pairs
    }
    var best = 0
    for (i in costs.indices) if (costs[i] < costs[best]) best = i
    // Between bins: the bottom of a parabola through the best and its neighbours.
    val fraction = if (best in 1 until costs.lastIndex) {
        val left = costs[best - 1]
        val mid = costs[best]
        val right = costs[best + 1]
        val bend = left - 2 * mid + right
        if (bend > 1e-6f) 0.5f * (left - right) / bend else 0f
    } else {
        0f
    }
    return best - maxShift + fraction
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
        /** Goes up whenever a clip would be read differently, so timelines kept on disk are read again. */
        const val READER_VERSION = 2
        /** Rhythms looked for: a motion every 0.3 s (200 a minute) to every 2.5 s (24 a minute). */
        const val MIN_PERIOD_MS = 300L
        const val MAX_PERIOD_MS = 2_500L
        /** How alike the motion must be one period on for it to count as a rhythm. */
        const val RHYTHM_STRENGTH = 0.3f
        /** Below this much change per cell (of 0-255) between frames, a clip is still, not quietly moving. */
        const val MIN_RANGE = 2f
        /** Two seconds: slower than any stroke, so it takes out drift and pans but not strokes. */
        const val DRIFT_STEPS = 40
        /** A stroke smaller than this (in profile bins) is jitter, not a stroke. */
        const val MIN_SWING = 0.6f
        /** Under this share of the clip's usual full swing, the stroking has stopped. */
        const val REST_SWING = 0.15f
        const val REST_SPAN = 0.15f


        /**
         * Build a timeline from motion [energy] measured at [timesMs] (rising)
         * over a clip [durationMs] long.
         */
        fun build(
            timesMs: LongArray,
            energy: FloatArray,
            durationMs: Long,
            /** How far the picture slid up/down and sideways at each time ([profileShift]), if measured. */
            slideY: FloatArray? = null,
            slideX: FloatArray? = null,
        ): MotionTimeline {
            require(timesMs.size == energy.size) { "times and energy differ in length" }
            val steps = (durationMs / STEP_MS).toInt().coerceAtLeast(1)
            if (energy.size < 2) return MotionTimeline(FloatArray(steps), null)

            val even = resample(timesMs, energy, steps)
            // Each clip on its own scale: its quietest tenth is nothing, its busiest twentieth is full.
            val floor = percentile(even, 0.10f)
            val top = percentile(even, 0.95f)
            val range = maxOf(top - floor, MIN_RANGE)
            val normal = FloatArray(steps) { ((even[it] - floor) / range).coerceIn(0f, 1f) }

            val strokes = strokes(timesMs, slideY, slideX, steps)
            if (strokes != null) {
                // One pulse per stroke, peaking at one end of it, and harder the busier the scene.
                // Where the stroking stops (a pause, a change of position) the toy rests: without
                // [Strokes.going] a still picture sits mid-stroke and would buzz through the pause.
                val period = strokes.period
                val envelope = movingAverage(normal, (period * 2).coerceIn(10, 40))
                val levels = FloatArray(steps) {
                    (strokes.going[it] * (0.4f + 0.6f * envelope[it]) * (0.25f + 0.75f * strokes.position[it]))
                        .coerceIn(0f, 1f)
                }
                return MotionTimeline(levels, (60_000f / (period * STEP_MS)).roundToInt())
            }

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

        /**
         * A clip's strokes: [position] (0-1) at every step, the [period] in steps, and [going]
         * (0-1), how much the picture is actually stroking around each step. [going] is the
         * swing within a stroke either side, against the clip's usual full swing: nothing under
         * [REST_SWING] of it, all there by [REST_SWING] + [REST_SPAN].
         */
        internal class Strokes(val position: FloatArray, val period: Int, val going: FloatArray)

        /**
         * The strokes from whichever direction the picture slides back and forth most
         * regularly; null when neither has a steady rhythm.
         */
        internal fun strokes(timesMs: LongArray, slideY: FloatArray?, slideX: FloatArray?, steps: Int): Strokes? {
            val candidates = listOfNotNull(slideY, slideX).filter { it.size == timesMs.size && it.size >= 2 }
            var best: Triple<FloatArray, Int, Float>? = null
            for (slide in candidates) {
                // Add up the slides into a position, then take out drift and pans over a couple of seconds.
                val position = FloatArray(slide.size)
                for (i in 1 until slide.size) position[i] = position[i - 1] + slide[i]
                val even = resample(timesMs, position, steps)
                val drift = movingAverage(even, DRIFT_STEPS)
                val swing = FloatArray(steps) { even[it] - drift[it] }
                val (period, strength) = rhythm(swing) ?: continue
                if (best == null || strength > best.third) best = Triple(swing, period, strength)
            }
            val (swing, period) = best ?: return null
            val low = percentile(swing, 0.05f)
            val high = percentile(swing, 0.95f)
            if (high - low < MIN_SWING) return null
            val smooth = movingAverage(swing, (period / 6).coerceIn(1, 3))
            val span = high - low
            val going = FloatArray(steps) { i ->
                var least = Float.MAX_VALUE
                var most = -Float.MAX_VALUE
                for (k in maxOf(0, i - period)..minOf(steps - 1, i + period)) {
                    if (smooth[k] < least) least = smooth[k]
                    if (smooth[k] > most) most = smooth[k]
                }
                (((most - least) / span - REST_SWING) / REST_SPAN).coerceIn(0f, 1f)
            }
            return Strokes(
                FloatArray(steps) { ((smooth[it] - low) / span).coerceIn(0f, 1f) },
                period,
                // Eased over half a stroke, so the toy fades out of and into a pause rather than cutting.
                movingAverage(going, (period / 2).coerceAtLeast(2)),
            )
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
        internal fun rhythmPeriod(values: FloatArray): Int? = rhythm(values)?.first

        /** The dominant period in steps and how strongly the signal repeats at it (0-1). */
        internal fun rhythm(values: FloatArray): Pair<Int, Float>? {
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
                if (peak) return lag to scores[lag]
            }
            return null
        }
    }
}
