package com.oak404.redcast

import com.oak404.redcast.sync.TrainedTrack
import com.oak404.redcast.sync.trainedMarkdown
import com.oak404.redcast.ui.trainLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainedTracksTest {

    @Test
    fun recordingFillsTheStepItLandsOnAndLeavesTheRestUnrecorded() {
        // A one-second clip is 20 steps of 50 ms.
        var levels = TrainedTrack.record("", 0, 1f, 1000)
        levels = TrainedTrack.record(levels, 120, 0.5f, 1000)
        assertEquals(20, levels.length)
        assertEquals('9', levels[0])
        assertEquals('4', levels[2])
        assertEquals('.', levels[1])
        assertEquals(2f / 20, TrainedTrack("a", "", levels).covered, 0.001f)
    }

    @Test
    fun aLaterPressOverwritesAndPositionsPastTheEndAreIgnored() {
        var levels = TrainedTrack.record("", 100, 0.2f, 500)
        levels = TrainedTrack.record(levels, 100, 0.9f, 500)
        val past = TrainedTrack.record(levels, 900, 1f, 500)
        assertEquals('8', levels[2])
        assertEquals(levels, past)
    }

    @Test
    fun theToyFollowsTheTrackAndIsStillWhereNothingWasPressedOut() {
        val track = TrainedTrack("a", "", "9..0")
        val timeline = track.timeline()
        assertEquals(1f, timeline.intensityAt(0), 0.001f)
        assertEquals(200L, timeline.durationMs)
        assertEquals(0f, timeline.intensityAt(150), 0.001f)
    }

    @Test
    fun theFingersHeightIsTheLevelLikeAFader() {
        assertEquals(1f, trainLevel(0f, 1000f), 0f)
        assertEquals(0.75f, trainLevel(250f, 1000f), 0.001f)
        // The bottom is barely on, not off: off is letting go.
        assertEquals(0.05f, trainLevel(1000f, 1000f), 0f)
        assertEquals(0.05f, trainLevel(1200f, 1000f), 0f)
        assertEquals(1f, trainLevel(-50f, 1000f), 0f)
    }

    @Test
    fun aSentTrackGoesAgainOnlyOnceItChanges() {
        val sent = TrainedTrack("a", "", "9.", sent = "9.")
        assertFalse(sent.unsent)
        assertTrue(sent.copy(levels = "99").unsent)
        // Nothing pressed out yet is nothing to send.
        assertFalse(TrainedTrack("a", "", "..").unsent)
    }

    @Test
    fun trainedTracksGoInTheIssueOneFencedBlockPerClip() {
        val levels = "5".repeat(150)
        val md = trainedMarkdown(listOf(TrainedTrack("abc", "maker", levels)))
        assertTrue(md.contains("## Trained tracks"))
        assertTrue(md.contains("```trained abc\n" + "5".repeat(100) + "\n" + "5".repeat(50) + "\n```"))
        assertTrue(md.contains("100% pressed out"))
        assertEquals("", trainedMarkdown(emptyList()))
    }
}
