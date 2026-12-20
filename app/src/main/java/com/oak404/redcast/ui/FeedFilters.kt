package com.oak404.redcast.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.Settings
import java.text.DateFormat
import java.util.Date

internal fun Settings.lengthSummary(): String = when {
    minClipSec == 0 && maxClipSec == 0 -> "Any length"
    minClipSec == 0 -> "Up to ${maxClipSec}s"
    maxClipSec == 0 -> "${minClipSec}s+"
    minClipSec == maxClipSec -> "${minClipSec}s"
    else -> "${minClipSec}–${maxClipSec}s"
}

internal fun Settings.filterSummary() = listOfNotNull(
    lengthSummary(),
    "Match screen".takeIf { matchOrientation },
    "Sound only".takeIf { soundOnly },
).joinToString(" · ")

@Composable
internal fun FeedFilters(viewModel: MainViewModel, settings: Settings, editLength: () -> Unit) {
    val bounded = settings.minClipSec > 0 || settings.maxClipSec > 0
    ActionRow {
        ActionChip(Icons.Default.Timer, settings.lengthSummary(), bounded, editLength)
        ActionChip(Icons.Default.ScreenRotation, "Match screen", settings.matchOrientation) {
            viewModel.updateSettings { it.copy(matchOrientation = !it.matchOrientation) }
        }
        ActionChip(Icons.AutoMirrored.Filled.VolumeUp, "Sound only", settings.soundOnly) {
            viewModel.updateSettings { it.copy(soundOnly = !it.soundOnly) }
        }
        if (bounded || settings.matchOrientation || settings.soundOnly) {
            TextButton(onClick = {
                viewModel.updateSettings {
                    it.copy(minClipSec = 0, maxClipSec = 0, matchOrientation = false, soundOnly = false)
                }
            }) { Text("Clear filters") }
        }
    }
}

/** Apply once so trying out bounds can't start a new page load with every tap. */
@Composable
internal fun LengthDialog(settings: Settings, dismiss: () -> Unit, apply: (Int, Int) -> Unit) {
    var min by rememberSaveable { mutableIntStateOf(settings.minClipSec) }
    var max by rememberSaveable { mutableIntStateOf(settings.maxClipSec) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Clip length") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LengthChoices(min, max) { lower, upper ->
                    min = lower
                    max = upper
                }
            }
        },
        confirmButton = { Button(onClick = { apply(min, max) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun feedWaitMessage(viewModel: MainViewModel, feed: Feed): String? {
    val waiting by remember(feed, viewModel) { viewModel.waitingFor(feed) }
        .collectAsStateWithLifecycle(initialValue = null)
    return waiting?.let {
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(it.resumesAtMs))
        "Waiting on RedGIFs until $time"
    }
}
