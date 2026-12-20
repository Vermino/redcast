package com.oak404.redcast.ui

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchTest {

    private val watch = StallWatch()

    @Test
    fun runningOutOfBufferWhilePlayingIsAStall() {
        assertFalse(watch.stalled(Player.STATE_READY, wantsToPlay = true))
        assertTrue(watch.stalled(Player.STATE_BUFFERING, wantsToPlay = true))
    }

    @Test
    fun waitingForAClipToStartIsNot() {
        assertFalse(watch.stalled(Player.STATE_BUFFERING, wantsToPlay = true))
    }

    @Test
    fun norIsWaitingAfterMovingToAnotherClipOrSpot() {
        watch.stalled(Player.STATE_READY, wantsToPlay = true)
        watch.moved(Player.STATE_BUFFERING)
        assertFalse(watch.stalled(Player.STATE_BUFFERING, wantsToPlay = true))
    }

    @Test
    fun aClipRunInToWithoutAPauseCanStallLikeAnyOther() {
        watch.stalled(Player.STATE_READY, wantsToPlay = true)
        // Autoscroll and looping move on while the player stays ready, so it never says so again.
        watch.moved(Player.STATE_READY)
        assertTrue(watch.stalled(Player.STATE_BUFFERING, wantsToPlay = true))
    }

    @Test
    fun norIsBufferingWhilePaused() {
        watch.stalled(Player.STATE_READY, wantsToPlay = false)
        assertFalse(watch.stalled(Player.STATE_BUFFERING, wantsToPlay = false))
    }
}
