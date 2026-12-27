package com.oak404.redcast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.RedcastApp
import java.text.DateFormat
import java.util.Date

/**
 * Requests made this session, per endpoint, and every time RedGIFs said to slow down. Folded
 * away in Settings until tapped, for finding out where a rate limit comes from.
 */
@Composable
fun ApiDiagnostics() {
    val app = RedcastApp.get(LocalContext.current)
    val stats by app.apiStats.snapshot.collectAsStateWithLifecycle()
    val coolingOffUntil by app.api.coolingOffUntil.collectAsStateWithLifecycle()
    val time = DateFormat.getTimeInstance(DateFormat.MEDIUM)
    var open by rememberSaveable { mutableStateOf(false) }

    ListItem(
        headlineContent = { Text("Requests this session") },
        supportingContent = {
            val waiting = coolingOffUntil?.let { " Waiting until ${time.format(Date(it))}." }.orEmpty()
            Text("${stats.total} sent, ${stats.rateLimitCount} limited by RedGIFs.$waiting Tap for details.")
        },
        modifier = Modifier.clickable { open = !open },
    )
    if (!open) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        stats.counts.entries.sortedByDescending { it.value }.forEach { (endpoint, count) ->
            Line("${endpoint.host}${endpoint.path}", count.toString())
        }
        if (stats.rateLimits.isNotEmpty()) {
            Text("Limited (429)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            stats.rateLimits.asReversed().forEach { limit ->
                Line(
                    "${time.format(Date(limit.atMs))} ${limit.endpoint.host}${limit.endpoint.path}",
                    "wait ${limit.retryAfter?.let { "${it}s" } ?: "not given"}",
                )
            }
        }
        TextButton(onClick = app.apiStats::reset) { Text("Start counting again") }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
