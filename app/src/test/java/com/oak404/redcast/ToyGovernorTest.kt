package com.oak404.redcast

import com.oak404.redcast.toys.Scheduler
import com.oak404.redcast.toys.ToyGovernor
import com.oak404.redcast.toys.ToyRun
import com.oak404.redcast.toys.levelFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fake clock: tasks run when [advance] passes their time. From Chronicle's BrandSessionTest. */
class FakeScheduler : Scheduler {
    var now = 0L
    private val tasks = ArrayList<Pair<Long, Runnable>>()

    override fun post(delayMs: Long, task: Runnable) {
        tasks.add(now + delayMs to task)
    }

    override fun cancel(task: Runnable) {
        tasks.removeAll { it.second === task }
    }

    fun advance(ms: Long) {
        val until = now + ms
        while (true) {
            val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
            tasks.remove(next)
            now = next.first
            next.second.run()
        }
        now = until
    }
}

class ToyGovernorTest {

    private class Rig(var ceiling: Int = ToyGovernor.DEFAULT_CEILING) {
        val clock = FakeScheduler()
        val sent = ArrayList<Int>()
        val governor = ToyGovernor(clock, { clock.now }, { ceiling }, { sent += it })

        /** Feed [intensity] every 50 ms for [ms]. */
        fun play(intensity: Float, ms: Long) {
            var t = 0L
            while (t < ms) {
                governor.feed(intensity)
                clock.advance(50)
                t += 50
            }
        }
    }

    @Test
    fun theLoudestMomentReachesTheCeilingAndNoMore() {
        assertEquals(10, levelFor(1f, 10))
        assertEquals(10, levelFor(5f, 10))
        assertEquals(5, levelFor(0.5f, 10))
        assertEquals(20, levelFor(1f, 20))
        assertEquals(20, levelFor(1f, 99))
    }

    @Test
    fun quietMomentsAndNonsenseAreNothing() {
        assertEquals(0, levelFor(0f, 10))
        assertEquals(0, levelFor(0.03f, 20))
        assertEquals(0, levelFor(-1f, 20))
        assertEquals(0, levelFor(Float.NaN, 20))
        assertEquals(0, levelFor(1f, -5))
    }

    @Test
    fun theDefaultIsHalfPower() {
        assertEquals(10, ToyGovernor.DEFAULT_CEILING)
        assertEquals(10, com.oak404.redcast.data.Settings().toyCeiling)
    }

    @Test
    fun nothingIsSentUntilStarted() {
        val rig = Rig()
        rig.play(1f, 500)
        assertTrue(rig.sent.isEmpty())
        rig.governor.start()
        rig.play(1f, 100)
        assertEquals(listOf(10), rig.sent)
    }

    @Test
    fun everyLevelSentIsUnderTheCeiling() {
        val rig = Rig(ceiling = 7)
        rig.governor.start()
        listOf(0.2f, 1f, 3f, 0.9f, 1f).forEach { rig.play(it, 200) }
        assertTrue(rig.sent.isNotEmpty())
        assertTrue(rig.sent.all { it in 0..7 })
    }

    @Test
    fun loweringTheCeilingDropsTheToyAtOnce() {
        val rig = Rig(ceiling = 16)
        rig.governor.start()
        rig.play(1f, 100)
        rig.ceiling = 4
        rig.governor.recap()
        assertEquals(4, rig.sent.last())
        assertEquals(4, rig.governor.level)
    }

    @Test
    fun itGoesQuietWhenTheReadingsStop() {
        val rig = Rig()
        rig.governor.start()
        rig.play(1f, 200)
        rig.clock.advance(ToyGovernor.STALE_MS + 10)
        assertEquals(0, rig.sent.last())
        assertEquals(ToyRun.Running, rig.governor.run)
        // And follows again when they come back.
        rig.play(1f, 100)
        assertEquals(10, rig.sent.last())
    }

    @Test
    fun itStopsByItselfAfterTenMinutes() {
        val rig = Rig()
        rig.governor.start()
        rig.play(1f, ToyGovernor.MAX_RUN_MS - 1_000)
        assertEquals(ToyRun.Running, rig.governor.run)
        rig.play(1f, 2_000)
        assertEquals(ToyRun.TimedOut, rig.governor.run)
        assertEquals(0, rig.sent.last())
        // Readings after the timeout send nothing until the viewer starts it again.
        val before = rig.sent.size
        rig.play(1f, 1_000)
        assertEquals(before, rig.sent.size)
    }

    @Test
    fun theStopButtonStopsAtOnceAndStaysStopped() {
        val rig = Rig()
        rig.governor.start()
        rig.play(0.8f, 200)
        rig.governor.stopByYou()
        assertEquals(0, rig.sent.last())
        assertEquals(ToyRun.StoppedByYou, rig.governor.run)
        val before = rig.sent.size
        rig.play(1f, 1_000)
        assertEquals(before, rig.sent.size)
    }

    @Test
    fun aStopAlwaysGoesOutEvenWhenAlreadyStill() {
        val rig = Rig()
        rig.governor.start()
        rig.governor.stopByYou()
        assertEquals(listOf(0), rig.sent)
        rig.governor.linkLost()
        assertEquals(listOf(0, 0), rig.sent)
        assertEquals(ToyRun.LinkLost, rig.governor.run)
    }

    @Test
    fun aStopCancelsALevelWaitingToGoOut() {
        val rig = Rig(ceiling = 20)
        rig.governor.start()
        rig.governor.feed(0.5f)
        rig.governor.feed(1f) // too soon: held for the next slot
        rig.governor.stopByYou()
        rig.clock.advance(500)
        assertEquals(listOf(10, 0), rig.sent)
    }

    @Test
    fun levelsGoOutAtMostEveryHundredMilliseconds() {
        val rig = Rig(ceiling = 20)
        rig.governor.start()
        // A reading every 10 ms, each different.
        repeat(100) { i ->
            rig.governor.feed(if (i % 2 == 0) 0.5f else 1f)
            rig.clock.advance(10)
        }
        // One second: about ten writes, never a flood.
        assertTrue("sent ${rig.sent.size}", rig.sent.size in 5..11)
    }

    @Test
    fun anUnchangedLevelIsNotResent() {
        val rig = Rig()
        rig.governor.start()
        rig.play(0.5f, 1_000)
        assertEquals(listOf(5), rig.sent)
    }

    @Test
    fun quietSendsOneStopAndKeepsTheRun() {
        val rig = Rig()
        rig.governor.start()
        rig.play(1f, 100)
        rig.governor.quiet()
        rig.governor.quiet()
        assertEquals(listOf(10, 0), rig.sent)
        assertEquals(ToyRun.Running, rig.governor.run)
    }
}
