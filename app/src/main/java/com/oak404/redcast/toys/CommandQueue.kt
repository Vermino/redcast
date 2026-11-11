package com.oak404.redcast.toys

/**
 * One toy's outgoing commands. Bluetooth takes one write at a time and says when each is done,
 * so commands wait here in between. Pure Kotlin, for the JVM tests.
 *
 * Three rules keep a stop from being held up:
 * - a newer level for the same function replaces an older one still waiting ([Lovense.slot]);
 * - an [urgent] command (a stop) goes to the front of the line;
 * - if Android never reports a write as done, the line moves on after [STUCK_MS] instead of
 *   waiting for ever with the stop still in it.
 *
 * [write] starts a write and says whether it was accepted; [written] is the report that it's done.
 */
class CommandQueue(
    private val scheduler: Scheduler,
    private val write: (String) -> Boolean,
) {
    private val waiting = ArrayDeque<String>()
    private var busy = false
    private val unstick = Runnable {
        // The report never came. Carry on: the next write either goes through or fails outright.
        busy = false
        next()
    }

    val size: Int get() = waiting.size

    fun send(command: String, urgent: Boolean = false) {
        if (command.contains(':')) {
            val slot = Lovense.slot(command)
            waiting.removeAll { it.contains(':') && Lovense.slot(it) == slot }
        }
        if (urgent) waiting.addFirst(command) else waiting.addLast(command)
        if (!busy) next()
    }

    /** Something else is using the link (setting up notifications): hold writes until [written]. */
    fun hold() {
        busy = true
        scheduler.cancel(unstick)
        scheduler.post(STUCK_MS, unstick)
    }

    /** The write in flight is done, or the hold is over. */
    fun written() {
        scheduler.cancel(unstick)
        busy = false
        next()
    }

    /** The link is gone: forget everything. */
    fun clear() {
        scheduler.cancel(unstick)
        waiting.clear()
        busy = false
    }

    private fun next() {
        while (!busy) {
            val command = waiting.removeFirstOrNull() ?: return
            if (write(command)) {
                busy = true
                scheduler.cancel(unstick)
                scheduler.post(STUCK_MS, unstick)
            }
            // A write that wasn't accepted is dropped; the next one gets its turn.
        }
    }

    companion object {
        /** Far longer than a write takes (a few tens of ms), short enough that a stop still lands. */
        const val STUCK_MS = 400L
    }
}
