package com.oak404.redcast.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.oak404.redcast.R
import com.oak404.redcast.sync.ClipNote
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.SyncSource
import com.oak404.redcast.sync.ToyLive
import com.oak404.redcast.sync.ToySyncUi
import com.oak404.redcast.sync.clock
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ToyInfo
import com.oak404.redcast.toys.ToyRun

private val Track = Color(0x8862B6FF)
private val Live = Color(0xFFFF6F91)
private val Playhead = Color.White
private val Dim = Color(0xB3FFFFFF)

/** One-tap feedback, like live-stream reactions. [label] is what the report says. */
data class Reaction(val label: String, @DrawableRes val icon: Int)

val REACTIONS = listOf(
    Reaction("Good", R.drawable.react_good),
    Reaction("Too strong", R.drawable.react_strong),
    Reaction("Too weak", R.drawable.react_weak),
    Reaction("Off-beat", R.drawable.react_offbeat),
    Reaction("Should stop", R.drawable.react_stop),
    Reaction("Should go", R.drawable.react_go),
)

/** A tapped reaction on its way out, from its [row] on the rail. */
private data class Floating(val id: Long, val reaction: Reaction, val row: Int)

/**
 * Dev builds: a compact strip over the clip. The clip's track (or the last few seconds of a
 * live reading) with a playhead you can drag to scrub, and Train, Note and Undo. The reactions
 * are in a [ReactionRail] down the side. Tap the header for what the clip should feel like,
 * earlier notes and each toy's level.
 */
@Composable
fun ToyDevPanel(
    creator: String?,
    ui: ToySyncUi,
    live: ToyLive,
    track: MotionTimeline?,
    durationMs: Long,
    note: ClipNote?,
    saved: Int,
    /** With several toys or motors, what each is getting right now. */
    perToy: String,
    onFeedback: (label: String, note: String) -> Unit,
    onUndo: () -> Unit,
    onSeek: (Long) -> Unit,
    training: Boolean,
    onTrain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    // Live readings have no track to draw, so keep the last few seconds of what the toy was fed.
    val history = remember(live.gifId) { mutableStateListOf<Float>() }
    LaunchedEffect(live) {
        if (track == null) {
            history += live.intensity ?: 0f
            if (history.size > HISTORY_SAMPLES) history.removeRange(0, history.size - HISTORY_SAMPLES)
        }
    }
    val length = track?.durationMs?.takeIf { it > 0 } ?: durationMs

    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0x99000000), RoundedCornerShape(14.dp))
                .animateContentSize()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val source = when {
                    ui.source == SyncSource.Finger -> "Training"
                    ui.source == SyncSource.Trained -> "Your track"
                    track != null -> "Prepared" + (track.bpm?.let { " $it/min" } ?: "")
                    ui.source == SyncSource.Motion || ui.source == SyncSource.MotionNoSound -> "Motion"
                    else -> "Sound"
                }
                Text(
                    buildString {
                        append(clock(live.positionMs)).append("  ").append(source)
                        append("  toy ").append(ui.level).append('/').append(ui.ceiling)
                        live.intensity?.let { append("  track ").append("%.1f".format(it * 10)) }
                        if (ui.run != ToyRun.Running) append("  · toy off")
                    },
                    color = Dim,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (saved > 0) Text("$saved saved", color = Dim, style = MaterialTheme.typography.labelMedium)
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details", tint = Dim, modifier = Modifier.size(20.dp))
            }

            ScrubGraph(track, live.positionMs, length, history, onSeek, Modifier.fillMaxWidth().height(28.dp))

            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LabelButton(if (training) "Done training" else "Train", highlight = training, onClick = onTrain)
                LabelButton("Note") { writing = true }
                if (saved > 0) LabelButton("Undo") { onUndo() }
            }

            if (open) {
                if (note != null) {
                    Line("Should", note.expect)
                    if (note.earlier.isNotBlank()) Line("You said", note.earlier)
                } else {
                    Line(
                        "Notes",
                        when {
                            track == null -> "Live reading: the pink line is what the toy was fed over the last few seconds."
                            track.bpm != null -> "No notes for this clip. Its track locks onto strokes at ${track.bpm}/min."
                            else -> "No notes for this clip. Its track follows general motion."
                        },
                    )
                }
                if (perToy.isNotEmpty()) Line("Toys", perToy)
                Line("Clip", listOfNotNull(creator, "tap or drag the strip to scrub").joinToString(" · "))
                Line("Train", "Press Train, then hold anywhere on the clip while it should vibrate; press harder or slide up for stronger. Your track goes with the feedback, and the toy follows it next time.")
                Text(
                    "Send them from Settings → Toys",
                    color = Dim,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }

    if (writing) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { writing = false },
            title = { Text("Note at ${clock(live.positionMs)}") },
            text = {
                OutlinedTextField(text, { text = it }, placeholder = { Text("What should it be doing here?") })
            },
            confirmButton = {
                TextButton(onClick = {
                    if (text.isNotBlank()) onFeedback("Note", text)
                    writing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { writing = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The reactions down the side of the clip, each with its name, like live-stream reactions: tap
 * one at the moment it applies and it floats off over the clip as it's saved.
 */
@Composable
fun ReactionRail(onReact: (String) -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val floating = remember { mutableStateListOf<Floating>() }
    Box(modifier) {
        Column(
            Modifier
                .background(Color(0x77000000), RoundedCornerShape(16.dp))
                .padding(vertical = 4.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            REACTIONS.forEachIndexed { index, reaction ->
                Column(
                    Modifier
                        .width(RAIL_WIDTH)
                        .height(RAIL_ROW)
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onReact(reaction.label)
                            floating += Floating(System.nanoTime(), reaction, index)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Image(painterResource(reaction.icon), contentDescription = null, modifier = Modifier.size(34.dp))
                    Text(reaction.label, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
        floating.forEach { item ->
            key(item.id) {
                FloatingReaction(item) { floating.remove(item) }
            }
        }
    }
}

private val RAIL_WIDTH = 68.dp
private val RAIL_ROW = 56.dp

@Composable
private fun FloatingReaction(item: Floating, onDone: () -> Unit) {
    val move = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        move.animateTo(1f, tween(1200))
        onDone()
    }
    val t = move.value
    val sway = when (item.id % 3) { 0L -> -1f; 1L -> 1f; else -> 0f }
    // From its row on the rail, out across the clip and up.
    Image(
        painterResource(item.reaction.icon),
        contentDescription = null,
        modifier = Modifier
            .offset(
                x = 18.dp + (160 * t).dp,
                y = RAIL_ROW * item.row + 10.dp - (110 * t).dp + (sway * 20 * t).dp,
            )
            .size((36 + 26 * t).dp)
            .alpha(1f - t * t),
    )
}

@Composable
private fun LabelButton(label: String, highlight: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .background(if (highlight) Color(0xDDE5383B) else Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/**
 * Train mode, over the clip: hold anywhere while it should vibrate. How hard you press sets the
 * strength on screens that report pressure; sliding up from where you pressed makes it stronger
 * and down weaker on any phone. [onLevel] gets 0-1 while pressed, and 0 once let go.
 */
@Composable
fun TrainPad(level: Float, pressed: Boolean, onLevel: (level: Float, pressed: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val pressure = remember { PressureRange() }
    Box(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val startY = down.position.y
                fun levelOf(change: PointerInputChange): Float =
                    trainLevel(pressure.place(change.pressure), (startY - change.position.y) / (size.height * 0.35f))
                onLevel(levelOf(down), true)
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    onLevel(levelOf(change), true)
                }
                onLevel(0f, false)
            }
        },
    ) {
        // A meter down the right edge.
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp)
                .width(14.dp)
                .height(METER)
                .background(Color(0x44FFFFFF), RoundedCornerShape(7.dp)),
        ) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .width(14.dp)
                    .height(METER * level.coerceIn(0f, 1f))
                    .background(Live, RoundedCornerShape(7.dp)),
            )
        }
        if (!pressed) {
            Text(
                "Hold while it should vibrate\nPress harder or slide up for stronger",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0x99000000), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

private val METER = 220.dp

/**
 * The range of pressures this screen has reported, so a press can be placed in it. Many screens
 * report a fixed pressure; until it has really varied, every press counts as middling.
 */
class PressureRange {
    private var low = Float.MAX_VALUE
    private var high = -Float.MAX_VALUE

    /** Where [pressure] sits, 0-1, or 0.5 while the screen hasn't shown it can tell. */
    fun place(pressure: Float): Float {
        low = minOf(low, pressure)
        high = maxOf(high, pressure)
        val spread = high - low
        return if (spread < MIN_SPREAD) 0.5f else ((pressure - low) / spread).coerceIn(0f, 1f)
    }

    private companion object {
        const val MIN_SPREAD = 0.15f
    }
}

/** A finger's level: [press] 0-1 (0.5 middling) spans 0.25-0.75, and [slide] adds or takes away. */
fun trainLevel(press: Float, slide: Float): Float = (0.25f + press * 0.5f + slide).coerceIn(0.05f, 1f)

@Composable
private fun Line(label: String, text: String) {
    Row(Modifier.padding(top = 3.dp)) {
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.width(64.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * The whole track with a playhead, or the recent live readings scrolling left. Tap or drag to
 * move through the clip; the playhead follows the finger until it's let go.
 */
@Composable
private fun ScrubGraph(
    track: MotionTimeline?,
    positionMs: Long,
    lengthMs: Long,
    history: List<Float>,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val canSeek = lengthMs > 0
    Canvas(
        modifier
            .background(Color(0x22FFFFFF), RoundedCornerShape(6.dp))
            .pointerInput(lengthMs) {
                if (!canSeek) return@pointerInput
                detectTapGestures { offset -> onSeek(((offset.x / size.width).coerceIn(0f, 1f) * lengthMs).toLong()) }
            }
            .pointerInput(lengthMs) {
                if (!canSeek) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        dragging?.let { onSeek((it * lengthMs).toLong()) }
                        dragging = null
                    },
                    onDragCancel = { dragging = null },
                ) { change, _ ->
                    change.consume()
                    dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            },
    ) {
        val w = size.width
        val h = size.height
        // 5/10 guide, the level most notes talk about.
        drawLine(Color(0x33FFFFFF), Offset(0f, h / 2), Offset(w, h / 2))
        if (track != null && track.levels.isNotEmpty()) {
            val levels = track.levels
            val path = Path().apply {
                moveTo(0f, h)
                // One point per pixel column at most: a minute-long track has 1200 levels.
                val columns = minOf(levels.size, w.toInt().coerceAtLeast(1))
                for (c in 0 until columns) {
                    val from = c * levels.size / columns
                    val to = ((c + 1) * levels.size / columns).coerceAtLeast(from + 1)
                    var peak = 0f
                    for (i in from until to) peak = maxOf(peak, levels[i])
                    lineTo(c * w / columns, h - peak * h)
                }
                lineTo(w, h)
                close()
            }
            drawPath(path, Track)
        } else if (history.size > 1) {
            val step = w / (HISTORY_SAMPLES - 1)
            val start = (HISTORY_SAMPLES - history.size) * step
            for (i in 1 until history.size) {
                drawLine(
                    Live,
                    Offset(start + (i - 1) * step, h - history[i - 1] * h),
                    Offset(start + i * step, h - history[i] * h),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
        if (canSeek) {
            val x = (dragging ?: (positionMs.toFloat() / lengthMs).coerceIn(0f, 1f)) * w
            drawLine(Playhead, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx())
        }
    }
}

/** About 8 seconds of 50 ms ticks. */
private const val HISTORY_SAMPLES = 160

/**
 * What each toy was sent, by name: "Lush 6 · Edge 6/3". Empty with one single-motor toy, where
 * the overall level already says it all.
 */
fun perToyLevels(sent: Map<String, IntArray>, toys: List<ToyInfo>): String {
    if (sent.isEmpty() || (sent.size == 1 && sent.values.first().size < 2)) return ""
    return sent.entries.joinToString(" · ") { (address, levels) ->
        val toy = toys.firstOrNull { it.address == address }
        val name = toy?.modelName?.takeIf { it != Lovense.UNKNOWN.name } ?: toy?.name ?: address.takeLast(5)
        name + " " + levels.joinToString("/")
    }
}
