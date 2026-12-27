package com.oak404.redcast.data

/**
 * Which clips a feed shows, applied to the feed itself so the gallery, the player, autoscroll
 * and the Cast queue all walk the same list.
 *
 * [portrait] is the screen shape clips must suit: true for upright, false for wide, null for
 * either. [minSec] and [maxSec] bound the length in whole seconds, 0 meaning no bound.
 * [soundOnly] leaves out silent clips. A clip whose size, length or sound isn't known passes, as
 * square clips pass both shapes (owner decision on issue #16).
 */
data class ClipFilter(
    val portrait: Boolean? = null,
    val minSec: Int = 0,
    val maxSec: Int = 0,
    val soundOnly: Boolean = false,
) {
    val active: Boolean get() = portrait != null || minSec > 0 || maxSec > 0 || soundOnly

    fun passes(gif: Gif): Boolean {
        if (soundOnly && gif.hasAudio == false) return false
        if (portrait != null && !gif.fitsScreen(portrait)) return false
        val length = gif.durationSec
        if (length <= 0) return true
        if (minSec > 0 && length < minSec) return false
        // The gallery shows whole seconds, so a 30.4 s clip is a "30s" clip and fits a 30 s cap.
        if (maxSec > 0 && length >= maxSec + 1) return false
        return true
    }

    companion object {
        /**
         * The filter for these settings with the screen held [portrait] or not. While [casting]
         * the length bounds and sound-only still apply and the TV counts as a wide screen (owner
         * decision on issue #16). [extraMinSec] is a further minimum on top, such as a toy's.
         */
        fun of(settings: Settings, portrait: Boolean, casting: Boolean, extraMinSec: Int = 0) = ClipFilter(
            portrait = if (!settings.matchOrientation) null else !casting && portrait,
            minSec = maxOf(settings.minClipSec, extraMinSec),
            maxSec = settings.maxClipSec,
            soundOnly = settings.soundOnly,
        )
    }
}
