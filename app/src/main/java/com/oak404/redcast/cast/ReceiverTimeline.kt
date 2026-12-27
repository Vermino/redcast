package com.oak404.redcast.cast

import com.google.android.gms.cast.MediaSeekOptions

internal data class ReceiverItem(val generation: Long, val itemId: Int, val gifId: String)
internal data class ReceiverPosition(
    val item: ReceiverItem,
    val positionMs: Long,
    val durationMs: Long,
    val seekable: Boolean,
)

/** Recheck the active queue at release and again when the asynchronous command completes. */
internal class ReceiverTimeline(
    private val read: () -> ReceiverPosition?,
    private val send: (MediaSeekOptions, (Boolean) -> Unit) -> Unit,
    private val report: (Boolean) -> Unit,
) {
    private var latest = 0L

    fun positionFor(gifId: String): ReceiverPosition? = read()?.takeIf {
        it.item.gifId == gifId && it.seekable && it.durationMs > 0
    }

    fun seek(item: ReceiverItem, targetMs: Long) {
        val current = positionFor(item.gifId)?.takeIf { it.item == item } ?: return
        val request = ++latest
        val options = MediaSeekOptions.Builder()
            .setPosition(targetMs.coerceIn(0, current.durationMs - 1))
            .setResumeState(MediaSeekOptions.RESUME_STATE_UNCHANGED)
            .build()
        send(options) { success ->
            if (request == latest && read()?.item == item) report(success)
        }
    }
}
