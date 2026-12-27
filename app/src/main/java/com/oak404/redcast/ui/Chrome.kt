package com.oak404.redcast.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.oak404.redcast.data.Feed

/**
 * The frame every browsing page sits in, so nothing moves between pages: the same top bar (search,
 * cast and account, always in that order with account last), the bottom bar, and the
 * shuffle button in the same corner wherever there is a feed to shuffle. What belongs to one page
 * goes in its own content, under the bar.
 *
 * With the screen on its side its height is the short side, so the bottom bar's places move to a
 * rail down the left, and the top bar is shorter and slides away while the page scrolls down. It
 * comes back as soon as the page is dragged the other way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(
    viewModel: MainViewModel,
    title: String,
    onBack: (() -> Unit)? = null,
    shuffle: Feed? = null,
    titleContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    val sideways = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val slideAway = TopAppBarDefaults.enterAlwaysScrollBehavior()
    // A turn starts with the top bar showing.
    LaunchedEffect(sideways) { slideAway.state.heightOffset = 0f }
    // For pages with nothing that scrolls (a message, say): dragging them still moves the top bar.
    val still = rememberScrollableState { 0f }
    // One tree whichever way the screen is held, so a turn doesn't rebuild the page and lose its place.
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (sideways) AppRail(viewModel)
        Scaffold(
            modifier = Modifier.weight(1f).then(
                if (sideways) {
                    Modifier
                        // The rail has dealt with its edge; a camera cutout may be at the other end.
                        .consumeWindowInsets(railInsets().only(WindowInsetsSides.Start))
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                        .nestedScroll(slideAway.nestedScrollConnection)
                } else {
                    Modifier
                },
            ),
            topBar = {
                AppTopBar(viewModel, title, onBack, titleContent, slideAway.takeIf { sideways }, show = { overlay = it })
            },
            bottomBar = { if (!sideways) AppBottomBar(viewModel) },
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
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .then(if (sideways) Modifier.scrollable(still, Orientation.Vertical) else Modifier),
                content = content,
            )
        }
    }
    overlay?.invoke { overlay = null }
}

/**
 * A sheet from the bottom edge, drawn over the page it belongs to rather than in a window of its
 * own. Tapping outside it, dragging its handle down or going back closes it.
 */
@Composable
fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var dragged by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val rise by animateFloatAsState(if (shown) 0f else 1f, tween(SHEET_MS), label = "sheet")
    val closeAfter = with(LocalDensity.current) { SHEET_CLOSE_DRAG.toPx() }
    BackHandler(onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f * (1f - rise)))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
            .testTag("sheet"),
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer { translationY = dragged + rise * size.height }
                // Touches on the sheet stay on the sheet.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.navigationBarsPadding()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            rememberDraggableState { dragged = (dragged + it).coerceAtLeast(0f) },
                            Orientation.Vertical,
                            onDragStopped = { if (dragged > closeAfter) onDismiss() else dragged = 0f },
                        )
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(width = 36.dp, height = 4.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content)
            }
        }
    }
}

private const val SHEET_MS = 180
private val SHEET_CLOSE_DRAG = 80.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTopBar(
    viewModel: MainViewModel,
    title: String,
    onBack: (() -> Unit)?,
    titleContent: (@Composable () -> Unit)?,
    slideAway: TopAppBarScrollBehavior?,
    show: (Overlay) -> Unit,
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
            // Anything extra comes first, because it may come and go; the three after it never move.
            HeaderExtras(viewModel, show)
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
        expandedHeight = if (slideAway == null) TopAppBarDefaults.TopAppBarExpandedHeight else SIDEWAYS_BAR_HEIGHT,
        scrollBehavior = slideAway,
    )
}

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
            AccountMenuExtras(viewModel, close = { open = false })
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
    val labels = sectionLabels(viewModel)
    NavigationBar {
        Section.entries.forEach { section ->
            NavigationBarItem(
                selected = viewModel.shownSection == section,
                onClick = { viewModel.goTo(section) },
                icon = { Icon(section.icon, contentDescription = null) },
                label = { Text(labels.getValue(section), maxLines = 1) },
            )
        }
    }
}

/** The bottom bar's places down the left side, for a screen on its side. */
@Composable
private fun AppRail(viewModel: MainViewModel) {
    val labels = sectionLabels(viewModel)
    NavigationRail(containerColor = NavigationBarDefaults.containerColor, windowInsets = railInsets()) {
        Spacer(Modifier.weight(1f))
        Section.entries.forEach { section ->
            NavigationRailItem(
                selected = viewModel.shownSection == section,
                onClick = { viewModel.goTo(section) },
                icon = { Icon(section.icon, contentDescription = null) },
                label = { Text(labels.getValue(section), maxLines = 1) },
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

/** The system bars down the rail's edge, and a camera cutout there. */
@Composable
private fun railInsets(): WindowInsets = NavigationRailDefaults.windowInsets.union(
    WindowInsets.displayCutout.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
)

/** Each place's name, the Library's with how many saved-search clips are new. */
@Composable
private fun sectionLabels(viewModel: MainViewModel): Map<Section, String> {
    val newClips by viewModel.newClips.collectAsStateWithLifecycle()
    val fresh = newClips.values.sumOf { it.count }
    return Section.entries.associateWith {
        if (it == Section.Library && fresh > 0) "${it.label} · $fresh" else it.label
    }
}

private val MainViewModel.shownSection: Section
    get() = if (searching) Section.Explore else tab.section

private val SIDEWAYS_BAR_HEIGHT = 48.dp

private val Section.icon: ImageVector
    get() = when (this) {
        Section.Feeds -> Icons.Default.Home
        Section.Explore -> Icons.Default.Explore
        Section.Library -> Icons.Default.Bookmarks
    }
