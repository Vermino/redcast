package com.oak404.redcast

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/** What to fetch ahead of the clip on screen. */
data class PreloadPlan(
    /** How many of the next clips to fetch the start of. */
    val clips: Int,
    /** How much of each start. */
    val headBytes: Long,
    /** How many of the nearest to then fetch whole. */
    val whole: Int,
    /** How many of the next clips to fetch the poster of. */
    val posters: Int,
    /**
     * How long to wait before fetching any of them: a viewer who is swiping past has moved on
     * within that, and nothing is spent on clips they won't stop at.
     */
    val settleMs: Long = 0,
)

/** The rules for how much is fetched ahead, and for backing off a host that says to. */
object PreloadPolicy {

    private const val HEAD_BYTES = 1_500_000L

    /** The most clips ahead any plan looks. */
    const val LOOK_AHEAD = 6

    private const val SETTLE_MS = 500L

    /**
     * With Data Saver on, nothing. On a metered connection, only the next clip's start. Otherwise
     * the starts of the next six, the whole of the next three, and a few posters.
     */
    fun plan(dataSaver: Boolean, metered: Boolean): PreloadPlan = when {
        dataSaver -> PreloadPlan(clips = 0, headBytes = HEAD_BYTES, whole = 0, posters = 0)
        metered -> PreloadPlan(clips = 1, headBytes = HEAD_BYTES, whole = 0, posters = 0, settleMs = SETTLE_MS)
        else -> PreloadPlan(clips = LOOK_AHEAD, headBytes = HEAD_BYTES, whole = 3, posters = 5, settleMs = SETTLE_MS)
    }

    private const val COOL_OFF_MS = 30_000L
    private const val MIN_COOL_OFF_MS = 1_000L
    private const val MAX_COOL_OFF_MS = 5 * 60_000L

    /** How long to leave the media host alone after a 429 with this Retry-After header. */
    fun coolOffMs(retryAfter: String?): Long {
        val seconds = retryAfter?.trim()?.toLongOrNull() ?: return COOL_OFF_MS
        return seconds.coerceIn(MIN_COOL_OFF_MS / 1000, MAX_COOL_OFF_MS / 1000) * 1000
    }
}

/**
 * Whether the clip on screen has buffer to spare, so that fetching others won't hold it up. It
 * takes more to say yes than to stay saying yes, so preloading isn't stopped and started by every
 * small dip.
 */
class BufferGate {
    private var open = false

    /**
     * [state] is the player's, [aheadMs] how much of the clip is buffered past where it is, and
     * [toEnd] whether that reaches the end of the clip.
     */
    fun update(state: Int, aheadMs: Long, toEnd: Boolean): Boolean {
        open = when {
            state == Player.STATE_ENDED -> true
            state != Player.STATE_READY -> false
            toEnd || aheadMs >= ENOUGH_MS -> true
            aheadMs < LOW_MS -> false
            else -> open
        }
        return open
    }

    companion object {
        const val ENOUGH_MS = 5_000L
        const val LOW_MS = 2_000L
    }
}

/**
 * Tells [onChange], for as long as the caller keeps it running, each time the clip [id] gains or
 * runs short of buffer in [player]. While the player is on some other clip, it has none.
 */
suspend fun watchBuffer(player: Player, id: String, onChange: (Boolean) -> Unit): Nothing {
    val gate = BufferGate()
    var last: Boolean? = null
    while (true) {
        val duration = player.duration
        val buffered = player.bufferedPosition
        val has = player.currentMediaItem?.mediaId == id && gate.update(
            state = player.playbackState,
            aheadMs = buffered - player.currentPosition,
            toEnd = duration != C.TIME_UNSET && buffered >= duration - END_SLACK_MS,
        )
        if (has != last) {
            last = has
            onChange(has)
        }
        delay(BUFFER_POLL_MS)
    }
}

private const val END_SLACK_MS = 100L
private const val BUFFER_POLL_MS = 200L
