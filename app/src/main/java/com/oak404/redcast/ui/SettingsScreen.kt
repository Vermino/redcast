package com.oak404.redcast.ui

import android.content.Intent
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import com.oak404.redcast.data.Visibility
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.rememberCoroutineScope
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
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.VideoQuality

/** The list of settings pages, or with [page] one of them. Each row says what is set now. */
@Composable
fun SettingsScreen(viewModel: MainViewModel, appLock: AppLock, page: SettingsPage? = null, extra: String? = null) {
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

    val homeScroll = rememberScrollState()
    val title = page?.title ?: extra?.let(::extraSettingsTitle) ?: "Settings"
    AppScaffold(viewModel, title, onBack = viewModel::back) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (page == SettingsPage.Interests) Modifier else Modifier.verticalScroll(
                    if (page == null && extra == null) homeScroll else rememberScrollState(),
                ))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (page) {
                null -> if (extra != null) ExtraSettingsPage(viewModel, extra) else SettingsHome(viewModel, appLock, settings, taste)
                SettingsPage.Interests -> MixSettings(viewModel)
                SettingsPage.Appearance -> {
                    Section("Theme and layout") {
                        Picker("Theme", AppTheme.entries, settings.theme, AppTheme::label) { choice ->
                            viewModel.updateSettings { it.copy(theme = choice) }
                        }
                        Choices("Feed layout", FeedLayout.entries, settings.layout, FeedLayout::label) { choice ->
                            viewModel.updateSettings { it.copy(layout = choice) }
                        }
                        if (settings.layout != FeedLayout.List) {
                            Choices("Columns", COLUMNS, settings.columns, { it.toString() }) { choice ->
                                viewModel.updateSettings { it.copy(columns = choice) }
                            }
                            Choices(
                                "Columns in landscape",
                                Settings.LANDSCAPE_COLUMNS.toList(),
                                settings.landscapeColumns,
                                { it.toString() },
                                note = "Used while the phone is on its side.",
                            ) { choice -> viewModel.updateSettings { it.copy(landscapeColumns = choice) } }
                        }
                        Picker("Open on", HomeTab.entries, viewModel.defaultTab, HomeTab::label) { choice ->
                            viewModel.updateSettings { it.copy(defaultTab = choice.name) }
                        }
                    }
                }
                SettingsPage.Playback -> {
                    Section("Video") {
                        Choices(
                            "Video quality",
                            VideoQuality.entries,
                            settings.quality,
                            VideoQuality::label,
                            note = "Auto uses HD on Wi-Fi and SD on mobile data. Chromecast always gets HD.",
                        ) { choice ->
                            viewModel.updateSettings { it.copy(quality = choice) }
                        }
                        Choices("Video size", listOf(false, true), settings.fillVideo,
                            { if (it) "Fill" else "Fit" },
                            note = "Fill crops the edges to cover your phone screen.",
                        ) { fill -> viewModel.updateSettings { it.copy(fillVideo = fill) } }
                        Toggle(
                            "Picture in picture",
                            "Leaving the app while a clip plays keeps it going in a small window",
                            settings.pictureInPicture,
                        ) { on -> viewModel.updateSettings { it.copy(pictureInPicture = on) } }
                    }
                    Section("Player controls") {
                        Picker("Auto-hide controls", Settings.TIMEOUTS, settings.hideAfterSec, ::timeoutLabel) { sec ->
                            viewModel.updateSettings { it.copy(hideAfterSec = sec) }
                        }
                        Choices("Single tap", listOf(false, true), settings.tapToPause,
                            { if (it) "Play or pause" else "Show or hide" },
                            note = "When controls are hidden, tap once to bring them back.",
                        ) { pause -> viewModel.updateSettings { it.copy(tapToPause = pause) } }
                        Toggle("Minimal controls", "Keep playback controls and More. Hide clip details.", settings.minimalControls) { on ->
                            viewModel.updateSettings { it.copy(minimalControls = on) }
                        }
                        Toggle("Hide in landscape", "Hide controls when you turn your phone sideways", settings.hideInLandscape) { on ->
                            viewModel.updateSettings { it.copy(hideInLandscape = on) }
                        }
                        Toggle("Start with controls hidden", "Applies when you open the player", settings.startHidden) { on ->
                            viewModel.updateSettings { it.copy(startHidden = on) }
                        }
                    }
                    Section("On screen") {
                        Picker("Creator", Visibility.entries, settings.creatorVisibility, Visibility::label) { value ->
                            viewModel.updateSettings { it.copy(creatorVisibility = value) }
                        }
                        Picker("Tags", Visibility.entries, settings.tagVisibility, Visibility::label) { value ->
                            viewModel.updateSettings { it.copy(tagVisibility = value) }
                        }
                        Picker("Timeline", Visibility.entries, settings.timelineVisibility, Visibility::label) { value ->
                            viewModel.updateSettings { it.copy(timelineVisibility = value) }
                        }
                    }
                }
                SettingsPage.Filters -> {
                    Section("Gallery and player") {
                        Toggle(
                            "Show promoted clips",
                            "Promoted clips help support RedGIFs and are marked in the player",
                            settings.showPromoted,
                        ) { on -> viewModel.updateSettings { it.copy(showPromoted = on) } }
                    }
                    Section("Which clips show") {
                        Toggle(
                            "Match clips to the screen",
                            "Only upright clips while the phone is upright and only wide ones while it's on its side, " +
                                "in every feed and the player. Square clips show either way. While casting, the TV counts as wide.",
                            settings.matchOrientation,
                        ) { on -> viewModel.updateSettings { it.copy(matchOrientation = on) } }
                        LengthChoices(settings.minClipSec, settings.maxClipSec) { min, max ->
                            viewModel.updateSettings { it.copy(minClipSec = min, maxClipSec = max) }
                        }
                        Toggle(
                            "With sound only",
                            "Leaves out silent clips in every feed, the player and the TV. " +
                                "Clips that don't say whether they have sound still show.",
                            settings.soundOnly,
                        ) { on -> viewModel.updateSettings { it.copy(soundOnly = on) } }
                    }
                }
                SettingsPage.Sound -> {
                    Section("Volume") {
                        Toggle(
                            "Even out loudness",
                            "Turns quiet clips up and loud ones down, so the next clip isn't a shock",
                            settings.levelAudio,
                        ) { on -> viewModel.updateSettings { it.copy(levelAudio = on) } }
                    }
                }
                SettingsPage.Privacy -> {
                    Section("App access and history") {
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
                    }
                }
                SettingsPage.Data -> {
                    Section("Backup and restore") {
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
                        Row("Check for updates", "From the releases on GitHub") { viewModel.checkForUpdates(manual = true) }
                        Toggle(
                            "Check automatically",
                            "Look for a new version when Redcast opens. You choose whether to install it.",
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
                        ApiDiagnostics()
                    }
                }
            }
        }
    }
}

/** Who is signed in, then a row per page with what it is set to. */
@Composable
private fun ColumnScope.SettingsHome(viewModel: MainViewModel, appLock: AppLock, settings: Settings, taste: com.oak404.redcast.data.Taste) {
    val context = LocalContext.current
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    val userName by viewModel.userName.collectAsStateWithLifecycle()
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

    @Composable
    fun Group(title: String, vararg pages: SettingsPage) {
        Section(title) {
            pages.forEach { page ->
                val summary = when (page) {
                    SettingsPage.Appearance -> listOf(
                        settings.theme.label,
                        if (settings.layout == FeedLayout.List) "list" else "${settings.layout.label.lowercase()}, ${settings.columns} columns",
                        "opens on ${viewModel.defaultTab.label}",
                    ).joinToString(" · ")
                    SettingsPage.Playback ->
                        "${settings.quality.label} quality · controls ${if (settings.hideAfterSec == 0) "stay visible" else "hide after ${timeoutLabel(settings.hideAfterSec)}"}"
                    SettingsPage.Privacy -> "App lock ${if (appLock.enabled) "on" else "off"} · history"
                    SettingsPage.Sound -> if (settings.levelAudio) "Loudness leveling on" else "Original volume"
                    SettingsPage.Filters -> settings.filterSummary()
                    SettingsPage.Data -> "Export or import your library and settings"
                    SettingsPage.Hidden -> hiddenSummary(taste)
                    SettingsPage.Interests -> "${settings.discovery}% discovery · " +
                        if (taste.pinnedTags.size == 1) "1 pinned tag" else "${taste.pinnedTags.size} pinned tags"
                    SettingsPage.About -> "Redcast $version"
                }
                ListItem(
                    leadingContent = { Icon(page.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(page.title) },
                    supportingContent = { Text(summary) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                    colors = rowColors,
                    modifier = Modifier.clickable { viewModel.openSettings(page) },
                )
            }
        }
    }
    Group("Watching", SettingsPage.Playback, SettingsPage.Sound)
    Group("Browsing", SettingsPage.Appearance, SettingsPage.Filters, SettingsPage.Interests, SettingsPage.Hidden)
    Group("App", SettingsPage.Privacy, SettingsPage.Data, SettingsPage.About)
    ExtraSettingsRows(viewModel)
}

private val SettingsPage.icon: ImageVector
    get() = when (this) {
        SettingsPage.Data -> Icons.Default.Storage
        SettingsPage.Filters -> Icons.Default.FilterList
        SettingsPage.Sound -> Icons.AutoMirrored.Filled.VolumeUp
        SettingsPage.Appearance -> Icons.Default.Palette
        SettingsPage.Playback -> Icons.Default.PlayCircle
        SettingsPage.Interests -> Icons.Default.Tune
        SettingsPage.Privacy -> Icons.Default.Lock
        SettingsPage.Hidden -> Icons.Default.Block
        SettingsPage.About -> Icons.Default.Info
    }

internal fun clipLengthLabel(sec: Int): String = if (sec == 0) "Any" else "${sec}s"

@Composable
internal fun LengthChoices(min: Int, max: Int, onChange: (Int, Int) -> Unit) {
    Choices("Shortest clip", Settings.MIN_CLIP_CHOICES, min, ::clipLengthLabel) { sec ->
        onChange(sec, if (max < sec) 0 else max)
    }
    Choices(
        "Longest clip",
        Settings.MAX_CLIP_CHOICES.filter { it == 0 || it >= min },
        max,
        ::clipLengthLabel,
        note = "Applies to every feed, the player and the TV. Clips with unknown length still show.",
    ) { sec -> onChange(min, sec) }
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
        modifier = Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = onChange),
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

private fun timeoutLabel(seconds: Int) = if (seconds == 0) "Never" else "$seconds seconds"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Picker(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        trailingContent = { Text(label(selected), color = MaterialTheme.colorScheme.primary) },
        colors = rowColors,
        modifier = Modifier.clickable { open = true },
    )
    if (open) ModalBottomSheet(onDismissRequest = { open = false }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
            options.forEach { value ->
                ListItem(
                    leadingContent = { RadioButton(selected = value == selected, onClick = null) },
                    headlineContent = { Text(label(value)) },
                    colors = rowColors,
                    modifier = Modifier.selectable(value == selected, role = Role.RadioButton) {
                        open = false
                        onPick(value)
                    },
                )
            }
        }
    }
}
