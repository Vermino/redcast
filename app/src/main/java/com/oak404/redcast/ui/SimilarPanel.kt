package com.oak404.redcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.Gif
import kotlinx.coroutines.launch

/**
 * Clips like [gif], in a sheet over the player; tapping one hands it to [onPick] and closes the
 * sheet. [watchingId], the clip on screen, isn't offered: it can't follow itself.
 */
@Composable
fun SimilarPanel(
    viewModel: MainViewModel,
    gif: Gif,
    watchingId: String?,
    onPick: (Gif) -> Unit,
    onDismiss: () -> Unit,
) {
    var discover by remember(gif.id) { mutableStateOf(false) }
    var similar by remember(gif.id, discover) { mutableStateOf<Feed?>(null) }
    LaunchedEffect(gif.id, discover) {
        val feed = viewModel.similarFeed(gif, discover)
        similar = feed
    }

    Sheet(onDismiss) {
        Column(Modifier.fillMaxWidth().testTag("similar-panel")) {
            Text(
                "Similar clips",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            SimilarChoices(discover, gif.userName, { discover = it }) {
                onDismiss()
                viewModel.openCreator(gif.userName)
            }
            val feed = similar
            val waiting = feed?.let { feedWaitMessage(viewModel, it) }
            Text(
                waiting ?: "Tap one to play it next.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            )
            if (feed == null) {
                Finding()
            } else {
                SimilarClips(feed, skip = setOfNotNull(gif.id, watchingId)) { picked ->
                    onDismiss()
                    onPick(picked)
                }
            }
        }
    }
}

@Composable
internal fun SimilarChoices(discover: Boolean, creator: String, change: (Boolean) -> Unit, openCreator: () -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(selected = !discover, onClick = { change(false) }, label = { Text("Similar") })
        FilterChip(selected = discover, onClick = { change(true) }, label = { Text("Discover") })
        if (creator.isNotBlank()) TextButton(onClick = openCreator) { Text("Same creator") }
    }
}

@Composable
internal fun SimilarClips(feed: Feed, skip: Set<String>, onPick: (Gif) -> Unit) {
    val items by feed.items.collectAsStateWithLifecycle()
    val loading by feed.loading.collectAsStateWithLifecycle()
    val error by feed.error.collectAsStateWithLifecycle()
    val held by feed.held.collectAsStateWithLifecycle()
    val exhausted by feed.exhausted.collectAsStateWithLifecycle()
    val filteredOut by feed.filteredOut.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clips = items.filterNot { it.id in skip }
    val excluded by rememberUpdatedState(skip)
    // The player may advance after this sheet opens. A page containing only
    // the new current clip has no scrollable row to ask for the next page.
    LaunchedEffect(feed) {
        snapshotFlow {
            val needed = !loading && !held && !exhausted && error == null && items.none { it.id !in excluded }
            needed to items.size
        }.collect { (needed, count) -> if (needed) feed.ensureLoaded(count + 1) }
    }

    if (clips.isNotEmpty()) {
        val state = rememberLazyListState()
        // More only once the row has been scrolled to its end, so opening the panel costs one load.
        val nearEnd by remember(state) {
            derivedStateOf {
                val info = state.layoutInfo
                state.firstVisibleItemIndex > 0 &&
                    (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LOAD_AHEAD
            }
        }
        LaunchedEffect(nearEnd, clips.size) { if (nearEnd && error == null) feed.loadMore() }
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(clips, key = { it.id }) { clip -> SimilarClip(clip) { onPick(clip) } }
        }
    }

    val failed = error
    when {
        loading -> if (clips.isEmpty()) Finding()
        failed != null -> Note(failed.message ?: "Couldn't load similar clips", "Try again") {
            scope.launch { feed.loadMore() }
        }
        held -> Note("Your playback filters leave out many of these.", "Look further") {
            scope.launch { feed.lookFurther() }
        }
        clips.isNotEmpty() -> Unit
        !exhausted -> Finding()
        filteredOut > 0 -> Note("No similar clips fit your playback filters.")
        else -> Note("No similar clips found.")
    }
}

@Composable
private fun SimilarClip(gif: Gif, onClick: () -> Unit) {
    Box(
        Modifier
            .size(CLIP_WIDTH, CLIP_HEIGHT)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .clickable(onClickLabel = "Play next", onClick = onClick),
    ) {
        AsyncImage(
            model = gif.thumbnailUrl,
            contentDescription = "Similar video by ${gif.userName}",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            "${gif.userName} · ${gif.durationSec.toInt()}s",
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color(0x99000000))
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }
}

/** As tall as the row of clips, so the sheet doesn't jump when they arrive. */
@Composable
private fun Finding() {
    Box(Modifier.fillMaxWidth().height(CLIP_HEIGHT), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.width(32.dp).height(32.dp))
            Text("Finding similar clips", modifier = Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
private fun Note(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(text)
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

private val CLIP_WIDTH = 112.dp
private val CLIP_HEIGHT = 168.dp
private const val LOAD_AHEAD = 3
