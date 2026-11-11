package com.oak404.redcast

import com.oak404.redcast.toys.CommandQueue
import com.oak404.redcast.toys.Scheduler
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandQueueTest {

    /** Timers on a clock the test moves by hand. */
    private class FakeScheduler : Scheduler {
        var now = 0L
        private val tasks = ArrayList<Pair<Long, Runnable>>()

        override fun post(delayMs: Long, task: Runnable) {
            tasks += (now + delayMs) to task
        }

        override fun cancel(task: Runnable) {
            tasks.removeAll { it.second === task }
        }

        fun advance(ms: Long) {
            now += ms
            while (true) {
                val due = tasks.filter { it.first <= now }.minByOrNull { it.first } ?: return
                tasks.remove(due)
                due.second.run()
            }
        }
    }

    private val scheduler = FakeScheduler()
    private val written = ArrayList<String>()
    private var accept = true
    private val queue = CommandQueue(scheduler) { command ->
        if (accept) written += command
        accept
    }

    @Test
    fun oneWriteAtATimeInOrder() {
        queue.send("Vibrate:5;")
        queue.send("Battery;")
        assertEquals(listOf("Vibrate:5;"), written)
        queue.written()
        assertEquals(listOf("Vibrate:5;", "Battery;"), written)
    }

    @Test
    fun aNewerLevelReplacesOneStillWaiting() {
        queue.send("Battery;")
        queue.send("Vibrate:5;")
        queue.send("Vibrate:9;")
        queue.written()
        queue.written()
        assertEquals(listOf("Battery;", "Vibrate:9;"), written)
    }

    @Test
    fun aStopGoesAheadOfWhatIsWaiting() {
        queue.send("Vibrate:5;")
        queue.send("Battery;")
        queue.send("DeviceType;")
        queue.send("Vibrate:0;", urgent = true)
        queue.written()
        assertEquals(listOf("Vibrate:5;", "Vibrate:0;"), written)
    }

    @Test
    fun aWriteThatIsNeverReportedDoneDoesntHoldTheStop() {
        queue.send("Vibrate:5;")
        // Android never calls back for that write.
        queue.send("Vibrate:0;", urgent = true)
        assertEquals(listOf("Vibrate:5;"), written)

        scheduler.advance(CommandQueue.STUCK_MS)

        assertEquals(listOf("Vibrate:5;", "Vibrate:0;"), written)
    }

    @Test
    fun aHoldThatIsNeverLiftedGivesWay() {
        queue.hold()
        queue.send("Vibrate:0;", urgent = true)
        assertEquals(emptyList<String>(), written)
        scheduler.advance(CommandQueue.STUCK_MS)
        assertEquals(listOf("Vibrate:0;"), written)
    }

    @Test
    fun aRefusedWriteIsDroppedAndTheNextGetsItsTurn() {
        accept = false
        queue.send("Vibrate:5;")
        accept = true
        queue.send("Vibrate:0;", urgent = true)
        assertEquals(listOf("Vibrate:0;"), written)
        assertEquals(0, queue.size)
    }

    @Test
    fun aLostLinkForgetsEverything() {
        queue.send("Vibrate:5;")
        queue.send("Battery;")
        queue.clear()
        scheduler.advance(CommandQueue.STUCK_MS * 2)
        assertEquals(listOf("Vibrate:5;"), written)
    }
}
