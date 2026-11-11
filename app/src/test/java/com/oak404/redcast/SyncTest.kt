package com.oak404.redcast

import com.oak404.redcast.sync.LoudnessFollower
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.motionEnergy
import com.oak404.redcast.sync.profileShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

class SyncTest {

    private fun db(value: Float) = 10f.pow(value / 20f)

    private fun LoudnessFollower.hold(dbfs: Float, ms: Int): Float {
        var last = 0f
        repeat(ms / 25) { last = add(db(dbfs), 25f) }
        return last
    }

    @Test
    fun silenceIsNothing() {
        val follower = LoudnessFollower()
        assertEquals(0f, follower.hold(-96f, 2_000), 0f)
        assertEquals(0f, follower.add(0f, 25f), 0f)
    }

    @Test
    fun aQuietTrackUnderTheGateIsNothingWhateverItsShape() {
        val follower = LoudnessFollower()
        repeat(20) {
            follower.hold(-75f, 200)
            assertEquals(0f, follower.hold(-62f, 200), 0f)
        }
    }

    /** Slaps of sound with short silent gaps, like a scene going: the lowest and highest intensity once settled. */
    private fun LoudnessFollower.scene(loudDb: Float, seconds: Int = 8): Pair<Float, Float> {
        var low = 1f
        var high = 0f
        repeat(seconds * 2) { half ->
            val slap = hold(loudDb, 125)
            val gap = hold(-80f, 375)
            if (half >= 6) {
                low = minOf(low, gap)
                high = maxOf(high, slap)
            }
        }
        return low to high
    }

    @Test
    fun aSceneKeepsABaseBuzzBetweenSounds() {
        val (low, high) = LoudnessFollower(LoudnessFollower.BALANCED).scene(-25f)
        assertTrue("dipped to $low", low > 0.15f)
        assertTrue("peaked at $high", high > 0.5f)
    }

    @Test
    fun steadyJumpsLessThanPunchy() {
        val (steadyLow, steadyHigh) = LoudnessFollower(LoudnessFollower.STEADY).scene(-25f)
        val (punchyLow, punchyHigh) = LoudnessFollower(LoudnessFollower.PUNCHY).scene(-25f)
        assertTrue("steady $steadyLow-$steadyHigh, punchy $punchyLow-$punchyHigh", steadyHigh - steadyLow < punchyHigh - punchyLow)
        assertTrue(steadyLow > punchyLow)
    }

    @Test
    fun quietAndLoudClipsFeelAlike() {
        // The same scene 25 dB apart, like a quiet clip and a loud advert.
        val (quietLow, quietHigh) = LoudnessFollower().scene(-48f)
        val (loudLow, loudHigh) = LoudnessFollower().scene(-23f)
        assertEquals(quietLow, loudLow, 0.05f)
        assertEquals(quietHigh, loudHigh, 0.05f)
    }

    @Test
    fun oneLoudSpikeDoesNotFlattenTheRest() {
        val follower = LoudnessFollower()
        follower.scene(-30f, seconds = 3)
        follower.hold(0f, 50) // a clipped bang
        val (low, high) = follower.scene(-30f, seconds = 5)
        assertTrue("after a spike, scene ran $low-$high", high > 0.45f)
    }

    @Test
    fun itRestsOnceTheSoundStops() {
        val follower = LoudnessFollower()
        follower.scene(-25f, seconds = 3)
        assertTrue(follower.hold(-90f, 3_000) < 0.05f)
    }

    @Test
    fun intensityStaysBetweenZeroAndOne() {
        val follower = LoudnessFollower(LoudnessFollower.PUNCHY)
        listOf(-96f, 0f, -30f, 3f, -60f, -10f).forEach {
            val value = follower.hold(it, 300)
            assertTrue(value in 0f..1f)
        }
    }

    @Test
    fun aSlideOfTheProfileIsMeasured() {
        val profile = FloatArray(96) { (100 + 60 * sin(it / 6.0)).toFloat() }
        val moved = FloatArray(96) { profile[(it - 3).coerceIn(0, 95)] }
        assertEquals(3f, profileShift(profile, moved, 8), 0.4f)
        assertEquals(-3f, profileShift(moved, profile, 8), 0.4f)
        assertEquals(0f, profileShift(profile, profile, 8), 0.01f)
    }

    @Test
    fun strokesGiveOnePulsePerStroke() {
        // A body moving up and down every 800 ms; frame change peaks twice a stroke, position once.
        val (times, energy) = sampled(20_000) { t -> (8 + 6 * abs(cos(2 * PI * t / 800.0))).toFloat() }
        val slide = FloatArray(times.size) { i ->
            val t0 = if (i == 0) 0L else times[i - 1]
            (4 * (sin(2 * PI * times[i] / 800.0) - sin(2 * PI * t0 / 800.0))).toFloat()
        }
        val timeline = MotionTimeline.build(times, energy, 20_000, slideY = slide, slideX = FloatArray(times.size))
        val bpm = timeline.bpm
        assertNotNull(bpm)
        assertTrue("found $bpm a minute", bpm!! in 70..80)
        // Count the pulses between 4 s and 16 s: about 15 strokes, not 30.
        val levels = timeline.levels
        var pulses = 0
        for (i in 81 until 320) if (levels[i] > levels[i - 1] && levels[i] >= levels[i + 1] && levels[i] > 0.5f) pulses++
        assertTrue("$pulses pulses", pulses in 13..17)
    }

    @Test
    fun aPauseInTheStrokingRests() {
        // Ten seconds of strokes, a five-second pause with the picture nearly still, then strokes again.
        fun stroking(t: Long) = t < 10_000 || t >= 15_000
        val (times, energy) = sampled(25_000) { t ->
            if (stroking(t)) (8 + 6 * abs(cos(2 * PI * t / 800.0))).toFloat() else 1f + 0.2f * ((t / 66) % 2)
        }
        val slide = FloatArray(times.size) { i ->
            val t0 = if (i == 0) 0L else times[i - 1]
            // A little jitter through the pause: the picture is never perfectly still.
            if (stroking(times[i])) (4 * (sin(2 * PI * times[i] / 800.0) - sin(2 * PI * t0 / 800.0))).toFloat()
            else 0.05f * (if (i % 2 == 0) 1 else -1)
        }
        val timeline = MotionTimeline.build(times, energy, 25_000, slideY = slide, slideX = FloatArray(times.size))
        assertNotNull(timeline.bpm)
        // Still through the middle of the pause: under the governor's dead zone, so the toy is sent 0.
        val pause = (11_500L..13_500L step 50).maxOf { timeline.intensityAt(it) }
        assertTrue("pause peaks at $pause", pause < 0.06f)
        // And it still pulses hard either side.
        assertTrue((4_000L..8_000L step 50).maxOf { timeline.intensityAt(it) } > 0.7f)
        assertTrue((17_000L..22_000L step 50).maxOf { timeline.intensityAt(it) } > 0.7f)
    }

    @Test
    fun noSteadySlideFallsBackToHowMuchMoves() {

        val (times, energy) = sampled(20_000) { t -> if (t < 10_000) 1f else 20f }
        val still = FloatArray(times.size)
        val timeline = MotionTimeline.build(times, energy, 20_000, slideY = still, slideX = still)
        assertTrue(timeline.intensityAt(3_000) < 0.2f)
        assertTrue(timeline.intensityAt(16_000) > 0.8f)
    }

    @Test
    fun motionIgnoresAChangeOfLightAcrossTheWholeFrame() {
        val dark = FloatArray(64) { 40f }
        val bright = FloatArray(64) { 90f }
        assertEquals(0f, motionEnergy(dark, bright), 0.001f)
        val moved = dark.copyOf().also { it[10] = 140f }
        assertTrue(motionEnergy(dark, moved) > 1f)
    }

    /** Energy sampled about 15 times a second from [signal] over [ms]. */
    private fun sampled(ms: Long, signal: (Long) -> Float): Pair<LongArray, FloatArray> {
        val times = (0 until ms step 66).toList().toLongArray()
        return times to FloatArray(times.size) { signal(times[it]) }
    }

    @Test
    fun aSteadyRhythmIsFoundAndFollowed() {
        // A thrust every 800 ms: 75 a minute.
        val (times, energy) = sampled(20_000) { t -> (8 + 6 * sin(2 * PI * t / 800.0)).toFloat() }
        val timeline = MotionTimeline.build(times, energy, 20_000)
        val bpm = timeline.bpm
        assertNotNull(bpm)
        assertTrue("found $bpm a minute", bpm!! in 70..80)
        // It pulses with the motion: busier at the crest than the trough.
        val crest = timeline.intensityAt(10_600)
        val trough = timeline.intensityAt(10_200)
        assertTrue("crest $crest trough $trough", crest > trough + 0.15f)
    }

    @Test
    fun aStillClipStaysLow() {
        val (times, energy) = sampled(10_000) { t -> 0.5f + 0.3f * ((t / 66) % 3).toFloat() / 3 }
        val timeline = MotionTimeline.build(times, energy, 10_000)
        assertTrue(timeline.levels.all { it < 0.5f })
    }

    @Test
    fun busierStretchesPlayHarder() {
        val (times, energy) = sampled(20_000) { t -> if (t < 10_000) 1f else 20f }
        val timeline = MotionTimeline.build(times, energy, 20_000)
        assertTrue(timeline.intensityAt(3_000) < 0.2f)
        assertTrue(timeline.intensityAt(16_000) > 0.8f)
        assertNull(timeline.bpm)
    }

    @Test
    fun theTimelineCoversTheClipAndHoldsAtTheEdges() {
        val (times, energy) = sampled(5_000) { 5f }
        val timeline = MotionTimeline.build(times, energy, 5_000)
        assertEquals(5_000L, timeline.durationMs)
        assertEquals(0f, timeline.intensityAt(-100), 0f)
        assertEquals(timeline.levels.last(), timeline.intensityAt(60_000), 0f)
    }

    @Test
    fun tooFewFramesGiveAnEmptyTimeline() {
        val timeline = MotionTimeline.build(longArrayOf(0), floatArrayOf(4f), 3_000)
        assertTrue(timeline.levels.all { it == 0f })
        assertNull(timeline.bpm)
    }
}
