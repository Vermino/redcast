package com.oak404.redcast.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.data.MixPlan
import kotlin.math.roundToInt

@Composable
internal fun MixSettings(vm: MainViewModel) {
    val taste by vm.library.taste.collectAsStateWithLifecycle()
    val settings by vm.library.settings.collectAsStateWithLifecycle()
    var creators by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val manual = if (creators) taste.creatorWeights else taste.tagWeights
    val scores = if (creators) taste.creatorScores else taste.tagScores
    val entries = remember(taste, creators, query) {
        val pins = if (creators) emptyList() else taste.pinnedTags
        (pins + scores.keys.sortedByDescending { scores.getValue(it) } + manual.keys)
            .distinct().filter { it.contains(query.trim(), ignoreCase = true) }
            .filterNot { if (creators) it in taste.hiddenCreators else it in taste.hiddenTags || taste.mutes(it) }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Discovery", style = MaterialTheme.typography.titleMedium)
            Text("Choose how often to try less familiar clips. Available clips and your filters affect the balance.",
                style = MaterialTheme.typography.bodyMedium)
            var value by remember(settings.discovery) { mutableFloatStateOf(settings.discovery.toFloat()) }
            Slider(
                value = value, onValueChange = { value = it }, valueRange = 0f..100f, steps = 19,
                onValueChangeFinished = { vm.setDiscovery(value.roundToInt()) },
                modifier = Modifier.semantics { contentDescription = "Discovery percentage" },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Familiar")
                Text("${value.roundToInt()}% new")
                Text("Discover")
            }
        }
        item {
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text("Recent interests", style = MaterialTheme.typography.titleMedium)
            val active = MixPlan().recent(taste, System.currentTimeMillis() / 1000)
            val recent = active.flatMap { it.topic.tags }.distinct()
                .filterNot { it in taste.hiddenTags || taste.mutes(it) || taste.tagWeights[it] == 0.0 }.take(6)
            val recentCreators = active.map { it.topic.creator }.distinct().filterNot { it.isBlank() || taste.creatorWeights[it] == 0.0 }
            val labels = (recent + recentCreators.map { "@$it" }).take(8)
            Text(if (labels.isEmpty()) "No recent interests yet" else labels.joinToString(" · "))
            TextButton(enabled = active.isNotEmpty(), onClick = { confirm = true }) { Text("Reset recent recommendations") }
            HorizontalDivider()
        }
        item {
            Text("Learned interests", style = MaterialTheme.typography.titleMedium)
            Text(
                "Raise a weight to see more of that interest. Pin a tag to keep it in your mix. Removing an interest keeps your saved clips.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!creators, onClick = { creators = false; query = "" }, label = { Text("Tags") })
                FilterChip(creators, onClick = { creators = true; query = "" }, label = { Text("Creators") })
            }
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Find an interest") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        if (entries.isEmpty()) item {
            Text(if (query.isBlank()) "Like, finish or save a clip to teach My Mix." else "No matching interests")
        }
        items(entries, key = { "$creators-$it" }) { name ->
            val removed = manual[name] == 0.0
            val pinned = !creators && name in taste.pinnedTags
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!creators && !removed) IconButton(onClick = { vm.togglePinned(name) }) {
                            Icon(Icons.Default.PushPin, if (pinned) "Unpin $name" else "Pin $name",
                                tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (removed) {
                        TextButton(onClick = { vm.adjustInterest(name, creators, null) }) { Text("Restore interest") }
                    } else {
                        val current = scores[name] ?: 0.0
                        if (current < 0) Text("Shown less often from your feedback. Raise the slider to bring it back.",
                            style = MaterialTheme.typography.bodySmall)
                        var value by remember(current) { mutableFloatStateOf(current.toFloat().coerceIn(0f, 50f)) }
                        Slider(value = value, onValueChange = { value = it }, valueRange = 0f..50f,
                            onValueChangeFinished = { vm.adjustInterest(name, creators, value.roundToInt().toDouble()) },
                            modifier = Modifier.semantics { contentDescription = "Weight for $name" })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val weight = if (current < 0 && value == 0f) current.roundToInt() else value.roundToInt()
                            Text(if (pinned && weight == 0) "Pinned" else "Weight $weight", modifier = Modifier.weight(1f))
                            if (name in manual) TextButton(onClick = { vm.adjustInterest(name, creators, null) }) { Text("Auto") }
                            TextButton(onClick = { vm.adjustInterest(name, creators, 0.0) }) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Reset recent recommendations?") },
        text = { Text("Clears recent boosts and refreshes My Mix. Your likes, lists, weights, pins, watch history, and hidden or muted items stay as they are.") },
        confirmButton = { TextButton(onClick = { vm.resetRecent(); confirm = false }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
