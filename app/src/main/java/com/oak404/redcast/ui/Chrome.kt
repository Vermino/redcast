package com.oak404.redcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.data.Feed

/**
 * The frame every browsing page sits in, so nothing moves between pages: the same top bar (toy,
 * search, cast and account, always in that order with account last), the bottom bar, and the
 * shuffle button in the same corner wherever there is a feed to shuffle. What belongs to one page
 * goes in its own content, under the bar.
 */
@Composable
fun AppScaffold(
    viewModel: MainViewModel,
    title: String,
    onBack: (() -> Unit)? = null,
    shuffle: Feed? = null,
    titleContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = { AppTopBar(viewModel, title, onBack, titleContent) },
        bottomBar = { AppBottomBar(viewModel) },
        floatingActionButton = {
            if (shuffle != null) {
                FloatingActionButton(
                    onClick = { viewModel.shufflePlay(shuffle) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Default.Shuffle, contentDescription = "Shuffle this feed")
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize(), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTopBar(
    viewModel: MainViewModel,
    title: String,
    onBack: (() -> Unit)?,
    titleContent: (@Composable () -> Unit)?,
) {
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    TopAppBar(
        title = { titleContent?.invoke() ?: Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            }
        },
        actions = {
            // The toy comes first because it comes and goes; the three after it never move.
            ToyHeaderButton(viewModel)
            IconButton(onClick = { viewModel.openSearch(viewModel.draft) }) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = "Search",
                    tint = if (viewModel.searching) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                )
            }
            CastButton(viewModel)
            AccountMenu(viewModel, signedIn)
        },
    )
}

/** Shown once a toy is paired: a dot says whether it's connected, and a tap opens the toy sheet. */
@Composable
private fun ToyHeaderButton(viewModel: MainViewModel) {
    val toys = viewModel.toys
    val status by toys.status.collectAsStateWithLifecycle()
    val paired = remember(status) { toys.hasToys }
    var open by remember { mutableStateOf(false) }
    // A remembered toy isn't in the status until it's been looked for.
    LaunchedEffect(paired) {
        if (paired) {
            toys.refresh()
            toys.watch()
        }
    }
    if (!paired) return
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Default.Vibration,
                contentDescription = if (status.connected) "Toy, connected" else "Toy, not connected",
            )
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 8.dp)
                .size(9.dp)
                .background(if (status.connected) Connected else Color(0xFF8E8E9A), CircleShape),
        )
    }
    if (open) ToySheet(viewModel, player = null, onDismiss = { open = false })
}

val Connected = Color(0xFF4ADE80)

@Composable
private fun AccountMenu(viewModel: MainViewModel, signedIn: Boolean) {
    val context = LocalContext.current
    val userName by viewModel.userName.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }

    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Default.AccountCircle,
                contentDescription = "Account",
                tint = if (signedIn) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (signedIn) {
                DropdownMenuItem(
                    text = { Text(userName?.let { "My profile ($it)" } ?: "Signed in") },
                    enabled = userName != null,
                    onClick = {
                        open = false
                        userName?.let(viewModel::openCreator)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Toys") },
                onClick = {
                    open = false
                    viewModel.openSettings(SettingsPage.Toys)
                },
            )
            DropdownMenuItem(
                text = { Text("Settings") },
                onClick = {
                    open = false
                    viewModel.openSettings()
                },
            )
            DropdownMenuItem(
                text = { Text(if (signedIn) "Sign out" else "Sign in") },
                onClick = {
                    open = false
                    if (signedIn) viewModel.signOut() else startLogin(context)
                },
            )
        }
    }
}

@Composable
private fun AppBottomBar(viewModel: MainViewModel) {
    val newClips by viewModel.newClips.collectAsStateWithLifecycle()
    val fresh = newClips.values.sumOf { it.count }
    NavigationBar {
        Section.entries.forEach { section ->
            val label = if (section == Section.Library && fresh > 0) "${section.label} · $fresh" else section.label
            NavigationBarItem(
                selected = (if (viewModel.searching) Section.Explore else viewModel.tab.section) == section,
                onClick = { viewModel.goTo(section) },
                icon = { Icon(section.icon, contentDescription = null) },
                label = { Text(label, maxLines = 1) },
            )
        }
    }
}

private val Section.icon: ImageVector
    get() = when (this) {
        Section.Feeds -> Icons.Default.Home
        Section.Explore -> Icons.Default.Explore
        Section.Library -> Icons.Default.Bookmarks
    }
