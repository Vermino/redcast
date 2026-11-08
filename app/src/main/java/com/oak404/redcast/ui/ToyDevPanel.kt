package com.oak404.redcast.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.oak404.redcast.sync.ClipNote
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.SyncSource
import com.oak404.redcast.sync.ToyLive
import com.oak404.redcast.sync.ToySyncUi
import com.oak404.redcast.sync.TrainedTrack
import com.oak404.redcast.sync.clock
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ToyInfo
import com.oak404.redcast.toys.ToyRun
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

private val Track = Color(0x8862B6FF)
private val Live = Color(0xFFFF6F91)
private val Playhead = Color.White
private val Dim = Color(0xB3FFFFFF)

/** Train mode: off, pressing a clip's track out, or playing it back to check before sending. */
enum class TrainMode { Off, Training, Review }

/**
 * The finger's level for the toy loop, 0-1, 0 when not pressing. Plain, not Compose state: it
 * changes on every move, and only the pad needs redrawing for that.
 */
class PressLevel {
    @Volatile var value = 0f
}

/**
 * Dev builds: a compact strip over the clip. The clip's track (or the last few seconds of a
 * live reading) with a playhead you can drag to scrub, and the train mode buttons: Train, then
 * Play back to check the track against the clip, then Send. Tap the header for what the clip
 * should feel like, earlier notes and each toy's level.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToyDevPanel(
    gifId: String,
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
    trained: StateFlow<Map<String, TrainedTrack>>,
    mode: TrainMode,
    onMode: (TrainMode) -> Unit,
    speed: Float,
    onSpeed: () -> Unit,
    onRedo: () -> Unit,
    sending: Boolean,
    onSend: (TrainedTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var redo by remember { mutableStateOf(false) }
    val mine = trained.collectAsState().value[gifId]
    // In train mode the strip shows your track as it's pressed out, else the clip's own.
    val mineTimeline = remember(mine?.levels) { mine?.takeIf { it.covered > 0f }?.timeline() }
    // Outside train mode too once the toy follows your track.
    val shown = if (mode != TrainMode.Off || (ui.source == SyncSource.Trained && mineTimeline != null)) mineTimeline else track
    // Live readings have no track to draw, so keep the last few seconds of what the toy was fed.
    val history = remember(live.gifId) { mutableStateListOf<Float>() }
    LaunchedEffect(live) {
        if (shown == null) {
            history += live.intensity ?: 0f
            if (history.size > HISTORY_SAMPLES) history.removeRange(0, history.size - HISTORY_SAMPLES)
        }
    }
    val length = shown?.durationMs?.takeIf { it > 0 } ?: durationMs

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
                    mode == TrainMode.Training -> "Training " + speedLabel(speed)
                    mode == TrainMode.Review -> "Playing back " + speedLabel(speed) +
                        (mine?.let { " · ${(it.covered * 100).roundToInt()}% done" } ?: "")
                    ui.source == SyncSource.Trained -> "Your track"
                    track != null -> "Prepared" + (track.bpm?.let { " $it/min" } ?: "")
                    ui.source == SyncSource.Motion || ui.source == SyncSource.MotionNoSound -> "Motion"
                    else -> "Sound"
                }
                Text(
                    buildString {
                        append(clock(live.positionMs)).append("  ").append(source)
                        append("  toy ").append(ui.level).append('/').append(ui.ceiling)
                        if (ui.run != ToyRun.Running) append("  · toy off")
                    },
                    color = Dim,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (saved > 0 && mode == TrainMode.Off) Text("$saved notes", color = Dim, style = MaterialTheme.typography.labelMedium)
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details", tint = Dim, modifier = Modifier.size(20.dp))
            }

            // Taller while training, to see the shape of what you're pressing out.
            ScrubGraph(
                shown,
                live.positionMs,
                length,
                history,
                onSeek,
                Modifier.fillMaxWidth().height(if (mode == TrainMode.Off) 28.dp else 44.dp),
            )

            FlowRow(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val hasTrack = (mine?.covered ?: 0f) > 0f
                when (mode) {
                    TrainMode.Off -> {
                        LabelButton("Train", highlight = true) { onMode(TrainMode.Training) }
                        if (hasTrack) LabelButton("Play back") { onMode(TrainMode.Review) }
                        LabelButton("Note") { writing = true }
                        if (saved > 0) LabelButton("Undo note") { onUndo() }
                    }
                    TrainMode.Training -> {
                        LabelButton("Play back", highlight = hasTrack) { onMode(TrainMode.Review) }
                        LabelButton("Speed ${speedLabel(speed)}", onClick = onSpeed)
                        if (hasTrack) LabelButton("Redo") { redo = true }
                        LabelButton("Close") { onMode(TrainMode.Off) }
                    }
                    TrainMode.Review -> {
                        LabelButton("Train more") { onMode(TrainMode.Training) }
                        LabelButton("Speed ${speedLabel(speed)}", onClick = onSpeed)
                        val unsent = mine?.unsent == true
                        if (hasTrack) LabelButton(
                            when {
                                sending -> "Sending…"
                                mine != null && !unsent && hasTrack -> "Sent"
                                else -> "Send"
                            },
                            highlight = unsent && !sending,
                        ) { if (unsent && !sending) onSend(mine!!) }
                        LabelButton("Close") { onMode(TrainMode.Off) }
                    }
                }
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
                Line(
                    "Train",
                    "Press Train and the clip loops slowed down. Hold anywhere on it while it should vibrate and " +
                        "slide up for stronger, down for lighter; let go for still. Play back to feel it at full speed, " +
                        "then Send. The toy follows your track for this clip from then on.",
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
    if (redo) {
        AlertDialog(
            onDismissRequest = { redo = false },
            title = { Text("Start this clip again?") },
            text = { Text("Clears what you've pressed out for this clip.") },
            confirmButton = {
                TextButton(onClick = {
                    onRedo()
                    redo = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { redo = false }) { Text("Cancel") } },
        )
    }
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
 * Train mode's touchpad, over the whole clip between the strip and the toy button: hold
 * anywhere while it should vibrate and slide up and down for how strong, like a fader. The top
 * is full strength, the bottom barely on, and letting go is still. Every touch lands here, so
 * nothing under it (the clip, its text, swipes) can take it; a second finger takes over from the
 * first. A light tick at each tenth so the level can be felt without looking.
 */
@Composable
fun TrainPad(onLevel: (Float) -> Unit, modifier: Modifier = Modifier) {
    var level by remember { mutableFloatStateOf(0f) }
    var fingerY by remember { mutableStateOf<Float?>(null) }
    var touched by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box(
        modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                var step = -1
                while (true) {
                    val event = awaitPointerEvent()
                    // The newest finger still down sets the level.
                    val held = event.changes.lastOrNull { it.pressed }
                    event.changes.forEach { it.consume() }
                    val y = held?.position?.y?.coerceIn(0f, size.height.toFloat())
                    val next = if (y == null) 0f else trainLevel(y, size.height.toFloat())
                    fingerY = y
                    if (y != null) touched = true
                    if (next != level) {
                        level = next
                        onLevel(next)
                    }
                    val nextStep = if (y == null) -1 else (next * 10).roundToInt()
                    if (nextStep != step && nextStep >= 0) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    step = nextStep
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // The fader down the right edge, ticked in tenths.
            val barW = 40.dp.toPx()
            val barX = w - barW - 8.dp.toPx()
            drawRoundRect(Color(0x55000000), Offset(barX, 0f), Size(barW, h), CornerRadius(barW / 2))
            for (i in 1..9) {
                val y = h - h * i / 10f
                drawLine(Color(0x55FFFFFF), Offset(barX + barW * 0.3f, y), Offset(barX + barW * 0.7f, y), strokeWidth = 1.dp.toPx())
            }
            if (level > 0f) {
                val top = h - level * h
                drawRoundRect(Live.copy(alpha = 0.85f), Offset(barX, top), Size(barW, h - top), CornerRadius(barW / 2))
            }
            fingerY?.let { y ->
                // A faint line across the clip at the finger's height.
                drawLine(Color(0x66FFFFFF), Offset(0f, y), Offset(barX, y), strokeWidth = 1.dp.toPx())
            }
        }
        if (fingerY != null) {
            Text(
                (level * 10).roundToInt().toString(),
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 56.dp)
                    .background(Color(0x99000000), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 2.dp),
            )
        }
        if (!touched) {
            Text(
                "Hold anywhere while it should vibrate\nSlide up for stronger, down for lighter\nLet go for still",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp, end = 48.dp)
                    .background(Color(0x99000000), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

/** The level for a finger [y] px down a pad [height] px tall: full at the top, barely on at the bottom. */
fun trainLevel(y: Float, height: Float): Float =
    if (height <= 0f) 0f else (1f - y / height).coerceIn(MIN_TRAIN_LEVEL, 1f)

private const val MIN_TRAIN_LEVEL = 0.05f

/** Speeds to train or play back at, slowest first; training starts at half, playback at full. */
val TRAIN_SPEEDS = listOf(0.25f, 0.5f, 1f)

fun nextSpeed(speed: Float): Float = TRAIN_SPEEDS[(TRAIN_SPEEDS.indexOf(speed) + 1) % TRAIN_SPEEDS.size]

fun speedLabel(speed: Float): String = when (speed) {
    0.25f -> "¼×"
    0.5f -> "½×"
    else -> "1×"
}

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
