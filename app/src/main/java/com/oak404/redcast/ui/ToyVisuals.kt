package com.oak404.redcast.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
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
    LaunchedEffect(Unit) {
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
 * The toy's control in the player: its animated icon, what it follows and
 * how hard, and a big round button that turns it on or off in one tap, red
 * and larger while it runs so it's easy to hit without looking.
 */
@Composable
fun ToyControl(ui: ToySyncUi, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val running = ui.run == ToyRun.Running
    val haptics = LocalHapticFeedback.current
    val following = when {
        ui.reading -> "Reading motion…"
        ui.failed -> "Couldn't read this clip's motion"
        ui.source == SyncSource.Sound -> "Following sound"
        ui.source == SyncSource.Motion -> "Following motion" + (ui.bpm?.let { ", $it a minute" } ?: "")
        ui.source == SyncSource.MotionNoSound -> "No sound, following motion" + (ui.bpm?.let { ", $it a minute" } ?: "")
        else -> ""
    }
    val status = when {
        running -> following
        ui.run == ToyRun.StoppedByYou -> "Stopped"
        ui.run == ToyRun.TimedOut -> "Stopped after 10 minutes"
        ui.run == ToyRun.LinkLost -> "Toy disconnected"
        !ui.toyConnected -> if (ui.toyName != null) "Not connected" else "No toy paired"
        else -> "Ready"
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        if (pressed) 0.9f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "toy button press",
    )
    val buttonColour by animateColorAsState(
        if (running) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary,
        tween(250),
        label = "toy button colour",
    )
    val buttonSize by animateFloatAsState(
        if (running) 76f else 56f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "toy button size",
    )

    Row(
        modifier
            .widthIn(max = 320.dp)
            .background(Color(0xA6000000), RoundedCornerShape(40.dp))
            .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedToyIcon(ui.toyKey, ui.level, ui.ceiling, active = running, size = 60.dp)
        Column(Modifier.weight(1f, fill = false).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                ui.toyName ?: "Toy",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                status + if (running && !ui.toyConnected) " · preview" else "",
                color = Color(0xCCFFFFFF),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (running) {
                val shown by animateFloatAsState(
                    if (ui.ceiling > 0) ui.level.toFloat() / ui.ceiling else 0f,
                    tween(120),
                    label = "toy meter",
                )
                LinearProgressIndicator(
                    progress = { shown },
                    color = Color(0xFFFF5A5F),
                    trackColor = Color(0x33FFFFFF),
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
            }
        }
        Spacer(Modifier.size(4.dp))
        FilledIconButton(
            onClick = {
                haptics.performHapticFeedback(if (running) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                onToggle()
            },
            interactionSource = interaction,
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = buttonColour, contentColor = Color.White),
            modifier = Modifier
                .size(buttonSize.dp)
                .scale(press)
                .semantics { contentDescription = if (running) "Stop toy" else "Start toy" },
        ) {
            AnimatedContent(
                running,
                transitionSpec = {
                    (scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn()) togetherWith
                        (scaleOut() + fadeOut())
                },
                label = "toy button icon",
            ) { on ->
                Icon(
                    if (on) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(if (on) 40.dp else 32.dp),
                )
            }
        }
    }
}
