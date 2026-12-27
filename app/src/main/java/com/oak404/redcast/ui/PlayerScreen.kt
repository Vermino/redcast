package com.oak404.redcast.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideIn
import androidx.compose.animation.slideOut
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import android.content.res.Configuration
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Tune
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.material.icons.filled.ContentCopy
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowColumn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoAwesomeMotion
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SwipeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Snackbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.oak404.redcast.PreloadPolicy
import com.oak404.redcast.R
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.watchBuffer
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(viewModel: MainViewModel, feed: Feed, startIndex: Int) {
    val context = LocalContext.current
    val cast = viewModel.cast
    val gifs by feed.items.collectAsStateWithLifecycle()
    val exhausted by feed.exhausted.collectAsStateWithLifecycle()
    val deviceName by cast.deviceName.collectAsStateWithLifecycle()
    val nowPlaying by cast.nowPlaying.collectAsStateWithLifecycle()
    val castProblem by cast.problem.collectAsStateWithLifecycle()
    val likedIds by viewModel.likedIds.collectAsStateWithLifecycle()
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val scope = rememberCoroutineScope()

    val casting = deviceName != null

    // The feed applies the screen-shape and length filters, so the player walks the same list
    // as the gallery. The clip on screen is pinned in it, so turning the phone or starting to
    // cast doesn't pull it away mid-watch.
    val portrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    LaunchedEffect(portrait) { viewModel.onScreenShape(portrait) }
    var keepId by remember { mutableStateOf(gifs.getOrNull(startIndex)?.id) }
    LaunchedEffect(feed, keepId) { feed.pin(keepId) }
    DisposableEffect(feed) { onDispose { feed.pin(null) } }
    val shown = remember(gifs) { gifs.withIndex().toList() }

    val pager = rememberPagerState(initialPage = shown.indexOfFirst { it.index == startIndex }.coerceAtLeast(0)) { shown.size }
    val player = remember { RedcastApp.get(context).createPlayer() }
    val currentGifs by rememberUpdatedState(gifs)
    // The clip the player is on. A page only takes the player once it has moved to that page's
    // clip, so the new page's view never shows the frame the last clip left behind.
    var playingId by remember { mutableStateOf<String?>(null) }
    var atEnd by remember { mutableStateOf(false) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var userPaused by rememberSaveable { mutableStateOf(false) }
    var firstSettle by remember { mutableStateOf(true) }
    var savingGif by remember { mutableStateOf<Gif?>(null) }
    val lists by viewModel.library.lists.collectAsStateWithLifecycle()
    var screen by remember { mutableStateOf(IntSize.Zero) }
    var sorting by remember { mutableStateOf<Gif?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    val reach = with(LocalDensity.current) { SORT_REACH.toPx() }
    val targets = remember(lists.keys, screen) { sortTargets(lists.keys.toList(), screen.width, screen.height) }
    // The feed index of the clip last settled on, to tell which way the viewer is going.
    var lastSettled by remember { mutableIntStateOf(startIndex) }
    var tagsFor by remember { mutableStateOf<Gif?>(null) }
    var menuFor by remember { mutableStateOf<Gif?>(null) }
    var explanation by remember { mutableStateOf<String?>(null) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }

    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    val autoscroll = settings.autoscroll

    DisposableEffect(player) {
        var failuresInARow = 0
        var lastFinishedId: String? = null
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                atEnd = playbackState == Player.STATE_ENDED
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    // A looping clip ends over and over: watching it through counts once.
                    val finishedId = oldPosition.mediaItem?.mediaId
                    val finished = currentGifs.firstOrNull { it.id == finishedId } ?: return
                    if (finished.id != lastFinishedId) viewModel.onClipFinished(finished)
                    lastFinishedId = finished.id
                }
            }

            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                playingId = item?.mediaId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    scope.launch { pager.animateScrollToPage(player.currentMediaItemIndex) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // One dead clip shouldn't end the run, but a run of them (offline, say) shouldn't
                // spin through the whole playlist or retry forever either.
                if (++failuresInARow > MAX_FAILURES_IN_A_ROW) return
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    // A seek, so the pager isn't told as it is for a clip that ends: bring it along,
                    // or the screen keeps showing the dead clip's poster over the next one's sound.
                    scope.launch { pager.animateScrollToPage(player.currentMediaItemIndex) }
                }
                player.prepare()
            }

            override fun onRenderedFirstFrame() {
                failuresInARow = 0
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            viewModel.stopPreloading()
            viewModel.onPlayerClosed()
        }
    }

    // The clips on screen sit in one ExoPlayer playlist, which gives gapless advances and buffers
    // the next clip early. It follows the list as the feed grows and as clips drop out of it or
    // come back when the phone turns, changing only what differs so the clip playing carries on.
    LaunchedEffect(shown) {
        if (shown.isEmpty()) {
            player.clearMediaItems()
            return@LaunchedEffect
        }
        val item = { i: Int -> mediaItem(shown[i].value, viewModel.playbackUrl(shown[i].value)) }
        if (player.mediaItemCount == 0) {
            player.setMediaItems(shown.indices.map(item), pager.currentPage.coerceIn(shown.indices), 0L)
            player.prepare()
            return@LaunchedEffect
        }
        val ended = player.playbackState == Player.STATE_ENDED
        syncPlaylist(player, shown.map { it.value.id }, item)
        if (ended && player.hasNextMediaItem()) player.seekToNextMediaItem()
    }

    LaunchedEffect(pager.settledPage, shown.isEmpty()) {
        val page = pager.settledPage
        val entry = shown.getOrNull(page) ?: return@LaunchedEffect
        val gif = entry.value
        // A clip muted or hidden since this feed loaded is stepped over, in the direction of travel.
        val forward = entry.index >= lastSettled
        lastSettled = entry.index
        keepId = gif.id
        if (!casting && viewModel.library.taste.value.hidesByRule(gif)) {
            val next = if (forward) page + 1 else page - 1
            if (next in shown.indices) {
                pager.animateScrollToPage(next)
                return@LaunchedEffect
            }
            if (forward) feed.loadMore()
        }
        viewModel.onPlayerPosition(feed, entry.index)
        viewModel.onClipSeen(gif)
        val playingNow = player.currentMediaItem?.mediaId
        if (playingNow != gif.id) {
            if (!casting && player.currentPosition < SKIP_THRESHOLD_MS) {
                currentGifs.firstOrNull { it.id == playingNow }?.let(viewModel::onClipSkipped)
            }
            val at = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == gif.id }
            player.seekTo(at ?: page, 0L)
        }
        // Reopening this screen shouldn't drag the TV back to where the phone last was.
        val userMoved = !firstSettle
        firstSettle = false
        if (userMoved && casting && nowPlaying != null && nowPlaying?.gifId != gif.id) {
            cast.jumpTo(feed, entry.index)
        }
    }

    // Keep enough ahead to swipe into. With clips filtered out a page can add little, so this
    // goes again as the feed grows until there's enough, it ends, or the feed holds.
    LaunchedEffect(pager.settledPage, shown.size, gifs.size) {
        if (gifs.isNotEmpty() && pager.settledPage >= shown.size - LOAD_AHEAD) feed.loadMore()
    }

    // Fetch the next few clips so swiping to them doesn't wait on the network, but only while the
    // one settled on has buffer to spare.
    val onScreen = shown.getOrNull(pager.settledPage)?.value?.id
    val upcoming = remember(shown, pager.settledPage) {
        shown.drop(pager.settledPage + 1).take(PreloadPolicy.LOOK_AHEAD).map { it.value }
    }
    LaunchedEffect(onScreen, upcoming, casting) {
        if (casting || onScreen == null) return@LaunchedEffect viewModel.stopPreloading()
        viewModel.holdPreloading(true)
        var posters = viewModel.preloadAfter(upcoming)
        watchBuffer(player, onScreen) { hasBuffer ->
            viewModel.holdPreloading(!hasBuffer)
            if (!hasBuffer) return@watchBuffer
            posters.forEach { gif ->
                context.imageLoader.enqueue(ImageRequest.Builder(context).data(gif.posterUrl).build())
            }
            posters = emptyList()
        }
    }

    SdOnStall(player) { id -> currentGifs.firstOrNull { it.id == id } }

    // Follow the receiver as its queue moves on, so the phone shows what's on the TV.
    LaunchedEffect(nowPlaying?.gifId) {
        val index = shown.indexOfFirst { it.value.id == nowPlaying?.gifId }
        if (index >= 0 && index != pager.currentPage) pager.animateScrollToPage(index)
    }

    LaunchedEffect(casting, userPaused, lifecycleState, viewModel.sleeping) {
        player.playWhenReady = !casting && !userPaused && !viewModel.sleeping &&
            lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    }
    LaunchedEffect(autoscroll, exhausted) {
        player.repeatMode = when {
            !autoscroll -> Player.REPEAT_MODE_ONE
            exhausted && feed.source != FeedSource.Mix -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        cast.syncRepeatMode()
    }
    LaunchedEffect(muted) { player.volume = if (muted) 0f else 1f }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val currentEntry = shown.getOrNull(pager.currentPage)
    val current = currentEntry?.value
    val goToNext: () -> Unit = {
        scope.launch {
            if (pager.currentPage + 1 < shown.size) pager.animateScrollToPage(pager.currentPage + 1)
        }
    }
    // Leaving the app shrinks the player into a window, which shows the clip and nothing else.
    val inWindow = playerInWindow(
        viewModel,
        current,
        playing = !userPaused && !viewModel.sleeping,
        hasNext = pager.currentPage + 1 < shown.size,
        onPlayPause = {
            // Play in the window also calls off a sleep timer that has run out.
            userPaused = !viewModel.sleeping && !userPaused
            if (viewModel.sleeping) viewModel.setSleepTimer(null)
        },
        onNext = goToNext,
    )
    val drop: () -> Unit = {
        val gif = sorting
        val target = targetAt(targets, finger.x, finger.y, reach)
        sorting = null
        if (gif != null && target != null) {
            if (target.isNew) savingGif = gif else viewModel.saveTo(target.label, gif)
        }
    }

    // Keep visibility with the player, never with a pager item.
    var regularVisible by rememberSaveable { mutableStateOf(!settings.startHidden) }
    var landscapeVisible by rememberSaveable { mutableStateOf(false) }
    val landscapeMode = !portrait && settings.hideInLandscape
    LaunchedEffect(landscapeMode) { if (!landscapeMode) landscapeVisible = false }
    val visible = if (landscapeMode) landscapeVisible else regularVisible
    fun showControls(show: Boolean) {
        if (landscapeMode) landscapeVisible = show else regularVisible = show
    }
    var locked by remember(casting) { mutableStateOf(false) }
    var collapseTags by rememberSaveable { mutableStateOf(false) }
    val minimal = settings.minimalControls && !casting
    var touching by remember { mutableStateOf(false) }
    var interactions by remember { mutableIntStateOf(0) }
    var tagMenu by remember(current?.id) { mutableStateOf<String?>(null) }
    val paused = if (casting) nowPlaying?.paused == true else userPaused || viewModel.sleeping
    val togglePlayback: () -> Unit = {
        if (casting) cast.togglePlayback() else {
            userPaused = !viewModel.sleeping && !userPaused
            if (viewModel.sleeping) viewModel.setSleepTimer(null)
        }
    }
    val controls = !locked && (current == null || visible || casting || viewModel.sleeping)
    val timeline = !locked && settings.timelineVisibility.shown(controls)
    val idle = current != null && !locked && visible && !touching && !paused && !casting && !inWindow && sorting == null &&
        savingGif == null && menuFor == null && tagsFor == null && explanation == null &&
        overlay == null && tagMenu == null && lifecycleState == Lifecycle.State.RESUMED
    val timeout = settings.hideAfterSec * 1000L
    val accessibleTimeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        timeout, containsIcons = true, containsText = true, containsControls = true,
    ) ?: timeout
    LaunchedEffect(idle, interactions, accessibleTimeout, timeout, landscapeMode) {
        if (idle && timeout > 0) {
            delay(accessibleTimeout)
            showControls(false)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { screen = it }
        .onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) interactions++
            false
        }
        .pointerInput(Unit) {
            // Observe consumed presses (buttons, scrubbing) without intercepting them.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                } finally {
                    touching = false
                    interactions++
                }
            }
        }) {
        VerticalPager(
            state = pager,
            userScrollEnabled = !locked,
            beyondViewportPageCount = 1,
            key = { shown[it].value.id },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val (feedIndex, gif) = shown[page]
            GifPage(
                gif = gif,
                player = player.takeIf { gif.id == playingId && !casting },
                timeline = timeline,
                fill = settings.fillVideo && !inWindow,
                onTap = {
                    when {
                        casting || viewModel.sleeping -> togglePlayback()
                        !visible -> showControls(true)
                        settings.tapToPause -> togglePlayback()
                        else -> showControls(false)
                    }
                },
                onDoubleTap = {
                    if (!viewModel.isLiked(gif, likedIds, lists, signedIn)) viewModel.toggleLike(gif, feed, feedIndex)
                },
                onHold = { at ->
                    sorting = gif
                    finger = at
                },
                onHoldMove = { finger = it },
                onRelease = drop,
            )
        }

        // A semantics-only surface leaves touch, hold and double-tap with the pager.
        if (!inWindow && !locked && !controls) {
            Spacer(
                Modifier.matchParentSize()
                    .semantics {
                        contentDescription = "Show controls"
                        onClick { showControls(true); true }
                    }
                    .onKeyEvent { event ->
                        if (event.key != Key.Enter && event.key != Key.Spacebar && event.key != Key.DirectionCenter) {
                            false
                        } else {
                            if (event.type == KeyEventType.KeyUp) showControls(true)
                            true
                        }
                    }
                    .focusable(),
            )
        }
        val seam = PlayerSeam(viewModel, current, casting, show = { overlay = it })
        if (!inWindow && locked) {
            // Consume all clip and timeline input. The unlock target remains reachable.
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }) {
                Box(Modifier.safeDrawingPadding().align(Alignment.TopEnd).padding(8.dp)) {
                    OverlayButton(Icons.Default.LockOpen, "Unlock gestures") {
                        locked = false
                        showControls(true)
                    }
                }
            }
        }
        if (!inWindow && !locked) Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            PlayerPanel(controls, Edge.Top) {
                Row(
                    Modifier.fillMaxWidth().padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = viewModel::back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                    PlayerTopExtras(seam)
                    Text(
                        castProblem ?: deviceName?.let { "Playing on $it" }.orEmpty(),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CastButton(viewModel, onDark = true)
                }
            }
            feedWaitMessage(viewModel, feed)?.let { message ->
                Text(
                    message,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .background(Color.Black.copy(alpha = .75f), MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            if (viewModel.findingSimilar) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("finding-similar"))
            }
            // FlowColumn wraps all actions together on a short screen.
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (shown.isEmpty()) {
                    Text("No clips match. Go back to the gallery.", color = Color.White, modifier = Modifier.align(Alignment.Center))
                } else if (viewModel.canUndoPass) {
                    Snackbar(
                        modifier = Modifier.align(Alignment.TopCenter).padding(start = 12.dp, end = if (portrait) 68.dp else 120.dp),
                        action = {
                            TextButton(onClick = viewModel::undoPass) {
                                Text("Undo", color = MaterialTheme.colorScheme.inversePrimary)
                            }
                        },
                    ) { Text("Fewer clips like this in My Mix") }
                } else if ((atEnd || casting && pager.settledPage == shown.lastIndex) && exhausted && autoscroll && feed.source == FeedSource.Mix) {
                    Snackbar(
                        modifier = Modifier.align(Alignment.TopCenter).padding(start = 12.dp, end = 68.dp),
                        action = { TextButton(onClick = { viewModel.widenFromPlayer(feed) }) { Text("Explore more") } },
                    ) { Text("You're caught up") }
                }
                if (paused && controls) {
                    Icon(
                        Icons.Default.Pause,
                        contentDescription = "Paused",
                        tint = Color(0xCCFFFFFF),
                        modifier = Modifier.align(Alignment.Center).size(72.dp),
                    )
                }
                // The timeline takes a full touch target. Wrap the rail on short screens.
                PlayerPanel(controls, Edge.Side, Modifier.align(Alignment.BottomEnd)) {
                    FlowColumn(
                        Modifier.padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom),
                    ) {
                        if (!minimal && current != null) {
                            // Always there: signed out, a like stays on the phone and still teaches My Mix.
                            val liked = viewModel.isLiked(current, likedIds, lists, signedIn)
                            OverlayButton(
                                if (liked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp,
                                if (liked) "Unlike" else "Like",
                                tint = if (liked) MaterialTheme.colorScheme.primary else Color.White,
                            ) { viewModel.toggleLike(current, feed, currentEntry.index) }
                            OverlayButton(Icons.Default.BookmarkBorder, "Save to a list") { savingGif = current }
                        }
                        if (!casting) {
                            OverlayButton(
                                if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                if (muted) "Unmute" else "Mute",
                            ) { muted = !muted }
                        }
                        if (!casting && settings.tapToPause) {
                            OverlayButton(Icons.Default.VisibilityOff, "Hide controls") { showControls(false) }
                        }
                        OverlayButton(
                            if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            if (paused) "Play" else "Pause",
                        ) { togglePlayback() }
                        OverlayButton(
                            if (autoscroll) Icons.Default.SwipeUp else Icons.Default.Repeat,
                            if (autoscroll) "Autoscroll on, tap to loop this video" else "Looping, tap for autoscroll",
                        ) { viewModel.updateSettings { it.copy(autoscroll = !it.autoscroll) } }
                        if (current != null) {
                            if (!minimal) {
                                OverlayButton(Icons.Default.AutoAwesomeMotion, "Similar clips") {
                                    overlay = { dismiss ->
                                        SimilarPanel(
                                            viewModel, current, watchingId = keepId,
                                            onPick = { viewModel.playNext(feed, it, keepId) },
                                            onDismiss = dismiss,
                                        )
                                    }
                                }
                                current.clipLink?.let { link ->
                                    OverlayButton(Icons.Default.Share, "Share clip") { link.share(context) }
                                }
                            }
                            OverlayButton(Icons.Default.MoreVert, "More options") { menuFor = current }
                        }
                        if (!minimal) PlayerRailExtras(seam)
                    }
                }
            }
            if (current != null) {
                val creator = !minimal && settings.creatorVisibility.shown(controls)
                val tags = !minimal && !collapseTags && settings.tagVisibility.shown(controls)
                PlayerPanel(creator || tags || controls && current.promoted, Edge.Bottom) {
                    ClipDetails(viewModel, current, goToNext, creator, tags, tagMenu) { tagMenu = it }
                }
            }
            if (current != null) {
                PlayerPanel(timeline, Edge.Bottom) {
                    PlaybackTimeline(player, cast, current.id, casting) { step ->
                        val next = pager.settledPage + step
                        if (next in shown.indices) scope.launch { pager.animateScrollToPage(next) }
                    }
                }
            }
        }
    }

    // Sheets and dialogs wait for the full screen; what was open is still open there.
    if (inWindow) return

    sorting?.let { gif ->
        SortOverlay(gif, targets, finger, reach)
    }

    savingGif?.let { gif ->
        SaveDialog(viewModel, gif, onDismiss = { savingGif = null })
    }

    tagsFor?.let { gif ->
        TagsDialog(viewModel, gif, goToNext, onDismiss = { tagsFor = null })
    }

    menuFor?.let { gif ->
        ClipSheet(
            viewModel,
            gif,
            goToNext,
            onLock = if (casting) null else ({ locked = true }),
            minimal = minimal,
            canMinimize = !casting,
            tagsCollapsed = collapseTags,
            onToggleTags = if (minimal || settings.tagVisibility == com.oak404.redcast.data.Visibility.Never) null
                else ({ collapseTags = !collapseTags }),
            onSave = { savingGif = gif },
            onTags = { tagsFor = gif },
            onWhy = if (feed.source == FeedSource.Mix) ({ explanation = feed.why(gif.id) }) else null,
            onDismiss = { menuFor = null },
        )
    }
    explanation?.let { reason ->
        AlertDialog(
            onDismissRequest = { explanation = null },
            title = { Text("Why this clip?") },
            text = { Text(reason) },
            dismissButton = { TextButton(onClick = { explanation = null }) { Text("Close") } },
            confirmButton = {
                TextButton(onClick = {
                    explanation = null
                    viewModel.openSettings(SettingsPage.Interests)
                }) { Text("Tune My Mix") }
            },
        )
    }

    overlay?.invoke { overlay = null }
}

/** Hold-to-sort: collection bubbles around the screen, with the held clip under the finger. */
@Composable
private fun SortOverlay(gif: Gif, targets: List<SortTarget>, finger: Offset, reach: Float) {
    val over = targetAt(targets, finger.x, finger.y, reach)
    val density = LocalDensity.current
    val bubble = with(density) { SORT_BUBBLE.toPx() }
    val thumb = with(density) { SORT_THUMB.toPx() }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000))) {
        targets.forEach { target ->
            val active = target == over
            Box(
                Modifier
                    .offset { IntOffset((target.x - bubble / 2).roundToInt(), (target.y - bubble / 2).roundToInt()) }
                    .size(SORT_BUBBLE)
                    .clip(CircleShape)
                    .background(if (active) MaterialTheme.colorScheme.primary else Color(0xCC1B1B1F))
                    .border(2.dp, Color.White.copy(alpha = if (active) 1f else 0.4f), CircleShape)
                    .padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (target.isNew) "+ ${target.label}" else target.label,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        AsyncImage(
            model = gif.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .offset { IntOffset((finger.x - thumb / 2).roundToInt(), (finger.y - thumb * 0.9f).roundToInt()) }
                .size(SORT_THUMB)
                .clip(RoundedCornerShape(10.dp))
                .border(2.dp, Color.White, RoundedCornerShape(10.dp)),
        )
        Text(
            over?.let { if (it.isNew) "Drop to make a new list" else "Drop into ${it.label}" } ?: "Drag onto a list",
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
        )
    }
}

/** Creator button and tags, both of which open their own pages. Holding a tag offers more. */
@Composable
private fun ClipDetails(
    viewModel: MainViewModel, gif: Gif, goToNext: () -> Unit,
    creator: Boolean, tags: Boolean, menu: String?, onMenu: (String?) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (creator) Row(
            Modifier
                .background(Color(0x66000000), RoundedCornerShape(20.dp))
                .clickable { viewModel.openCreator(gif.userName) }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(gif.userName, color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        if (gif.promoted) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Promoted",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .background(Color(0x66000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (!tags) return@Column
        if (creator) Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(gif.tags, key = { it }) { tag ->
                TagChip(viewModel, gif, tag, goToNext, menu == tag, onMenu)
            }
        }
    }
}

@Composable
private fun TagChip(
    viewModel: MainViewModel, gif: Gif, tag: String, goToNext: () -> Unit,
    open: Boolean, onMenu: (String?) -> Unit,
) {
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    Box {
        Text(
            tag,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .background(Color(0x66000000), RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClickLabel = "Open $tag",
                    onLongClickLabel = "More for $tag",
                    onLongClick = { onMenu(tag) },
                    onClick = { viewModel.openTag(tag) },
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        DropdownMenu(expanded = open, onDismissRequest = { onMenu(null) }) {
            DropdownMenuItem(text = { Text("Open $tag") }, onClick = {
                onMenu(null)
                viewModel.openTag(tag)
            })
            val pinned = tag in taste.pinnedTags
            DropdownMenuItem(text = { Text(if (pinned) "Unpin from My Mix" else "Pin to My Mix") }, onClick = {
                onMenu(null)
                viewModel.togglePinned(tag)
            })
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Mute “${tag.lowercase()}” everywhere") }, onClick = {
                onMenu(null)
                viewModel.muteTag(tag)
                goToNext()
            })
            DropdownMenuItem(text = { Text("Hide the $tag tag") }, onClick = {
                onMenu(null)
                viewModel.hideTag(tag)
                goToNext()
            })
        }
    }
}

/** Every tag on a clip, each with a way to mute or hide it. */
@Composable
private fun TagsDialog(viewModel: MainViewModel, gif: Gif, goToNext: () -> Unit, onDismiss: () -> Unit) {
    val act: (() -> Unit) -> Unit = { action ->
        action()
        onDismiss()
        goToNext()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mute or hide a tag") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Muting a word hides any clip with it in a tag or description. Hiding a tag hides clips with that exact tag.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                gif.tags.forEach { tag ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tag, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { act { viewModel.muteTag(tag) } }) { Text("Mute") }
                        TextButton(onClick = { act { viewModel.hideTag(tag) } }) { Text("Hide") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Everything else for a clip, as a sheet from the bottom: within reach, and it doesn't cover the clip's top. */
@Composable
private fun ClipSheet(
    viewModel: MainViewModel,
    gif: Gif,
    goToNext: () -> Unit,
    onLock: (() -> Unit)?,
    minimal: Boolean,
    canMinimize: Boolean,
    tagsCollapsed: Boolean,
    onToggleTags: (() -> Unit)?,
    onSave: () -> Unit,
    onTags: () -> Unit,
    onWhy: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    Sheet(onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            @Composable
            fun item(icon: ImageVector, label: String, action: () -> Unit) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            onDismiss()
                            action()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, contentDescription = null)
                    Spacer(Modifier.width(16.dp))
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (canMinimize) item(Icons.Default.Tune, if (minimal) "Show full controls" else "Minimal controls") {
                viewModel.updateSettings { it.copy(minimalControls = !minimal) }
            }
            if (onLock != null) item(Icons.Default.Lock, "Lock gestures", onLock)
            if (onToggleTags != null) item(Icons.AutoMirrored.Filled.Label,
                if (tagsCollapsed) "Expand tags" else "Collapse tags", onToggleTags)
            item(Icons.Default.AutoAwesome, "More like this") { viewModel.openSimilar(gif) }
            if (onWhy != null) item(Icons.Default.Info, "Why this clip?", onWhy)
            item(Icons.Default.ThumbDown, "Not interested") {
                viewModel.notInterested(gif)
                goToNext()
            }
            item(Icons.Default.BookmarkBorder, "Save to a list") { onSave() }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            gif.clipLink?.let { link ->
                item(Icons.Default.Share, "Share clip") { link.share(context) }
                item(Icons.Default.ContentCopy, "Copy link") { link.copyLink(context) }
            }
            gif.creatorLink?.let { link ->
                item(Icons.Default.Person, "Share creator") { link.share(context) }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            item(Icons.Default.VisibilityOff, "Hide this video") {
                viewModel.hideGif(gif)
                goToNext()
            }
            item(Icons.Default.Block, "Hide ${gif.userName}") {
                viewModel.hideCreator(gif.userName)
                goToNext()
            }
            if (gif.tags.isNotEmpty()) item(Icons.AutoMirrored.Filled.Label, "Mute or hide a tag") { onTags() }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Row(Modifier.padding(start = 20.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Bedtime, contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Text("Sleep timer")
            }
            Row(
                Modifier.padding(start = 60.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (listOf<Int?>(null) + SLEEP_MINUTES).forEach { minutes ->
                    FilterChip(
                        selected = viewModel.sleepMinutes == minutes,
                        onClick = { viewModel.setSleepTimer(minutes) },
                        label = { Text(minutes?.let { "$it min" } ?: "Off") },
                    )
                }
            }
        }
    }
}

@Composable
private fun SaveDialog(viewModel: MainViewModel, gif: Gif, onDismiss: () -> Unit) {
    val lists by viewModel.library.lists.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    val save: (String) -> Unit = { name ->
        viewModel.saveTo(name, gif)
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save to a list") },
        text = {
            Column {
                lists.keys.forEach { name ->
                    Text(
                        name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { save(name) }
                            .padding(vertical = 12.dp),
                    )
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New list") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = newName.isNotBlank(), onClick = { save(newName.trim()) }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(UnstableApi::class)
@Composable
private fun GifPage(
    fill: Boolean,
    timeline: Boolean,
    gif: Gif,
    player: ExoPlayer?,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onHold: (Offset) -> Unit,
    onHoldMove: (Offset) -> Unit,
    onRelease: () -> Unit,
) {
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val hold by rememberUpdatedState(onHold)
    val holdMove by rememberUpdatedState(onHoldMove)
    val release by rememberUpdatedState(onRelease)
    val haptics = LocalHapticFeedback.current

    // The one player hops between pages and briefly shows whatever it last drew, so the video
    // stays hidden behind this clip's poster until the player has drawn a frame of this clip.
    var showingThisClip by remember(player, gif.id) { mutableStateOf(false) }
    DisposableEffect(player, gif.id) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player?.currentMediaItem?.mediaId == gif.id) showingThisClip = true
            }

            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (item?.mediaId != gif.id) showingThisClip = false
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }

    // A disabled timeline lets the pager handle vertical swipes. Keep the same strip
    // out of tap, like and hold-to-save gestures even when it has no seek handler.
    val density = LocalDensity.current
    val reserved = WindowInsets.safeDrawing.getBottom(density) + if (timeline) with(density) { TimelineHeight.roundToPx() } else 0
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // A long press here only stops the hold from also counting as a tap.
            .pointerInput(reserved) {
                detectTapGestures(
                    onTap = { if (it.y < size.height - reserved) tap() },
                    onDoubleTap = { if (it.y < size.height - reserved) doubleTap() },
                    onLongPress = {},
                )
            }
            // Holding still is sort; lifting or moving first (the pager's swipe) is not.
            .pointerInput(reserved) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.position.y >= size.height - reserved) return@awaitEachGesture
                    var endedEarly = false
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation()
                        endedEarly = true
                    }
                    if (endedEarly) return@awaitEachGesture
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    hold(down.position)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        holdMove(change.position)
                    }
                    release()
                }
            },
    ) {
        // Sits behind the transparent shutter until the first video frame arrives.
        AsyncImage(
            model = gif.posterUrl,
            contentDescription = null,
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        if (player != null) {
            AndroidView(
                factory = { context ->
                    LayoutInflater.from(context).inflate(R.layout.player_view, null) as PlayerView
                },
                update = {
                    it.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                    it.player = player
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize().alpha(if (showingThisClip) 1f else 0f),
            )
        }
    }
}

@Composable
private fun OverlayButton(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.background(Color(0x66000000), MaterialTheme.shapes.extraLarge),
    ) {
        Icon(icon, label, tint = tint)
    }
}

/**
 * Makes [player]'s playlist hold [ids] in that order, changing only what differs so the clip
 * playing isn't reloaded. [item] builds the media item for the clip at an index in [ids].
 */
private fun syncPlaylist(player: Player, ids: List<String>, item: (Int) -> MediaItem) {
    val queued = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    // The usual case: the feed loaded another page.
    if (ids.size >= queued.size && ids.subList(0, queued.size) == queued) {
        if (ids.size > queued.size) player.addMediaItems((queued.size until ids.size).map(item))
        return
    }
    val wanted = ids.toHashSet()
    for (i in queued.indices.reversed()) {
        if (queued[i] !in wanted) player.removeMediaItem(i)
    }
    ids.forEachIndexed { i, id ->
        if (i < player.mediaItemCount && player.getMediaItemAt(i).mediaId == id) return@forEachIndexed
        val at = (i until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == id }
        if (at != null) player.moveMediaItem(at, i) else player.addMediaItem(i, item(i))
    }
}

private fun mediaItem(gif: Gif, url: String): MediaItem =
    MediaItem.Builder().setUri(url).setMediaId(gif.id).build()

private const val LOAD_AHEAD = 6
private const val KEPT_FLASH_MS = 1_200L
private val SORT_BUBBLE = 92.dp
private val SORT_THUMB = 72.dp
private val SORT_REACH = 56.dp
private const val SKIP_THRESHOLD_MS = 3_000L
private val SLEEP_MINUTES = listOf(15, 30, 60)
private const val MAX_FAILURES_IN_A_ROW = 5

private enum class Edge { Top, Side, Bottom }

@Composable
private fun PlayerPanel(show: Boolean, edge: Edge, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val offset: (IntSize) -> IntOffset = {
        when (edge) {
            Edge.Top -> IntOffset(0, -it.height)
            Edge.Side -> IntOffset(it.width, 0)
            Edge.Bottom -> IntOffset(0, it.height)
        }
    }
    AnimatedVisibility(
        visible = show,
        modifier = modifier,
        enter = slideIn(tween(220), offset) + fadeIn(tween(220)),
        exit = slideOut(tween(220), offset) + fadeOut(tween(220)),
    ) { content() }
}
