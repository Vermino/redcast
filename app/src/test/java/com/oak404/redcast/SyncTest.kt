package com.oak404.redcast

import com.oak404.redcast.sync.LoudnessFollower
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.motionEnergy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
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

    @Test
    fun aLoudMomentAfterQuietRisesQuicklyAndFallsSlowly() {
        val follower = LoudnessFollower()
        follower.hold(-50f, 2_000)
        val rising = follower.hold(-15f, 200)
        assertTrue("rose to $rising", rising > 0.8f)
        val easing = follower.hold(-50f, 200)
        assertTrue("eased to $easing", easing in 0.2f..0.8f)
        val settled = follower.hold(-50f, 2_000)
        assertTrue("settled at $settled", settled < 0.1f)
    }

    @Test
    fun eachClipIsOnItsOwnScale() {
        // A quiet clip (peaks around -40 dB) still reaches near full at its own loudest.
        val quiet = LoudnessFollower()
        quiet.hold(-58f, 1_000)
        val quietPeak = quiet.hold(-40f, 300)
        assertTrue("quiet clip peaked at $quietPeak", quietPeak > 0.8f)
        quiet.reset()
        assertEquals(0f, quiet.intensity, 0f)
    }

    @Test
    fun steadySoundSettlesBelowFull() {
        // A constant hum isn't a moan: the floor creeps up under it.
        val follower = LoudnessFollower()
        follower.hold(-60f, 500)
        follower.hold(-25f, 300)
        val later = follower.hold(-25f, 15_000)
        assertTrue("steady sound at $later", later < 0.5f)
    }

    @Test
    fun intensityStaysBetweenZeroAndOne() {
        val follower = LoudnessFollower()
        listOf(-96f, 0f, -30f, 3f, -60f, -10f).forEach {
            val value = follower.hold(it, 300)
            assertTrue(value in 0f..1f)
        }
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
