package com.oak404.redcast.ui

import android.content.res.Configuration
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.oak404.redcast.R
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.aspectRatio
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The list layout: the card nearest the middle of the screen plays muted, in place. On a screen
 * on its side a card is sized so the whole clip fits the height, and sits in the middle.
 */
@OptIn(UnstableApi::class)
@Composable
fun InlineList(viewModel: MainViewModel, feed: Feed, gifs: List<IndexedValue<Gif>>, state: LazyListState) {
    val context = LocalContext.current
    val deviceName by viewModel.cast.deviceName.collectAsStateWithLifecycle()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val currentGifs by rememberUpdatedState(gifs)
    val casting = deviceName != null
    val configuration = LocalConfiguration.current
    // From the screen, not the list: the list grows as the top bar slides away, and the cards
    // shouldn't change size under the finger.
    val sideways = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val cardLimit = remember(feed, sideways, configuration.screenHeightDp, density) {
        mutableStateOf((configuration.screenHeightDp * SIDEWAYS_CARD).dp)
    }

    val player = remember(feed) {
        RedcastApp.get(context).createPlayer().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    val active by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index ?: 0
        }
    }

    LaunchedEffect(player, active) {
        // A fling passes over many cards, and only the one it stops on should load.
        delay(SETTLE_MS)
        val gif = currentGifs.getOrNull(active)?.value ?: return@LaunchedEffect
        player.setMediaItem(MediaItem.Builder().setUri(viewModel.playbackUrl(gif)).setMediaId(gif.id).build())
        player.prepare()
    }
    LaunchedEffect(player, casting, lifecycleState) {
        player.playWhenReady = !casting && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    }

    LazyColumn(
        state = state,
        contentPadding = PaddingValues(4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().onSizeChanged { size ->
            // Short windows and filter rows leave less than the nominal height. Leave
            // room for the caption and don't grow cards when scrolling hides the bar.
            if (sideways && size.height > 0) {
                val available = with(density) { size.height.toDp() } - 36.dp
                cardLimit.value = minOf(cardLimit.value, available.coerceAtLeast(48.dp))
            }
        },
    ) {
        // [place] is the card's place on screen; [feedIndex] its place in the feed, which is what
        // the player opens at. They differ once a clip in between is hidden or muted.
        itemsIndexed(gifs, key = { _, item -> item.value.id }) { place, (feedIndex, gif) ->
            val size = if (!sideways) {
                Modifier.fillMaxWidth().aspectRatio(gif.aspectRatio)
            } else {
                Modifier.height(cardLimit.value).aspectRatio(gif.aspectRatio, matchHeightConstraintsFirst = true)
            }
            val across = if (sideways) Alignment.CenterHorizontally else Alignment.Start
            Column(Modifier.fillMaxWidth(), horizontalAlignment = across) {
                Box(
                    size
                        .background(Color.Black)
                        .galleryActions(gif) { viewModel.openGif(feed, feedIndex) },
                ) {
                    AsyncImage(
                        model = gif.posterUrl,
                        contentDescription = "Video by ${gif.userName}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (place == active && !casting) {

                        AndroidView(
                            factory = {
                                LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView
                            },
                            update = { it.player = player },
                            onRelease = { it.player = null },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Text(
                    "${gif.userName} · ${gif.durationSec.toInt()}s",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .clickable { viewModel.openCreator(gif.userName) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private const val SETTLE_MS = 300L

/** How much of a sideways screen's height a clip takes, leaving room for the bars and its caption. */
private const val SIDEWAYS_CARD = 0.55f
