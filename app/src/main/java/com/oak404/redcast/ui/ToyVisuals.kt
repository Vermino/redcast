package com.oak404.redcast.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.oak404.redcast.R
import com.oak404.redcast.sync.SyncSource
import com.oak404.redcast.sync.ToySyncUi
import com.oak404.redcast.toys.ToyRun
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Each Lovense model's icon, by its key in [com.oak404.redcast.toys.Lovense.MODELS]. Art from Chronicle. */
@DrawableRes
fun toyIcon(key: String?): Int? = when (key) {
    "ambi" -> R.drawable.toy_ambi
    "calor" -> R.drawable.toy_calor
    "diamo" -> R.drawable.toy_diamo
    "dolce" -> R.drawable.toy_dolce
    "domi-2" -> R.drawable.toy_domi_2
    "edge-2" -> R.drawable.toy_edge_2
    "exomoon" -> R.drawable.toy_exomoon
    "ferri" -> R.drawable.toy_ferri
    "fizz" -> R.drawable.toy_fizz
    "flexer" -> R.drawable.toy_flexer
    "gemini" -> R.drawable.toy_gemini
    "gravity" -> R.drawable.toy_gravity
    "gush-2" -> R.drawable.toy_gush_2
    "hush-2" -> R.drawable.toy_hush_2
    "hyphy" -> R.drawable.toy_hyphy
    "lapis" -> R.drawable.toy_lapis
    "lush-2" -> R.drawable.toy_lush_2
    "lush-3" -> R.drawable.toy_lush_3
    "lush-4" -> R.drawable.toy_lush_4
    "lush-anal" -> R.drawable.toy_lush_anal
    "lush-mini" -> R.drawable.toy_lush_mini
    "max-2" -> R.drawable.toy_max_2
    "mini-sex-machine" -> R.drawable.toy_mini_sex_machine
    "mission-2" -> R.drawable.toy_mission_2
    "nora" -> R.drawable.toy_nora
    "osci-3", "osci" -> R.drawable.toy_osci_3
    "ridge" -> R.drawable.toy_ridge
    "sex-machine" -> R.drawable.toy_sex_machine
    "solace" -> R.drawable.toy_solace
    "solace-pro" -> R.drawable.toy_solace_pro
    "spinel" -> R.drawable.toy_spinel
    "tenera-2" -> R.drawable.toy_tenera_2
    "velvo" -> R.drawable.toy_velvo
    "vulse" -> R.drawable.toy_vulse
    else -> null
}

private val Greyscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/**
 * A toy's icon that moves with it: at [level] of [ceiling] it buzzes (a
 * quick shake, faster and wider the harder it plays) with ripples spreading
 * from it; at 0 it rests. When not [active] (no toy, or not running) it
 * greys out and settles.
 */
@Composable
fun AnimatedToyIcon(key: String?, level: Int, ceiling: Int, active: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val target = if (active && ceiling > 0) (level.toFloat() / ceiling).coerceIn(0f, 1f) else 0f
    // Eases between levels so a jump from 2 to 9 swells instead of snapping.
    val intensity by animateFloatAsState(target, tween(180), label = "toy intensity")
    val colour by animateFloatAsState(if (active) 1f else 0f, tween(400), label = "toy colour")
    val current by rememberUpdatedState(intensity)
    var shake by remember { mutableFloatStateOf(0f) }
    var ripple by remember { mutableFloatStateOf(0f) }
    // Only while it has something to do: a resting icon shouldn't redraw every frame.
    val moving = target > 0f
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                // 6 to 22 shakes a second, and a ripple every 1.2 s down to 0.45 s.
                shake = (shake + dt * (6f + 16f * current)) % 1f
                if (current > 0.02f) ripple = (ripple + dt * (0.8f + 1.4f * current)) % 1f
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (intensity > 0.02f) {
            Canvas(Modifier.fillMaxSize()) {
                val base = this.size.minDimension / 2
                for (i in 0 until 2) {
                    val phase = (ripple + i * 0.5f) % 1f
                    drawCircle(
                        color = accent.copy(alpha = (1f - phase) * 0.55f * intensity),
                        radius = base * (0.55f + 0.6f * phase),
                        style = Stroke(width = 2.dp.toPx() + 2.dp.toPx() * intensity),
                    )
                }
            }
        }
        val wobble = sin(shake * 2 * PI).toFloat()
        val icon = toyIcon(key)
        val iconModifier = Modifier
            .size(size * 0.78f)
            .graphicsLayer {
                rotationZ = wobble * 9f * intensity
                translationX = wobble * 2.dp.toPx() * intensity
                val pulse = 1f + 0.08f * intensity * abs(sin(shake * PI).toFloat())
                scaleX = pulse
                scaleY = pulse
                alpha = 0.55f + 0.45f * colour
            }
        if (icon != null) {
            Image(
                painterResource(icon),
                contentDescription = null,
                colorFilter = if (colour < 0.5f) Greyscale else null,
                modifier = iconModifier,
            )
        } else {
            Icon(
                Icons.Default.Vibration,
                contentDescription = null,
                tint = if (colour < 0.5f) Color.Gray else accent,
                modifier = iconModifier,
            )
        }
    }
}

/**
 * The toy's control in the player, kept small: one round bubble with the
 * toy's animated icon that is itself the on/off button, red with a level
 * ring while it runs. A short line beside it says what it follows while
 * running, and why it stopped when it did. With no toy paired, the bubble
 * opens setup instead.
 */
@Composable
fun ToyControl(
    ui: ToySyncUi,
    onToggle: () -> Unit,
    onSetup: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = BUBBLE,
    showNote: Boolean = true,
) {
    val running = ui.run == ToyRun.Running
    val paired = ui.toyName != null
    val haptics = LocalHapticFeedback.current
    val note = toyNote(ui).takeIf { showNote }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        if (pressed) 0.88f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "toy press",
    )
    val ring by animateColorAsState(
        if (running) Color(0xFFE53935) else Color(0x66FFFFFF),
        tween(250),
        label = "toy ring",
    )
    val fill by animateColorAsState(
        if (running) Color(0xCC5A0F12) else Color(0x99000000),
        tween(250),
        label = "toy fill",
    )
    val shownLevel by animateFloatAsState(
        if (running && ui.ceiling > 0) ui.level.toFloat() / ui.ceiling else 0f,
        tween(120),
        label = "toy level",
    )

    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(size)
                .scale(press)
                .background(fill, CircleShape)
                .border(3.dp, ring, CircleShape)
                .clickable(interactionSource = interaction, indication = null) {
                    if (!paired && !running) {
                        onSetup()
                    } else {
                        haptics.performHapticFeedback(if (running) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                        onToggle()
                    }
                }
                .semantics {
                    contentDescription = when {
                        running -> "Stop toy"
                        paired -> "Start toy"
                        else -> "Set up a toy"
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // How hard it plays, as a ring that fills clockwise.
            if (running) {
                Canvas(Modifier.fillMaxSize().padding(5.dp)) {
                    drawArc(
                        color = Color(0xFFFF6E6E),
                        startAngle = -90f,
                        sweepAngle = 360f * shownLevel,
                        useCenter = false,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            AnimatedToyIcon(ui.toyKey, ui.level, ui.ceiling, active = running, size = size - 10.dp)
            // A small badge says what a tap does.
            AnimatedContent(
                targetState = when {
                    running -> Icons.Default.Stop
                    paired -> Icons.Default.PlayArrow
                    else -> Icons.Default.Add
                },
                transitionSpec = {
                    (scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn()) togetherWith
                        (scaleOut() + fadeOut())
                },
                modifier = Modifier.align(Alignment.BottomEnd),
                label = "toy badge",
            ) { badge ->
                Icon(
                    badge,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .size(22.dp)
                        .background(if (running) Color(0xFFE53935) else MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(3.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = note != null,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally(),
        ) {
            Text(
                note.orEmpty(),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(max = 180.dp)
                    .background(Color(0x99000000), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

private val BUBBLE = 64.dp

/** What the toy follows right now, in a word or two. */
fun toyFollowing(ui: ToySyncUi): String = when {
    ui.source == SyncSource.Manual -> "Manual"
    ui.reading -> "Reading motion"
    ui.failed -> "Can't read motion"
    ui.source == SyncSource.Finger -> "Training"
    ui.source == SyncSource.Trained -> "Your track"
    ui.source == SyncSource.Sound -> "Sound"
    ui.source == SyncSource.Prepared -> "Prepared" + (ui.bpm?.let { " · $it/min" } ?: "")
    ui.source == SyncSource.Motion -> "Motion" + (ui.bpm?.let { " · $it/min" } ?: "")
    ui.source == SyncSource.MotionNoSound -> "No sound · motion" + (ui.bpm?.let { " · $it/min" } ?: "")
    else -> ""
}

/** The line that goes with the toy: what it follows while running, or why it isn't. Null when there's nothing to say. */
fun toyNote(ui: ToySyncUi): String? = when {
    ui.run == ToyRun.Running -> listOf(toyFollowing(ui), "${ui.level}/${ui.ceiling}", "preview".takeIf { !ui.toyConnected })
        .filterNot { it.isNullOrEmpty() }.joinToString(" · ")
    ui.toyName == null -> "Set up a toy"
    ui.run == ToyRun.TimedOut -> "Stopped after 10 min"
    ui.run == ToyRun.LinkLost -> "Toy disconnected"
    !ui.toyConnected -> "Not connected"
    else -> null
}

/**
 * The toy's status in the player's top bar, on the far side from Cast: what it follows and how
 * hard while it runs, or why it stopped. A tap opens the toy sheet. Nothing while it just waits.
 */
@Composable
fun ToyChip(ui: ToySyncUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val running = ui.run == ToyRun.Running
    val note = toyNote(ui)?.takeIf { running || ui.run == ToyRun.TimedOut || ui.run == ToyRun.LinkLost } ?: return
    Row(
        modifier
            .background(Color(0x99000000), RoundedCornerShape(18.dp))
            .border(1.dp, if (running) Color(0xFFE53935) else Color(0x66FFFFFF), RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClickLabel = "Open toy controls", onClick = onClick)
            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Vibration,
            contentDescription = null,
            tint = if (running) Color(0xFFFF8A8C) else Color.White,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(6.dp))
        Text(note, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Co-play: the partner's own stop. It stops and restarts only the toys set to Partner; the main
 * toy button still stops everything.
 */
@Composable
fun PartnerControl(stopped: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(Color(0x99000000), RoundedCornerShape(20.dp))
            .clickable(onClick = onToggle)
            .padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (stopped) Icons.Default.PlayArrow else Icons.Default.Stop,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(6.dp))
        Text(if (stopped) "Partner stopped · resume" else "Stop partner", color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}
