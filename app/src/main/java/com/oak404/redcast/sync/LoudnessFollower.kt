package com.oak404.redcast.sync

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max

/**
 * Turns the sound of a clip into an intensity (0-1), one block of audio at a
 * time. RedGIFs clips range from near silence to clipping (Trending runs from
 * about -68 to -12 dBFS on average), so it doesn't use a fixed scale: it
 * places each moment between the clip's usual quiet and its usual loud over
 * the last [WINDOW_S] seconds, so a quiet clip and a loud one feel alike.
 *
 * While a scene has sound it keeps a low base buzz and each sound rises from
 * there, rather than swinging the toy between nothing and full on every slap
 * or moan. [response] (0-1) sets how much it jumps: steady holds a higher
 * base and eases off slowly, punchy follows each sound from near nothing.
 * Under [GATE_DB] is silence, and the toy rests.
 *
 * Not thread-safe: feed it from one thread.
 */
class LoudnessFollower(response: Float = BALANCED) {
    private val punch = response.coerceIn(0f, 1f)
    private val base = BASE_STEADY + (BASE_PUNCHY - BASE_STEADY) * punch
    private val releaseS = RELEASE_STEADY_S + (RELEASE_PUNCHY_S - RELEASE_STEADY_S) * punch

    private val history = FloatArray(HISTORY)
    private var head = 0
    private var count = 0
    private val sorted = FloatArray(HISTORY)
    private var smoothed = 0f
    private var sinceSoundS = Float.MAX_VALUE
    private var heardS = 0f

    /** The latest intensity (0-1). */
    var intensity = 0f
        private set

    /** Start over, for a new clip or after a seek. */
    fun reset() {
        count = 0
        head = 0
        smoothed = 0f
        sinceSoundS = Float.MAX_VALUE
        heardS = 0f
        intensity = 0f
    }

    /** One block of sound: its RMS (0-1 of full scale) over [durationMs]. Returns the new intensity. */
    fun add(rms: Float, durationMs: Float): Float {
        val db = toDb(rms)
        val dt = durationMs / 1000f
        history[head] = db
        head = (head + 1) % HISTORY
        count = minOf(count + 1, HISTORY)
        heardS += dt
        sinceSoundS = if (db >= GATE_DB) 0f else sinceSoundS + dt

        // The clip's usual quiet and usual loud, not one loud spike; a gap counts as the gate,
        // so a slap after silence rises from the bottom however quiet the clip is.
        var sounding = 0
        for (i in 0 until count) {
            if (history[i] >= GATE_DB) sounding++
            sorted[i] = max(history[i], GATE_DB)
        }
        sorted.sort(0, count)
        val peak = sorted[((count - 1) * PEAK_PERCENTILE).toInt()]
        val floor = sorted[((count - 1) * FLOOR_PERCENTILE).toInt()]
            .coerceIn(peak - MAX_RANGE_DB, peak - MIN_RANGE_DB)

        val active = sinceSoundS <= HOLD_S && sounding > 0
        val target = if (!active) {
            0f
        } else {
            val norm = if (db < GATE_DB) 0f else ((db - floor) / (peak - floor)).coerceIn(0f, 1f)
            // Eases in over the first moments, while there's little to judge the clip by.
            val warm = (heardS / WARM_UP_S).coerceIn(0f, 1f)
            (base + (1f - base) * norm) * warm
        }
        val tau = if (target > smoothed) ATTACK_S else releaseS
        smoothed += (target - smoothed) * (1f - exp(-dt / tau))
        intensity = smoothed.coerceIn(0f, 1f)
        return intensity
    }

    companion object {
        /** Quieter than this is silence: tape hiss, a room, a silent track. */
        const val GATE_DB = -60f
        /** The smallest stretch between quiet and loud, so a flat hum doesn't swing 0 to 1. */
        const val MIN_RANGE_DB = 20f
        /** The widest: a clip with near-silent stretches still puts its sounds high on the scale. */
        const val MAX_RANGE_DB = 30f
        const val WINDOW_S = 6f
        const val FLOOR_PERCENTILE = 0.2f
        const val PEAK_PERCENTILE = 0.97f
        /** A gap in the sound this long still counts as the same scene. */
        const val HOLD_S = 1.2f
        const val WARM_UP_S = 0.6f
        const val ATTACK_S = 0.07f
        const val BASE_STEADY = 0.4f
        const val BASE_PUNCHY = 0.08f
        const val RELEASE_STEADY_S = 0.9f
        const val RELEASE_PUNCHY_S = 0.3f
        const val STEADY = 0f
        const val BALANCED = 0.5f
        const val PUNCHY = 1f
        private const val BLOCK_S = 0.025f
        private const val HISTORY = (WINDOW_S / BLOCK_S).toInt()
        private const val SILENT_DB = -96f

        fun toDb(rms: Float): Float = if (rms <= 0f) SILENT_DB else max(SILENT_DB, 20f * log10(rms))
    }
}
