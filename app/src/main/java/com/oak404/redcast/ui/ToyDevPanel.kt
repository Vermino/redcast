package com.oak404.redcast.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.oak404.redcast.sync.ClipNote
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.SyncSource
import com.oak404.redcast.sync.ToyFeedback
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

/**
 * Dev builds: what the toy should be doing for this clip, next to what it is doing, so a test
 * needs only the phone. Shows the clip's whole prepared track with a playhead (or the last few
 * seconds of a live reading), the expected feel and earlier notes, and one-tap feedback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToyDevPanel(
    creator: String?,
    ui: ToySyncUi,
    live: ToyLive,
    track: MotionTimeline?,
    note: ClipNote?,
    saved: Int,
    /** With several toys or motors, what each is getting right now. */
    perToy: String,
    onFeedback: (label: String, note: String) -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(true) }
    var writing by remember { mutableStateOf(false) }
    var lastSaved by remember { mutableStateOf<String?>(null) }
    // Live readings have no track to draw, so keep the last few seconds of what the toy was fed.
    val history = remember(live.gifId) { mutableStateListOf<Float>() }
    LaunchedEffect(live) {
        if (track == null) {
            history += live.intensity ?: 0f
            if (history.size > HISTORY_SAMPLES) history.removeRange(0, history.size - HISTORY_SAMPLES)
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            .background(Color(0xB3000000), RoundedCornerShape(12.dp))
            .animateContentSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val source = when {
                track != null -> "Prepared" + (track.bpm?.let { " $it/min" } ?: "")
                ui.source == SyncSource.Motion || ui.source == SyncSource.MotionNoSound -> "Motion"
                else -> "Sound"
            }
            Text(
                listOfNotNull(creator, source).joinToString(" · "),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Text(
                buildString {
                    append(clock(live.positionMs))
                    append("  toy ").append(ui.level).append('/').append(ui.ceiling)
                    live.intensity?.let { append("  track ").append("%.1f".format(it * 10)).append("/10") }
                },
                color = Dim,
                style = MaterialTheme.typography.labelMedium,
            )
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Dev panel", tint = Dim)
        }
        if (!open) return@Column

        Spacer(Modifier.height(4.dp))
        if (perToy.isNotEmpty()) Line("Toys", perToy)
        Graph(track, live.positionMs, history, Modifier.fillMaxWidth().height(44.dp))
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
        if (ui.run != ToyRun.Running) {
            Text("Start the toy to record what it's doing with your feedback.", color = Dim, style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ToyFeedback.LABELS.forEach { label ->
                Chip(label) {
                    onFeedback(label, "")
                    lastSaved = label
                }
            }
            Chip("Note…") { writing = true }
            if (saved > 0) Chip("Undo") {
                onUndo()
                lastSaved = null
            }
        }
        Text(
            buildString {
                append(saved).append(if (saved == 1) " note saved" else " notes saved")
                lastSaved?.let { append(" · last: ").append(it) }
                append(" · share them from Settings → Toys")
            },
            color = Dim,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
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
                    if (text.isNotBlank()) {
                        onFeedback("Note", text)
                        lastSaved = "Note"
                    }
                    writing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { writing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Line(label: String, text: String) {
    Row(Modifier.padding(top = 3.dp)) {
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.width(64.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .background(Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** The whole track with a playhead, or the recent live readings scrolling left. */
@Composable
private fun Graph(track: MotionTimeline?, positionMs: Long, history: List<Float>, modifier: Modifier) {
    Canvas(modifier.background(Color(0x22FFFFFF), RoundedCornerShape(6.dp))) {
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
            val x = (positionMs.toFloat() / track.durationMs).coerceIn(0f, 1f) * w
            drawLine(Playhead, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx())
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
