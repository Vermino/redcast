package com.oak404.redcast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ToyMix
import com.oak404.redcast.toys.ToyOwner
import com.oak404.redcast.toys.ToyPref
import com.oak404.redcast.toys.ToyRole

/** One line about how a toy plays, for its row in Settings. */
fun toyPrefSummary(pref: ToyPref, ceiling: Int, model: Lovense.Model): String = buildList {
    if (!pref.enabled) return "Off: it stays still while the others play"
    add(pref.role.label)
    if (pref.max != null && pref.max < ceiling) add("up to ${pref.max}")
    if (pref.owner == ToyOwner.Partner) add("partner's")
    if (pref.split && model.motors.size > 1) add("motors split")
}.joinToString(" · ")

/**
 * How one toy plays: on or off, its own strength, which part of the clip it follows, whose it is,
 * and whether a toy with several motors gives each its own part.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToyPrefDialog(
    name: String,
    model: Lovense.Model,
    pref: ToyPref,
    ceiling: Int,
    onSave: (ToyPref) -> Unit,
    onDismiss: () -> Unit,
) {
    var edit by remember { mutableStateOf(pref) }
    var strength by remember { mutableFloatStateOf((pref.max ?: ceiling).coerceAtMost(ceiling).toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { edit = edit.copy(enabled = !edit.enabled) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Plays along", Modifier.weight(1f))
                    Switch(checked = edit.enabled, onCheckedChange = null)
                }
                if (!edit.enabled) return@Column

                val shown = strength.toInt()
                Text(
                    "Strongest: $shown of $ceiling" + if (shown >= ceiling) " (same as overall)" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (ceiling > 1) {
                    Slider(
                        value = strength,
                        onValueChange = { strength = it },
                        valueRange = 1f..ceiling.toFloat(),
                        steps = (ceiling - 2).coerceAtLeast(0),
                    )
                }

                Text("Follows", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToyRole.entries.forEach { role ->
                        FilterChip(selected = edit.role == role, onClick = { edit = edit.copy(role = role) }, label = { Text(role.label) })
                    }
                }
                Text(edit.role.summary, style = MaterialTheme.typography.bodySmall)

                Text("Whose", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToyOwner.entries.forEach { owner ->
                        FilterChip(selected = edit.owner == owner, onClick = { edit = edit.copy(owner = owner) }, label = { Text(owner.label) })
                    }
                }
                Text(
                    if (edit.owner == ToyOwner.Partner) "The player gets a Partner button that stops and restarts just this person's toys."
                    else "Stops with the main toy button.",
                    style = MaterialTheme.typography.bodySmall,
                )

                if (model.motors.size > 1) {
                    Row(
                        Modifier.fillMaxWidth().clickable { edit = edit.copy(split = !edit.split) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Split its motors")
                            Text(
                                ToyMix.motorRoles(model, edit.copy(split = true), ToyRole.Rhythm)
                                    .zip(model.motors)
                                    .joinToString(", ") { (role, motor) -> "${motor.motion} follows ${role.label.lowercase()}" },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(checked = edit.split, onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val max = strength.toInt().takeIf { it < ceiling }
                onSave(edit.copy(max = max))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
