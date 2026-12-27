package com.oak404.redcast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.oak404.redcast.data.Gif
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long playback waits for more of an HD clip before going over to SD. */
internal const val STALL_MS = 1_500L

/** Tells a stall (playback ran out of buffer) from the wait that follows moving somewhere new. */
internal class StallWatch {
    private var hasPlayed = false

    /**
     * The player went to another clip, or elsewhere in this one, and is now in [state]. Running
     * straight on into the next clip leaves it playing; a swipe or a seek leaves it waiting.
     */
    fun moved(state: Int) {
        hasPlayed = state == Player.STATE_READY
    }

    /** Whether the player, now in [state], has stalled. */
    fun stalled(state: Int, wantsToPlay: Boolean): Boolean {
        if (state == Player.STATE_READY) hasPlayed = true
        return state == Player.STATE_BUFFERING && hasPlayed && wantsToPlay
    }
}

/**
 * Carries the clip on screen on in SD, from the same position, if it is playing in HD. The SD
 * item goes in behind it and takes over before the HD one is dropped, so the player never moves
 * on to a neighbouring clip.
 */
internal fun carryOnInSd(player: Player, clip: (String) -> Gif?) {
    val item = player.currentMediaItem ?: return
    val gif = clip(item.mediaId) ?: return
    if (gif.sdUrl == gif.hdUrl || item.localConfiguration?.uri?.toString() != gif.hdUrl) return
    val index = player.currentMediaItemIndex
    val position = player.currentPosition
    player.addMediaItem(index + 1, item.buildUpon().setUri(gif.sdUrl).build())
    player.seekTo(index + 1, position)
    player.removeMediaItem(index)
}

/** While on screen, moves [player] to SD whenever an HD clip stalls for [STALL_MS]. */
@Composable
fun SdOnStall(player: Player, clip: (String) -> Gif?) {
    val scope = rememberCoroutineScope()
    val currentClip by rememberUpdatedState(clip)
    DisposableEffect(player) {
        val watch = StallWatch()
        var waiting: Job? = null
        val listener = object : Player.Listener {
            private fun moved() {
                waiting?.cancel()
                watch.moved(player.playbackState)
            }

            /** Starts the clock on a stall, or stops it if this is none. */
            private fun check() {
                waiting?.cancel()
                if (watch.stalled(player.playbackState, player.playWhenReady)) {
                    waiting = scope.launch {
                        delay(STALL_MS)
                        carryOnInSd(player, currentClip)
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) = moved()

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = moved()

            override fun onPlaybackStateChanged(playbackState: Int) = check()

            // Pausing during a stall puts it off; playing again starts the clock afresh.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = check()
        }
        player.addListener(listener)
        onDispose {
            waiting?.cancel()
            player.removeListener(listener)
        }
    }
}
