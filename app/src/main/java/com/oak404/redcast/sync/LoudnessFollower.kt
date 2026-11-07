package com.oak404.redcast.sync

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max

/**
 * Turns the sound of a clip into an intensity (0-1), one block of audio at a
 * time. RedGIFs clips range from near silence to clipping (Trending runs from
 * about -68 to -12 dBFS on average), so it doesn't use a fixed scale: it
 * follows each clip's own quiet floor and loud peaks, and places each moment
 * between the two. Rising is quick and falling slow, so a moan swells the toy
 * and it eases off after. Under [GATE_DB] is silence, whatever the range.
 *
 * Not thread-safe: feed it from one thread.
 */
class LoudnessFollower {
    private var floorDb = Float.NaN
    private var peakDb = Float.NaN
    private var smoothed = 0f

    /** The latest intensity (0-1). */
    var intensity = 0f
        private set

    /** Start over, for a new clip or after a seek. */
    fun reset() {
        floorDb = Float.NaN
        peakDb = Float.NaN
        smoothed = 0f
        intensity = 0f
    }

    /** One block of sound: its RMS (0-1 of full scale) over [durationMs]. Returns the new intensity. */
    fun add(rms: Float, durationMs: Float): Float {
        val db = toDb(rms)
        val dt = durationMs / 1000f
        if (floorDb.isNaN()) {
            floorDb = db
            peakDb = max(db, floorDb + MIN_RANGE_DB)
        }
        // The floor drops at once to anything quieter and creeps up through steady sound.
        floorDb = if (db < floorDb) db else floorDb + FLOOR_RISE_DB_PER_S * dt
        // The peak jumps to anything louder and sinks slowly through quieter stretches.
        peakDb = if (db > peakDb) db else peakDb - PEAK_FALL_DB_PER_S * dt
        peakDb = max(peakDb, floorDb + MIN_RANGE_DB)

        val target = if (db < GATE_DB || peakDb < GATE_DB) {
            0f
        } else {
            ((db - floorDb) / (peakDb - floorDb)).coerceIn(0f, 1f)
        }
        val tau = if (target > smoothed) ATTACK_S else RELEASE_S
        smoothed += (target - smoothed) * (1f - exp(-dt / tau))
        intensity = smoothed.coerceIn(0f, 1f)
        return intensity
    }

    companion object {
        /** Quieter than this is silence: tape hiss, a room, a silent track. */
        const val GATE_DB = -60f
        /** The smallest stretch between floor and peak, so a flat hum doesn't swing 0 to 1. */
        const val MIN_RANGE_DB = 15f
        const val FLOOR_RISE_DB_PER_S = 3f
        const val PEAK_FALL_DB_PER_S = 2f
        const val ATTACK_S = 0.06f
        const val RELEASE_S = 0.35f
        private const val SILENT_DB = -96f

        fun toDb(rms: Float): Float = if (rms <= 0f) SILENT_DB else max(SILENT_DB, 20f * log10(rms))
    }
}
