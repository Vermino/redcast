package com.oak404.redcast.data

import kotlin.math.abs
import kotlin.math.round

/**
 * Whether [a] and [b] are one video under two ids, such as a re-upload, going only by what a listing
 * already says about them. Both lengths must be known and no more than 0.05 s apart, and then either
 *
 * - both name the same poster file (whatever follows a `?` aside), or
 * - one creator posted both, at the same known width and height, with the same tags (at least one;
 *   order and case aside), and neither length is within 0.05 s of a whole second.
 *
 * Two different clips by one creator aren't taken for one just for being alike: creators reuse
 * sizes and tags, so the length has to agree to a fraction of a second as well, and a round length,
 * where clips cut to a limit all land, counts for nothing. A re-upload that was re-tagged or has a
 * round length gets through; seeing a clip twice costs less than never seeing one.
 */
internal fun isRepeat(a: Gif, b: Gif): Boolean {
    if (a.durationSec <= 0 || b.durationSec <= 0) return false
    if (abs(a.durationSec - b.durationSec) > LENGTH_TOLERANCE_SEC) return false
    val poster = a.posterFile()
    if (poster != null && poster == b.posterFile()) return true
    return a.userName.isNotBlank() && a.userName.equals(b.userName, ignoreCase = true) &&
        a.width > 0 && a.height > 0 && a.width == b.width && a.height == b.height &&
        !isRound(a.durationSec) && !isRound(b.durationSec) &&
        a.tags.isNotEmpty() && a.tagSet() == b.tagSet()
}

/** These clips without those that repeat one in [shown], or one before them here. */
internal fun List<Gif>.withoutRepeats(shown: List<Gif>): List<Gif> {
    val kept = ArrayList<Gif>(size)
    for (gif in this) {
        if (shown.none { isRepeat(it, gif) } && kept.none { isRepeat(it, gif) }) kept += gif
    }
    return kept
}

/**
 * Whether [page] of this listing is clips the person gathered themselves. Those all show, however
 * alike: one they liked, watched or saved shouldn't be missing. What a saved list goes on to
 * suggest, from its second page, isn't theirs yet.
 */
internal fun FeedSource.isOwnClips(page: Int): Boolean = when (this) {
    FeedSource.Liked, FeedSource.History -> true
    is FeedSource.SavedList -> page == 1
    else -> false
}

/** The file the poster address names, or null when it names none. */
private fun Gif.posterFile(): String? {
    val address = posterUrl.substringBefore('?').substringBefore('#')
    val name = address.substringAfter("://").substringAfter('/', "").substringAfterLast('/')
    return address.takeIf { '.' in name }
}

private fun Gif.tagSet(): Set<String> = tags.mapTo(HashSet()) { it.lowercase() }

private fun isRound(seconds: Double) = abs(seconds - round(seconds)) <= LENGTH_TOLERANCE_SEC

private const val LENGTH_TOLERANCE_SEC = 0.05
