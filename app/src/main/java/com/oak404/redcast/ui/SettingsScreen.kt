package com.oak404.redcast.ui

import android.content.Intent
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.ui.graphics.vector.ImageVector
import java.io.IOException
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import android.widget.Toast
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import com.oak404.redcast.BuildConfig
import com.oak404.redcast.sync.feedbackReport
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.AppTheme
import com.oak404.redcast.data.FeedLayout
import com.oak404.redcast.data.MotionArea
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.TOY_DEFAULT_CEILING
import com.oak404.redcast.data.TOY_DEFAULT_LEAD_MS
import com.oak404.redcast.data.TOY_LEAD_STEP_MS
import com.oak404.redcast.data.TOY_MAX_LEAD_MS
import kotlin.math.roundToInt
import com.oak404.redcast.data.TOY_MAX_LEVEL
import com.oak404.redcast.data.ToyMode
import com.oak404.redcast.data.ToyResponse
import com.oak404.redcast.data.VideoQuality
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ToyLink
import com.oak404.redcast.toys.ToyPref
import com.oak404.redcast.data.TOY_CLIP_LENGTHS

/** The list of settings pages, or with [page] one of them. Each row says what is set now. */
@Composable
fun SettingsScreen(viewModel: MainViewModel, appLock: AppLock, page: SettingsPage? = null) {
    val context = LocalContext.current
    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> uri?.let(viewModel::exportTo) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importFrom)
    }
    val open: (String) -> Unit = { url ->
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    AppScaffold(viewModel, page?.title ?: "Settings", onBack = viewModel::back) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (page) {
                null -> SettingsHome(viewModel, appLock, settings, taste)
                SettingsPage.Appearance -> {
                    Section("Appearance") {
                        Choices("Theme", AppTheme.entries, settings.theme, AppTheme::label) { choice ->
                            viewModel.updateSettings { it.copy(theme = choice) }
                        }
                        Choices("Feed layout", FeedLayout.entries, settings.layout, FeedLayout::label) { choice ->
                            viewModel.updateSettings { it.copy(layout = choice) }
                        }
                        if (settings.layout != FeedLayout.List) {
                            Choices("Columns", COLUMNS, settings.columns, { it.toString() }) { choice ->
                                viewModel.updateSettings { it.copy(columns = choice) }
                            }
                        }
                        Choices("Open on", HomeTab.entries, viewModel.defaultTab, HomeTab::label) { choice ->
                            viewModel.updateSettings { it.copy(defaultTab = choice.name) }
                        }
                    }
                }
                SettingsPage.Playback -> {
                    Section("Playback") {
                        Choices(
                            "Video quality",
                            VideoQuality.entries,
                            settings.quality,
                            VideoQuality::label,
                            note = "Auto uses HD on Wi-Fi and SD on mobile data. Chromecast always gets HD.",
                        ) { choice ->
                            viewModel.updateSettings { it.copy(quality = choice) }
                        }
                        Toggle(
                            "Show promoted clips",
                            "Promoted clips help support RedGIFs and are marked in the player",
                            settings.showPromoted,
                        ) { on -> viewModel.updateSettings { it.copy(showPromoted = on) } }
                        Toggle(
                            "Match clips to the screen",
                            "In the player, only upright clips while the phone is upright and only wide ones while it's on its side",
                            settings.matchOrientation,
                        ) { on -> viewModel.updateSettings { it.copy(matchOrientation = on) } }
                        Toggle(
                            "Even out loudness",
                            "Turns quiet clips up and loud ones down, so the next clip isn't a shock",
                            settings.levelAudio,
                        ) { on -> viewModel.updateSettings { it.copy(levelAudio = on) } }
                    }
                }
                SettingsPage.Toys -> ToysSection(viewModel, settings)
                SettingsPage.Privacy -> {
                    Section("Privacy") {
                        Toggle(
                            "App lock",
                            if (appLock.available) {
                                "Fingerprint or screen lock to open, and hidden from recent apps"
                            } else {
                                "Set up a fingerprint or screen lock on this phone first"
                            },
                            appLock.enabled,
                            enabled = appLock.available,
                        ) { on -> appLock.enabled = on }
                        Row("Watch history", "Clips you've opened, newest first") { viewModel.openHistory() }
                        Row("Clear watch history", null, viewModel.library::clearHistory)
                        Row("Clear search history", null, viewModel.library::clearSearches)
                        Row("Export my data", "History, lists, searches and settings as a JSON file") {
                            export.launch("redcast-data.json")
                        }
                        Row("Import data", "Adds lists, history, searches and taste from an export. Settings come from the file.") {
                            import.launch(arrayOf("application/json", "application/octet-stream", "text/*"))
                        }
                    }
                }
                SettingsPage.Hidden -> {
                    Section("Muted words") {
                        MuteWordField(viewModel::muteWord)
                        if (taste.mutedWords.isEmpty()) {
                            Row(
                                "No muted words",
                                "Clips with a muted word in a tag or description never show up, in any feed or search",
                            )
                        }
                        taste.mutedWords.sorted().forEach { word ->
                            Hidden(word) { viewModel.unmuteWord(word) }
                        }
                    }
                    Section("Hidden") {
                        if (taste.hiddenTags.isEmpty() && taste.hiddenCreators.isEmpty() && taste.hiddenGifs.isEmpty()) {
                            Row("Nothing hidden", "Hide clips, creators or tags from their menus")
                        }
                        taste.hiddenTags.sorted().forEach { tag ->
                            Hidden("Tag: $tag") { viewModel.unhideTag(tag) }
                        }
                        taste.hiddenCreators.sorted().forEach { name ->
                            Hidden(name) { viewModel.unhideCreator(name) }
                        }
                        if (taste.hiddenGifs.isNotEmpty()) {
                            Hidden("${taste.hiddenGifs.size} hidden videos", viewModel::unhideGifs)
                        }
                    }
                }
                SettingsPage.About -> {
                    Section("About") {
                        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
                        Row("Redcast $version", "Unofficial and open source. Not affiliated with RedGIFs.")
                        if (viewModel.devUpdates) {
                            DevUpdates(viewModel)
                        } else {
                            Row("Check for updates", "From the releases on GitHub") { viewModel.checkForUpdates(manual = true) }
                        }
                        Toggle(
                            "Check automatically",
                            if (viewModel.devUpdates) "Download new dev builds when Redcast opens and install them when you leave it."
                            else "Look for a new version when Redcast opens. You choose whether to install it.",
                            settings.checkForUpdates,
                        ) { on -> viewModel.updateSettings { it.copy(checkForUpdates = on) } }
                        if (Links.SUPPORT.isNotEmpty()) {
                            Link("Support Redcast", "Help keep it going") { open(Links.SUPPORT) }
                        }
                        if (Links.SOURCE.isNotEmpty()) {
                            Link("Source code", "On GitHub") { open(Links.SOURCE) }
                        }
                        Link("Cedarbrook", "An NSFW AI sim from 404 Oak, built on Chronicle. 18+.") {
                            open(Links.CEDARBROOK)
                        }
                    }
                }
            }
        }
    }
}

/** Who is signed in, then a row per page with what it is set to. */
@Composable
private fun SettingsHome(viewModel: MainViewModel, appLock: AppLock, settings: Settings, taste: com.oak404.redcast.data.Taste) {
    val context = LocalContext.current
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    val userName by viewModel.userName.collectAsStateWithLifecycle()
    val toys by viewModel.toys.status.collectAsStateWithLifecycle()
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName

    ElevatedCard(Modifier.fillMaxWidth()) {
        ListItem(
            leadingContent = { Icon(Icons.Default.AccountCircle, contentDescription = null) },
            headlineContent = { Text(if (signedIn) userName ?: "Signed in" else "Browsing as a guest") },
            supportingContent = {
                Text(if (signedIn) "Signed in to RedGIFs" else "Sign in for For You, your likes and who you follow")
            },
            trailingContent = {
                TextButton(onClick = { if (signedIn) viewModel.signOut() else startLogin(context) }) {
                    Text(if (signedIn) "Sign out" else "Sign in")
                }
            },
            colors = rowColors,
            modifier = if (signedIn && userName != null) Modifier.clickable { userName?.let(viewModel::openCreator) } else Modifier,
        )
    }

    ElevatedCard(Modifier.fillMaxWidth()) {
        SettingsPage.entries.forEach { page ->
            val summary = when (page) {
                SettingsPage.Appearance -> listOf(
                    settings.theme.label,
                    if (settings.layout == FeedLayout.List) "list" else "${settings.layout.label.lowercase()}, ${settings.columns} columns",
                    "opens on ${viewModel.defaultTab.label}",
                ).joinToString(" · ")
                SettingsPage.Playback ->
                    "${settings.quality.label} quality · promoted clips ${if (settings.showPromoted) "shown" else "hidden"}"
                SettingsPage.Toys -> toysSummary(toys, viewModel.toys.hasToys, settings)
                SettingsPage.Privacy -> "App lock ${if (appLock.enabled) "on" else "off"} · history · export and import"
                SettingsPage.Hidden -> hiddenSummary(taste)
                SettingsPage.About -> "Redcast $version"
            }
            ListItem(
                leadingContent = { Icon(page.icon, contentDescription = null) },
                headlineContent = { Text(page.title) },
                supportingContent = { Text(summary) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                colors = rowColors,
                modifier = Modifier.clickable { viewModel.openSettings(page) },
            )
        }
    }
}

private val SettingsPage.icon: ImageVector
    get() = when (this) {
        SettingsPage.Appearance -> Icons.Default.Palette
        SettingsPage.Playback -> Icons.Default.PlayCircle
        SettingsPage.Toys -> Icons.Default.Vibration
        SettingsPage.Privacy -> Icons.Default.Lock
        SettingsPage.Hidden -> Icons.Default.Block
        SettingsPage.About -> Icons.Default.Info
    }

internal fun toysSummary(status: com.oak404.redcast.toys.ToyStatus, paired: Boolean, settings: Settings): String {
    if (!paired) return "No toy paired"
    val toy = status.toys.firstOrNull { it.state == "connected" } ?: status.toys.firstOrNull()
    val name = toy?.let { it.modelName.takeIf { model -> model != Lovense.UNKNOWN.name } ?: it.name } ?: "Toy"
    val link = if (status.connected) "connected" else "not connected"
    val follows = if (settings.toyMode == ToyMode.Off) "off in the player" else "follows ${settings.toyMode.label.lowercase()}"
    return "$name $link · $follows"
}

internal fun hiddenSummary(taste: com.oak404.redcast.data.Taste): String {
    fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"
    val parts = buildList {
        if (taste.mutedWords.isNotEmpty()) add(count(taste.mutedWords.size, "muted word"))
        if (taste.hiddenTags.isNotEmpty()) add(count(taste.hiddenTags.size, "tag"))
        if (taste.hiddenCreators.isNotEmpty()) add(count(taste.hiddenCreators.size, "creator"))
        if (taste.hiddenGifs.isNotEmpty()) add(count(taste.hiddenGifs.size, "video"))
    }
    return if (parts.isEmpty()) "Nothing muted or hidden" else parts.joinToString(" · ")
}

/**
 * Pair Lovense toys and choose what they follow in the player. With no toy
 * yet it walks through setup step by step, looking for toys by itself once
 * Bluetooth is allowed and on; each toy found shows with its icon.
 */
@Composable
private fun ToysSection(viewModel: MainViewModel, settings: Settings) {
    val context = LocalContext.current
    val toys = viewModel.toys
    val app = RedcastApp.get(context)
    val status by toys.status.collectAsStateWithLifecycle()
    val askPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        toys.refresh()
        toys.watch()
    }
    val ready = status.supported && status.permitted && status.bluetoothOn
    val setUp = status.toys.isNotEmpty()
    LaunchedEffect(Unit) {
        toys.refresh()
        toys.watch()
    }
    // Look straight away when nothing is paired: one fewer tap.
    LaunchedEffect(ready, setUp) {
        if (ready && !setUp) toys.scan()
    }

    Section("Toys") {
        if (!status.supported) {
            Row("Bluetooth LE isn't available on this phone", null)
            return@Section
        }
        if (!setUp) {
            Step(1, "Allow Bluetooth", "So Redcast can find and drive Lovense toys", done = status.permitted) {
                askPermission.launch(ToyLink.permissions())
            }
            Step(2, "Turn on Bluetooth", null, done = status.bluetoothOn) { toys.refresh() }
            Step(3, "Switch your toy on", "Close the Lovense app first, or it keeps hold of the toy", done = status.found.isNotEmpty())
            Step(4, "Tap your toy below", if (status.scanning) "Looking…" else "Not seeing it? Tap here to look again", done = false) {
                if (ready) toys.scan()
            }
        }
        status.found.forEach { found ->
            val model = Lovense.modelFor("", 0, found.name)
            ListItem(
                leadingContent = { AnimatedToyIcon(model.key, level = 0, ceiling = 1, active = true, size = 48.dp) },
                headlineContent = { Text(if (model == Lovense.UNKNOWN) found.name else model.name) },
                supportingContent = { Text("Tap to pair · ${signal(found.rssi)}") },
                trailingContent = { Icon(Icons.Default.Add, contentDescription = "Pair ${found.name}") },
                colors = rowColors,
                modifier = Modifier.clickable { toys.pick(found.address) },
            )
        }
        var editing by remember { mutableStateOf<String?>(null) }
        status.toys.forEach { toy ->
            val connected = toy.state == "connected"
            val model = Lovense.MODELS.firstOrNull { it.key == toy.modelKey } ?: Lovense.UNKNOWN
            val pref = settings.toyPrefs[toy.address] ?: ToyPref()
            val state = when (toy.state) {
                "connected" -> "Connected" + (toy.battery?.let { " · battery $it%" } ?: "")
                "connecting" -> "Connecting…"
                "lost" -> "Not connected · switch it on and it reconnects"
                else -> "Not connected"
            }
            ListItem(
                leadingContent = { AnimatedToyIcon(toy.modelKey, level = 0, ceiling = 1, active = connected, size = 48.dp) },
                headlineContent = { Text(toy.modelName.takeIf { it != Lovense.UNKNOWN.name } ?: toy.name) },
                supportingContent = {
                    Column {
                        Text(state)
                        if (status.toys.size > 1 || pref != ToyPref()) {
                            Text(toyPrefSummary(pref, settings.toyCeiling, model) + " · tap to change", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                trailingContent = {
                    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = connected, onClick = { toys.test(toy.address) }) { Text("Test") }
                        IconButton(onClick = { toys.forget(toy.address) }) {
                            Icon(Icons.Default.Close, contentDescription = "Forget ${toy.name}")
                        }
                    }
                },
                colors = rowColors,
                modifier = Modifier.clickable { editing = toy.address },
            )
            if (editing == toy.address) {
                ToyPrefDialog(
                    name = toy.modelName.takeIf { it != Lovense.UNKNOWN.name } ?: toy.name,
                    model = model,
                    pref = pref,
                    ceiling = settings.toyCeiling,
                    onSave = { saved ->
                        viewModel.updateSettings { it.copy(toyPrefs = it.toyPrefs + (toy.address to saved)) }
                        editing = null
                    },
                    onDismiss = { editing = null },
                )
            }
        }
        if (setUp && ready && status.toys.size < ToyLink.MAX_TOYS) {
            Row(if (status.scanning) "Looking for toys…" else "Add another toy", null) { toys.scan() }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        Choices(
            "Follow",
            ToyMode.entries,
            settings.toyMode,
            ToyMode::label,
            note = when (settings.toyMode) {
                ToyMode.Off -> "Off keeps the toy button out of the player. Pick Sound or Motion, then tap the toy button in the player to start."
                ToyMode.Sound -> "Plays harder with louder moments. Clips without sound follow motion."
                ToyMode.Motion -> "Follows each stroke on screen, read a few seconds before the clip plays."
            },
        ) { choice -> viewModel.updateSettings { it.copy(toyMode = choice) } }
        if (settings.toyMode != ToyMode.Off) {
            Choices(
                "Response",
                ToyResponse.entries,
                settings.toyResponse,
                ToyResponse::label,
                note = "Steady keeps a low buzz through a scene; Punchy jumps with every sound.",
            ) { choice -> viewModel.updateSettings { it.copy(toyResponse = choice) } }
            Choices(
                "Clip length",
                TOY_CLIP_LENGTHS,
                settings.toyMinClipSec,
                { if (it == 0) "Any" else "${it}s+" },
                note = "Leaves out short clips while the toy is on, so it isn't jumping from clip to clip.",
            ) { choice -> viewModel.updateSettings { it.copy(toyMinClipSec = choice) } }
            Choices("Motion from", MotionArea.entries, settings.motionArea, MotionArea::label) { choice ->
                viewModel.updateSettings { it.copy(motionArea = choice) }
            }
            Toggle(
                "Prepared tracks",
                "Some clips have a closer reading made ahead of time; they follow it instead. " +
                    "${app.prepared.size} clips so far.",
                settings.toyPrepared,
            ) { on -> viewModel.updateSettings { it.copy(toyPrepared = on) } }
        }
        if (settings.toyMode != ToyMode.Off) {
            LeadSlider(
                "Timing",
                "If the toy lands after what you see, move this up; if it comes early, down.",
                settings.toyLeadMs,
            ) { value -> viewModel.updateSettings { it.copy(toyLeadMs = value) } }
            LeadSlider(
                "Timing while casting",
                "The TV shows the picture a little late, so this usually wants to be lower.",
                settings.toyCastLeadMs,
            ) { value -> viewModel.updateSettings { it.copy(toyCastLeadMs = value) } }
        }
        if (viewModel.devUpdates) ToyDevSettings(viewModel, settings)
        CeilingSlider(settings.toyCeiling) { value -> viewModel.updateSettings { it.copy(toyCeiling = value) } }
        if (Links.LOVENSE_AFFILIATE.isNotEmpty()) {
            Link("Get a Lovense toy", "Supports Redcast at no extra cost to you") {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Links.LOVENSE_AFFILIATE)))
            }
        }
        Row(
            "Safety",
            "The toy stops when you pause, leave the player, switch apps, cast, or lose the connection, " +
                "and after 10 minutes. The toy button in the player stops it at once.",
        )
    }
}

/** One numbered setup step, ticked once done. */
@Composable
private fun Step(number: Int, title: String, summary: String?, done: Boolean, onClick: (() -> Unit)? = null) {
    ListItem(
        leadingContent = {
            Box(
                Modifier
                    .size(28.dp)
                    .background(
                        if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (done) {
                    Icon(Icons.Default.Check, "Done", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
                } else {
                    Text("$number", style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        headlineContent = { Text(title) },
        supportingContent = summary?.takeIf { !done }?.let { { Text(it) } },
        colors = rowColors,
        modifier = if (onClick != null && !done) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

private fun signal(rssi: Int): String = when {
    rssi >= -60 -> "strong signal"
    rssi >= -75 -> "good signal"
    else -> "weak signal, bring it closer"
}

/** How far ahead of the picture the toy is sent, in steps of [TOY_LEAD_STEP_MS]. */
@Composable
private fun LeadSlider(title: String, note: String, leadMs: Int, onChange: (Int) -> Unit) {
    var dragging by remember(leadMs) { mutableFloatStateOf(leadMs.toFloat()) }
    fun snapped() = (dragging / TOY_LEAD_STEP_MS).roundToInt() * TOY_LEAD_STEP_MS
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("$title: ${snapped()} ms ahead" + if (snapped() == TOY_DEFAULT_LEAD_MS) " (usual)" else "")
        Text(note, style = MaterialTheme.typography.bodySmall)
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onChange(snapped()) },
            valueRange = 0f..TOY_MAX_LEAD_MS.toFloat(),
            steps = TOY_MAX_LEAD_MS / TOY_LEAD_STEP_MS - 1,
        )
    }
}

@Composable
private fun CeilingSlider(ceiling: Int, onChange: (Int) -> Unit) {

    // Follows the thumb while dragging and saves once it's let go.
    var dragging by remember(ceiling) { mutableFloatStateOf(ceiling.toFloat()) }
    val shown = dragging.toInt()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Strongest: $shown of $TOY_MAX_LEVEL" + if (shown == TOY_DEFAULT_CEILING) " (half power)" else "")
        Text(
            "The loudest or busiest moment of a clip reaches this, and the toy is never sent more.",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onChange(dragging.toInt()) },
            valueRange = 1f..TOY_MAX_LEVEL.toFloat(),
            steps = TOY_MAX_LEVEL - 2,
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 4.dp), content = content)
        }
    }
}

private val rowColors @Composable get() = ListItemDefaults.colors(containerColor = Color.Transparent)

@Composable
private fun Row(title: String, summary: String?, onClick: (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        colors = rowColors,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
private fun Link(title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
        colors = rowColors,
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun Toggle(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = rowColors,
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}

@Composable
private fun MuteWordField(onMute: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val submit = {
        if (text.isNotBlank()) onMute(text)
        text = ""
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text("Mute a word or phrase") },
        placeholder = { Text("e.g. gay") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        trailingIcon = {
            IconButton(onClick = submit, enabled = text.isNotBlank()) {
                Icon(Icons.Default.Add, contentDescription = "Mute")
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun Hidden(label: String, onRestore: () -> Unit) {
    ListItem(
        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            IconButton(onClick = onRestore) {
                Icon(Icons.Default.Close, contentDescription = "Show $label again")
            }
        },
        colors = rowColors,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    note: String? = null,
    onPick: (T) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = option == selected,
                    onClick = { onPick(option) },
                    label = { Text(label(option), maxLines = 1) },
                )
            }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

private val COLUMNS = listOf(2, 3, 4)

/** Dev builds update from the private Forgejo repo, which needs a read-only token to see. */
@Composable
private fun DevUpdates(viewModel: MainViewModel) {
    if (BuildConfig.DEV_UPDATES_TOKEN.isNotEmpty()) {
        Row("Check for updates", "From the dev builds on Forgejo") { viewModel.checkForUpdates(manual = true) }
        return
    }
    var editing by remember { mutableStateOf(false) }
    var hasToken by remember { mutableStateOf(viewModel.library.devUpdateToken != null) }
    Row(
        "Dev updates token",
        if (hasToken) "Set. Tap to change or remove it." else "Paste a read-only Forgejo token to get dev builds",
    ) { editing = true }
    Row("Check for updates", "From the dev builds on Forgejo") { viewModel.checkForUpdates(manual = true) }
    if (editing) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Forgejo token") },
            text = {
                Column {
                    Text(
                        "On forge.404oak.com: Settings → Applications → Generate token, with read access to repositories only.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.trim() },
                        singleLine = true,
                        placeholder = { Text(if (hasToken) "Leave empty to keep the current one" else "Token") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (text.isNotEmpty()) {
                        viewModel.library.devUpdateToken = text
                        hasToken = true
                        viewModel.checkForUpdates(manual = true)
                    }
                    editing = false
                }) { Text("Save") }
            },
            dismissButton = {
                if (hasToken) {
                    TextButton(onClick = {
                        viewModel.library.devUpdateToken = null
                        hasToken = false
                        editing = false
                    }) { Text("Remove") }
                }
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            },
        )
    }
}

/** Dev builds: the player's test overlay, and the feedback taken with it. */
@Composable
private fun ToyDevSettings(viewModel: MainViewModel, settings: Settings) {
    val context = LocalContext.current
    val feedback = RedcastApp.get(context).toyFeedback
    val entries by feedback.entries.collectAsStateWithLifecycle()
    val trainedStore = RedcastApp.get(context).trained
    val trained by trainedStore.tracks.collectAsStateWithLifecycle()
    val unsent = trained.values.filter { it.unsent }
    var confirmClear by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val issues = RedcastApp.get(context).feedbackIssues
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    Toggle(
        "Dev overlay",
        "Over the player: the clip's track and where you are in it, what it should feel like, notes, and train mode to press out how it should feel.",
        settings.toyDev,
    ) { on -> viewModel.updateSettings { it.copy(toyDev = on) } }
    val summary = buildList {
        if (entries.isNotEmpty()) add("${entries.size} notes from ${entries.map { it.gifId }.distinct().size} clips")
        if (unsent.isNotEmpty()) add("${unsent.size} trained clips")
    }.joinToString(", ")
    val nothing = entries.isEmpty() && unsent.isEmpty()
    if (issues.available) {
        Row(
            if (sending) "Sending…" else "Send toy feedback to Forgejo",
            if (nothing) "Nothing new. Train a clip or add a note in the dev overlay."
            else "$summary. Files them as an issue on the Redcast repo, then clears them here.",
        ) {
            if (nothing || sending) return@Row
            sending = true
            val batch = entries
            val trainedBatch = unsent
            scope.launch {
                try {
                    val issue = issues.file(batch, version, trainedBatch)
                    // Only what was sent: notes taken while it was sending stay.
                    feedback.removeFirst(batch.size)
                    // Tracks stay, so the toy keeps following them; they go again only once changed.
                    trainedStore.markSent(trainedBatch)
                    Toast.makeText(context, "Filed as issue #${issue.number}", Toast.LENGTH_LONG).show()
                } catch (e: IOException) {
                    Toast.makeText(context, e.message ?: "Couldn't file the issue", Toast.LENGTH_LONG).show()
                } finally {
                    sending = false
                }
            }
        }
    }
    Row(
        "Share toy feedback as text",
        if (entries.isEmpty()) "Nothing yet. Tap the buttons in the dev overlay while a clip plays."
        else "$summary, to paste anywhere.",
    ) {
        if (entries.isEmpty()) return@Row
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Redcast toy feedback")
            .putExtra(Intent.EXTRA_TEXT, feedbackReport(entries, version))
        context.startActivity(Intent.createChooser(send, "Share toy feedback"))
    }
    if (entries.isNotEmpty() || trained.isNotEmpty()) {
        Row("Clear toy feedback", "Notes and trained clips, once they're shared") { confirmClear = true }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear toy feedback?") },
            text = { Text("Notes and all ${trained.size} trained clips go, and the toy stops following your tracks. Send them first.") },
            confirmButton = {
                TextButton(onClick = {
                    feedback.clear()
                    trainedStore.clear()
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
