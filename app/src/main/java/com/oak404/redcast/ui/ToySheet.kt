package com.oak404.redcast.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.data.TOY_DEFAULT_CEILING
import com.oak404.redcast.data.TOY_MAX_LEVEL
import com.oak404.redcast.data.ToyMode
import com.oak404.redcast.sync.ToySyncUi
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ManualPad
import com.oak404.redcast.toys.PadLane
import com.oak404.redcast.toys.ToyInfo
import com.oak404.redcast.toys.ToyPref
import com.oak404.redcast.toys.ToyRun
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** What the toy sheet can do when it's opened over the player; elsewhere there is nothing to start. */
class ToySheetPlayer(
    val ui: ToySyncUi,
    val onToggle: () -> Unit,
    val onManual: () -> Unit,
)

/**
 * The toys, from anywhere: each one as a card (connection, whose it is, battery), what it's doing
 * right now, what it follows, how strong it may get, and one big stop. Laid out the way toy
 * remotes are, so it reads at a glance to anyone who has used one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToySheet(viewModel: MainViewModel, player: ToySheetPlayer?, onDismiss: () -> Unit) {
    val toys = viewModel.toys
    val status by toys.status.collectAsStateWithLifecycle()
    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    val running = player?.ui?.run == ToyRun.Running
    val toSettings = {
        onDismiss()
        viewModel.openSettings(SettingsPage.Toys)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            SheetLabel("My toys")
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
            ) {
                items(status.toys, key = { it.address }) { toy ->
                    ToyCard(toy, settings.toyPrefs[toy.address] ?: ToyPref(), running, toSettings)
                }
                item(key = "add a toy") {
                    Box(
                        Modifier
                            .size(width = 64.dp, height = 104.dp)
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = toSettings),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add a toy")
                    }
                }
            }

            if (player != null) LiveTrace(player.ui)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp),
            ) {
                ModeButton(Icons.AutoMirrored.Filled.VolumeUp, "Sound", settings.toyMode == ToyMode.Sound, Modifier.weight(1f)) {
                    viewModel.updateSettings { it.copy(toyMode = ToyMode.Sound) }
                }
                ModeButton(Icons.AutoMirrored.Filled.DirectionsRun, "Motion", settings.toyMode == ToyMode.Motion, Modifier.weight(1f)) {
                    viewModel.updateSettings { it.copy(toyMode = ToyMode.Motion) }
                }
                ModeButton(Icons.Default.TouchApp, "Manual", false, Modifier.weight(1f), enabled = player != null) {
                    onDismiss()
                    player?.onManual?.invoke()
                }
            }

            MaxStrength(settings.toyCeiling) { value -> viewModel.updateSettings { it.copy(toyCeiling = value) } }

            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            ) {
                val connected = status.toys.filter { it.state == "connected" }
                OutlinedButton(enabled = connected.isNotEmpty() && !running, onClick = { connected.forEach { toys.test(it.address) } }) {
                    Text("Test")
                }
                BigToyButton(running, enabled = player != null, onClick = { player?.onToggle?.invoke() })
                OutlinedButton(onClick = toSettings) { Text("Settings") }
            }
            if (player == null) {
                Text(
                    "The toy starts in the player: open a clip, then tap the toy button.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun SheetLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun ToyCard(toy: ToyInfo, pref: ToyPref, running: Boolean, onClick: () -> Unit) {
    val connected = toy.state == "connected"
    val name = toy.modelName.takeIf { it != Lovense.UNKNOWN.name } ?: toy.name
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = if (connected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.size(width = 168.dp, height = 104.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedToyIcon(toy.modelKey, level = if (running && connected) 1 else 0, ceiling = 2, active = connected, size = 36.dp)
                Spacer(Modifier.width(8.dp))
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(if (connected) Connected else Color(0xFF8E8E9A), CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        !pref.enabled -> "Switched off"
                        connected -> "Connected · ${pref.owner.label}"
                        toy.state == "connecting" -> "Connecting…"
                        else -> "Switch it on to connect"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            toy.battery?.takeIf { connected }?.let { battery -> Battery(battery) }
        }
    }
}

@Composable
private fun Battery(percent: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { contentDescription = "Battery $percent percent" }) {
        Box(
            Modifier
                .size(width = 28.dp, height = 12.dp)
                .border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(3.dp))
                .padding(2.dp),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(percent.coerceIn(0, 100) / 100f)
                    .background(if (percent <= LOW_BATTERY) MaterialTheme.colorScheme.error else Connected, RoundedCornerShape(1.dp)),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("$percent%", style = MaterialTheme.typography.bodySmall)
    }
}

/** What the toy has been doing for the last few seconds, and the level right now. */
@Composable
private fun LiveTrace(ui: ToySyncUi) {
    val running = ui.run == ToyRun.Running
    val now by rememberUpdatedState(if (running && ui.ceiling > 0) ui.level.toFloat() / ui.ceiling else 0f)
    val history = remember { mutableStateListOf<Float>() }
    LaunchedEffect(Unit) {
        while (true) {
            history.add(now)
            if (history.size > TRACE_SAMPLES) history.removeAt(0)
            delay(TRACE_EVERY_MS)
        }
    }
    val line = MaterialTheme.colorScheme.primary
    val guide = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                when {
                    running -> toyFollowing(ui).ifEmpty { "Running" }
                    ui.run == ToyRun.TimedOut -> "Stopped after 10 minutes"
                    ui.run == ToyRun.LinkLost -> "Toy disconnected"
                    !ui.toyConnected -> "Not connected"
                    else -> "Ready"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(if (running) "${ui.level}" else "0", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
            Text(" / ${ui.ceiling}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp))
        }
        Canvas(Modifier.fillMaxWidth().height(72.dp).padding(top = 6.dp)) {
            val dashes = PathEffect.dashPathEffect(floatArrayOf(6f, 10f))
            drawLine(guide, Offset(0f, 0f), Offset(size.width, 0f), pathEffect = dashes)
            drawLine(guide, Offset(0f, size.height), Offset(size.width, size.height), pathEffect = dashes)
            if (history.size > 1) {
                val step = size.width / (TRACE_SAMPLES - 1)
                val start = (TRACE_SAMPLES - history.size) * step
                for (i in 1 until history.size) {
                    drawLine(
                        line,
                        Offset(start + (i - 1) * step, size.height - history[i - 1] * size.height),
                        Offset(start + i * step, size.height - history[i] * size.height),
                        strokeWidth = 3.dp.toPx(),
                    )
                }
                drawCircle(line, 5.dp.toPx(), Offset(size.width, size.height - history.last() * size.height))
            }
        }
    }
}

@Composable
private fun ModeButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = (if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface)
            .copy(alpha = if (enabled) 1f else 0.38f),
        modifier = modifier.height(64.dp).semantics { if (selected) contentDescription = "$label, selected" },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, contentDescription = null)
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun MaxStrength(ceiling: Int, onChange: (Int) -> Unit) {
    // Follows the thumb while dragging and saves once it's let go.
    var dragging by remember(ceiling) { mutableFloatStateOf(ceiling.toFloat()) }
    val shown = dragging.roundToInt()
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
        Row {
            Text(
                "Max strength",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$shown of $TOY_MAX_LEVEL" + if (shown == TOY_DEFAULT_CEILING) " (half power)" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onChange(shown) },
            valueRange = 1f..TOY_MAX_LEVEL.toFloat(),
            steps = TOY_MAX_LEVEL - 2,
        )
    }
}

/** The one round button: stop while it runs, start otherwise. */
@Composable
private fun BigToyButton(running: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier
            .size(84.dp)
            .background(Stop.copy(alpha = if (enabled) 0.3f else 0.12f), CircleShape)
            .padding(6.dp)
            .clip(CircleShape)
            .background(if (enabled) Stop else MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled) {
                haptics.performHapticFeedback(if (running) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                onClick()
            }
            .semantics { contentDescription = if (running) "Stop toy" else "Start toy" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (running) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = null,
            tint = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
    }
}

/**
 * The manual pad, over the clip: a fader per function. Drag up for more, a finger per lane; lift
 * off and it stops unless Hold is on, and Loop repeats the last few seconds drawn. Every touch
 * lands here, so the clip underneath can't be swiped away by accident.
 */
@Composable
fun ManualPadOverlay(
    pad: ManualPad,
    lanes: List<PadLane>,
    ui: ToySyncUi,
    onToggle: () -> Unit,
    onClose: () -> Unit,
) {
    val running = ui.run == ToyRun.Running
    var hold by remember { mutableStateOf(pad.hold) }
    var loop by remember { mutableStateOf(pad.loop) }
    BackHandler(onBack = onClose)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xD9000000))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
            .testTag("manual-pad"),
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the clip", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text("Manual", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(ui.toyName, "preview".takeIf { !ui.toyConnected }, "max ${ui.ceiling}").joinToString(" · "),
                        color = Color(0xFFC9C9D2),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(onClick = onClose, modifier = Modifier.padding(end = 8.dp)) { Text("Follow the clip", color = Color.White) }
            }
            Row(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                lanes.take(ManualPad.LANES).forEachIndexed { index, lane ->
                    PadLaneView(pad, index, lane, primary = index == 0, modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
            Text(
                when {
                    !running -> "Stopped. Tap the round button to start again."
                    lanes.size > 1 -> "Drag up for more, one finger per lane. Lift off and it stops, unless Hold is on."
                    else -> "Drag up for more. Lift off and it stops, unless Hold is on."
                },
                color = Color(0xFFC9C9D2),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            ) {
                FilterChip(
                    selected = hold,
                    onClick = {
                        hold = !hold
                        pad.hold = hold
                    },
                    label = { Text("Hold") },
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
                BigToyButton(running, enabled = true) {
                    if (running) {
                        pad.clear()
                        loop = false
                    }
                    onToggle()
                }
                FilterChip(
                    selected = loop,
                    onClick = {
                        loop = !loop
                        pad.loop = loop
                    },
                    label = { Text("Loop") },
                    leadingIcon = { Icon(Icons.Default.Repeat, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
        }
    }
}

@Composable
private fun PadLaneView(pad: ManualPad, index: Int, lane: PadLane, primary: Boolean, modifier: Modifier) {
    val haptics = LocalHapticFeedback.current
    var level by remember { mutableFloatStateOf(0f) }
    // Held and looped levels move without a finger, so the lane is drawn from the pad each frame.
    LaunchedEffect(pad, index) {
        while (true) withFrameNanos { level = pad.level(index, SystemClock.elapsedRealtime()) }
    }
    val fill = if (primary) Color(0xFF5A1A1E) else Color(0xFF2B2B36)
    val edge = if (primary) Color(0xFFFF6E6E) else Color(0xFFC9C9D2)
    val knob = if (primary) Stop else Color(0xFFF2F2F5)
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xCC17171C))
            .semantics { contentDescription = "${lane.label}, drag up for more" }
            .pointerInput(pad, index) {
                awaitPointerEventScope {
                    var step = -1
                    while (true) {
                        val event = awaitPointerEvent()
                        // The newest finger still down in this lane sets it.
                        val held = event.changes.lastOrNull { it.pressed }
                        event.changes.forEach { it.consume() }
                        val next = held?.let { ManualPad.levelAt(it.position.y, size.height.toFloat()) }
                        pad.touch(index, next)
                        val nextStep = next?.let { (it * 10).roundToInt() } ?: -1
                        if (nextStep != step && nextStep >= 0) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        step = nextStep
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val dashes = PathEffect.dashPathEffect(floatArrayOf(6f, 10f))
            for (i in 1..3) {
                val y = size.height * i / 4f
                drawLine(Color(0x33FFFFFF), Offset(0f, y), Offset(size.width, y), pathEffect = dashes)
            }
            if (level > 0f) {
                val top = size.height - level * size.height
                drawRoundRect(fill, Offset(0f, top), Size(size.width, size.height - top), CornerRadius(0f))
                drawLine(edge, Offset(0f, top), Offset(size.width, top), strokeWidth = 3.dp.toPx())
                drawCircle(knob.copy(alpha = 0.25f), 36.dp.toPx(), Offset(size.width / 2, top))
                drawCircle(knob, 28.dp.toPx(), Offset(size.width / 2, top))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lane.label, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(lane.note, color = Color(0xFFC9C9D2), style = MaterialTheme.typography.bodySmall)
        }
        Text(
            (level * 10).roundToInt().toString(),
            color = Color.White,
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        )
    }
}

private val Stop = Color(0xFFE53935)
private const val LOW_BATTERY = 20
private const val TRACE_SAMPLES = 80
private const val TRACE_EVERY_MS = 100L
