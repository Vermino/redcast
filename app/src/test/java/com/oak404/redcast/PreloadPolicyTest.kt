package com.oak404.redcast

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreloadPolicyTest {

    @Test
    fun dataSaverFetchesNothingOnAnyConnection() {
        listOf(false, true).forEach { metered ->
            val plan = PreloadPolicy.plan(dataSaver = true, metered = metered)
            assertEquals(Triple(0, 0, 0), Triple(plan.clips, plan.whole, plan.posters))
        }
    }

    @Test
    fun aMeteredConnectionFetchesOnlyTheNextClipsStart() {
        val plan = PreloadPolicy.plan(dataSaver = false, metered = true)
        assertEquals(Triple(1, 0, 0), Triple(plan.clips, plan.whole, plan.posters))
        assertTrue(plan.headBytes > 0)
    }

    @Test
    fun anUnmeteredConnectionLooksFurtherAhead() {
        val plan = PreloadPolicy.plan(dataSaver = false, metered = false)
        assertEquals(Triple(6, 3, 5), Triple(plan.clips, plan.whole, plan.posters))
    }

    @Test
    fun a429IsWaitedOutForAsLongAsItSaysWithinLimits() {
        assertEquals(12_000L, PreloadPolicy.coolOffMs("12"))
        assertEquals(12_000L, PreloadPolicy.coolOffMs(" 12 "))
        assertEquals(1_000L, PreloadPolicy.coolOffMs("0"))
        assertEquals(300_000L, PreloadPolicy.coolOffMs("86400"))
        // Missing, or a date: a default wait.
        assertEquals(30_000L, PreloadPolicy.coolOffMs(null))
        assertEquals(30_000L, PreloadPolicy.coolOffMs("Sat, 28 Nov 2026 10:00:00 GMT"))
    }

    @Test
    fun thereIsNoBufferToSpareUntilTheClipIsPlayingWellAhead() {
        val gate = BufferGate()
        assertFalse(gate.update(Player.STATE_IDLE, 0, false))
        assertFalse(gate.update(Player.STATE_BUFFERING, 60_000, false))
        // Enough to play is not enough to share.
        assertFalse(gate.update(Player.STATE_READY, 1_000, false))
        assertFalse(gate.update(Player.STATE_READY, 4_999, false))
        assertTrue(gate.update(Player.STATE_READY, 5_000, false))
    }

    @Test
    fun aSmallDipDoesNotStopPreloadingButRunningLowOrBufferingDoes() {
        val gate = BufferGate()
        assertTrue(gate.update(Player.STATE_READY, 8_000, false))
        assertTrue(gate.update(Player.STATE_READY, 3_000, false))
        assertFalse(gate.update(Player.STATE_READY, 1_999, false))
        // Having run low, it takes the full amount again.
        assertFalse(gate.update(Player.STATE_READY, 3_000, false))
        assertTrue(gate.update(Player.STATE_READY, 6_000, false))
        assertFalse(gate.update(Player.STATE_BUFFERING, 6_000, false))
    }

    @Test
    fun aClipBufferedToItsEndHasNothingLeftToWaitFor() {
        assertTrue(BufferGate().update(Player.STATE_READY, 300, toEnd = true))
        assertTrue(BufferGate().update(Player.STATE_ENDED, 0, toEnd = false))
        assertFalse(BufferGate().update(Player.STATE_BUFFERING, 0, toEnd = true))
    }
}
