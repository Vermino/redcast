package com.oak404.redcast.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.oak404.redcast.cast.CastController
import com.oak404.redcast.cast.ReceiverItem
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToLong

private const val TICK_MS = 200L
internal val TimelineHeight = 48.dp

@Composable
internal fun PlaybackTimeline(player: Player, cast: CastController, gifId: String, casting: Boolean, navigate: (Int) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(gifId, casting) {
        var duration by remember { mutableStateOf(0L) }
        var position by remember { mutableStateOf(0L) }
        var receiverItem by remember { mutableStateOf<ReceiverItem?>(null) }
        LaunchedEffect(player, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (casting) {
                        val remote = cast.timeline.positionFor(gifId)
                        receiverItem = remote?.item
                        duration = remote?.durationMs ?: 0
                        position = remote?.positionMs ?: 0
                    } else {
                        duration = if (player.currentMediaItem?.mediaId == gifId && player.isCurrentMediaItemSeekable) {
                            player.duration
                        } else 0
                        position = player.currentPosition
                    }
                    delay(TICK_MS)
                }
            }
        }
        val item = receiverItem
        key(item) {
            SeekBar(position, duration, navigate) { target ->
                if (casting) {
                    if (item != null) cast.timeline.seek(item, target)
                } else if (cast.deviceName.value == null && player.currentMediaItem?.mediaId == gifId &&
                    player.isCurrentMediaItemSeekable && player.duration > 0
                ) {
                    player.seekTo(target.coerceIn(0, player.duration - 1))
                }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val seconds = ms / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

/** Preview under the finger. Only releasing the same gesture on the same clip sends a seek. */
@Composable
internal fun SeekBar(positionMs: Long, durationMs: Long, navigate: (Int) -> Unit = {}, onSeek: (Long) -> Unit) {
    val send by rememberUpdatedState(onSeek)
    val page by rememberUpdatedState(navigate)
    var preview by remember(durationMs) { mutableStateOf<Float?>(null) }
    var keyTarget by remember(durationMs) { mutableStateOf<Float?>(null) }
    LaunchedEffect(keyTarget) {
        if (keyTarget != null) {
            delay(TICK_MS * 2)
            keyTarget = null
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var focused by remember { mutableStateOf(false) }
    val enabled = durationMs > 0
    val fraction = preview ?: keyTarget ?: if (enabled) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shown = if (enabled) (fraction.toDouble() * durationMs).roundToLong() else 0L
    fun seek(value: Float): Boolean {
        if (!enabled || !value.isFinite()) return false
        send((value.coerceIn(0f, 1f).toDouble() * durationMs).roundToLong().coerceAtMost(durationMs - 1))
        return true
    }
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .65f)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (enabled) clock(shown) else "--:--", color = Color.White, style = MaterialTheme.typography.labelMedium)
        Canvas(
            Modifier.weight(1f).height(TimelineHeight)
                .semantics {
                    contentDescription = "Clip timeline"
                    if (enabled) {
                        stateDescription = "${clock(shown)} of ${clock(durationMs)}"
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        setProgress { keyTarget = null; seek(it) }
                    } else stateDescription = "Seeking unavailable"
                }
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent {
                    if (it.type != KeyEventType.KeyDown || !enabled) return@onKeyEvent false
                    val step = when (it.key) {
                        Key.DirectionLeft -> -.05f
                        Key.DirectionRight -> .05f
                        else -> return@onKeyEvent false
                    }
                    // Several key events may precede the next player sample.
                    val target = ((keyTarget ?: fraction) + if (rtl) -step else step).coerceIn(0f, 1f)
                    keyTarget = target
                    seek(target)
                }
                .focusable(enabled)
                .scrub(durationMs, rtl, { preview = it }, { page(it) }) {
                    keyTarget = null
                    seek(it)
                },
        ) {
            val inset = 12.dp.toPx().coerceAtMost(center.x)
            val start = Offset(if (rtl) size.width - inset else inset, center.y)
            val end = Offset(size.width - start.x, center.y)
            val head = Offset(start.x + fraction * (end.x - start.x), center.y)
            val active = preview != null || focused
            val thickness = if (active) 6.dp.toPx() else 3.dp.toPx()
            drawLine(Color.White.copy(alpha = .4f), start, end, thickness, StrokeCap.Round)
            if (enabled) {
                drawLine(accent, start, head, thickness, StrokeCap.Round)
                drawCircle(Color.White, if (active) 9.dp.toPx() else 5.dp.toPx(), head)
            }
        }
        Text(if (enabled) "−${clock(durationMs - shown)}" else "--:--", color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

private fun Modifier.scrub(
    durationMs: Long, rtl: Boolean, preview: (Float?) -> Unit, navigate: (Int) -> Unit, commit: (Float) -> Unit,
): Modifier {
    // Even a pointerInput that immediately returns blocks the pager underneath it.
    if (durationMs <= 0) return this
    return pointerInput(durationMs, rtl) {
        val inset = 12.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            var change = down
            var vertical: Boolean? = null
            try {
                while (change.id == down.id && !change.isConsumed) {
                    val delta = change.position - down.position
                    if (vertical == null && delta.getDistance() > viewConfiguration.touchSlop) {
                        vertical = abs(delta.y) > abs(delta.x)
                    }
                    // A full swipe that began on the timeline can't reach the sibling
                    // pager. Only a clear vertical gesture beyond the bar changes clips.
                    if (vertical == true) {
                        change.consume()
                        preview(null)
                        if (!change.pressed) {
                            if (abs(delta.y) >= 72.dp.toPx()) navigate(if (delta.y < 0) 1 else -1)
                            break
                        }
                        change = awaitPointerEvent().changes.singleOrNull() ?: break
                        continue
                    }
                    val x = if (rtl) size.width - change.position.x else change.position.x
                    val fraction = ((x - inset) / (size.width - inset * 2).coerceAtLeast(1f))
                        .coerceIn(0f, 1f)
                    change.consume()
                    if (!change.pressed) {
                        commit(fraction)
                        break
                    }
                    preview(fraction)
                    change = awaitPointerEvent().changes.singleOrNull() ?: break
                }
            } finally {
                preview(null)
            }
        }
    }
}
