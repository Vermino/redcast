package com.oak404.redcast.toys

import kotlin.math.roundToInt

/** Timers, so the JVM tests can run the governor on a fake clock. */
interface Scheduler {
    fun post(delayMs: Long, task: Runnable)
    fun cancel(task: Runnable)
}

/** Why the toy is or isn't following the clip. */
enum class ToyRun {
    /** Not started in this player yet, or the mode is off. */
    Idle,
    Running,
    /** The big stop button: nothing more until the viewer starts it again. */
    StoppedByYou,
    /** It ran [ToyGovernor.MAX_RUN_MS] and stopped by itself. */
    TimedOut,
    /** The Bluetooth link dropped. */
    LinkLost,
}

/** A clip's intensity (0-1) as a toy level (0-20), scaled so the loudest moment reaches the [ceiling]. */
fun levelFor(intensity: Float, ceiling: Int): Int {
    val top = ceiling.coerceIn(0, Lovense.MAX_LEVEL)
    if (intensity.isNaN() || intensity < ToyGovernor.DEAD_ZONE) return 0
    return (intensity.coerceAtMost(1f) * top).roundToInt().coerceIn(0, top)
}

/**
 * The phone's safety stop between a clip and the toy, with the rules Chronicle
 * keeps: every level is capped at the viewer's [ceiling] (half power unless
 * they change it), a level only holds while fresh ones keep arriving (the toy
 * goes quiet within [STALE_MS] of the clip pausing, the app leaving the
 * screen or anything else stopping the feed), a run stops by itself after
 * [MAX_RUN_MS], and the stop button, a timeout or a lost link stop it until
 * the viewer starts it again.
 *
 * [send] takes the level at the overall ceiling (what the screen shows) and
 * [mix] the clip's three readings ([Signals]) for each toy to play its own part
 * of. Both are called only when a level changes, at most every [MIN_STEP_MS],
 * except a stop, which goes out at once as [Signals.ZERO].
 */
class ToyGovernor(
    private val scheduler: Scheduler,
    private val clock: () -> Long,
    private val ceiling: () -> Int,
    private val send: (Int) -> Unit,
    /** Called whenever [run] or [level] changes, so the screen can follow. */
    private val onChange: () -> Unit = {},
    private val mix: (Signals) -> Unit = {},
) {
    companion object {
        /** Intensity under this is nothing, so a quiet room tone doesn't hum. */
        const val DEAD_ZONE = 0.06f
        const val STALE_MS = 1_000L
        const val MIN_STEP_MS = 100L
        /** Ten minutes, as Chronicle allows the player's own remote. */
        const val MAX_RUN_MS = 600_000L
        /** Half power until the viewer says otherwise. */
        const val DEFAULT_CEILING = 10
    }

    var run = ToyRun.Idle
        private set

    /** What the toy was last sent (0-20, already capped). */
    var level = 0
        private set

    /** What was last sent, in full. */
    var signals = Signals.ZERO
        private set
    private var sentKey = Key(0, 0, 0)
    private var pending: Signals? = null
    private var lastSentAt = Long.MIN_VALUE / 2
    private val goQuiet = Runnable { quiet() }
    private val timeOut = Runnable { halt(ToyRun.TimedOut) }
    private val flush = Runnable { flushPending() }

    /** Start following the clip, from any stop. */
    fun start() {
        if (run == ToyRun.Running) return
        run = ToyRun.Running
        scheduler.cancel(timeOut)
        scheduler.post(MAX_RUN_MS, timeOut)
        onChange()
    }

    /** One fresh reading of the clip (0-1). Ignored unless running. */
    fun feed(intensity: Float) = feed(Signals.of(intensity))

    /** One fresh reading, three ways. Ignored unless running. */
    fun feed(next: Signals) {
        if (run != ToyRun.Running) return
        scheduler.cancel(goQuiet)
        scheduler.post(STALE_MS, goQuiet)
        request(next)
    }

    /** Send the last reading again at once, after a toy's settings or a person's stop changed. */
    fun refresh() {
        if (run == ToyRun.Running) sendNow(signals, force = true)
    }

    /** Stay running but send nothing for now: paused, between clips, a clip with nothing to follow. */
    fun quiet() {
        scheduler.cancel(goQuiet)
        scheduler.cancel(flush)
        pending = null
        sendNow(Signals.ZERO, force = sentKey != Key(0, 0, 0))
    }

    /** The stop button. */
    fun stopByYou() = halt(ToyRun.StoppedByYou)

    fun linkLost() = halt(ToyRun.LinkLost)

    /** Leaving the player or turning the mode off: stop and forget the run. */
    fun reset() = halt(ToyRun.Idle)

    /** The ceiling went down: drop now rather than at the next reading. */
    fun recap() {
        val top = ceiling().coerceIn(0, Lovense.MAX_LEVEL)
        if (level > top) sendNow(signals, force = true)
    }

    private fun halt(reason: ToyRun) {
        scheduler.cancel(timeOut)
        scheduler.cancel(goQuiet)
        scheduler.cancel(flush)
        pending = null
        run = reason
        // A stop always goes out, even if the last level was already 0.
        sendNow(Signals.ZERO, force = true)
    }

    private fun request(next: Signals) {
        if (key(next) == sentKey && pending == null) return
        val wait = lastSentAt + MIN_STEP_MS - clock()
        if (wait <= 0) {
            sendNow(next, force = false)
        } else {
            // Too soon after the last write: send the newest level when the gap is up.
            if (pending == null) scheduler.post(wait, flush)
            pending = next
        }
    }

    private fun flushPending() {
        val next = pending ?: return
        pending = null
        if (run == ToyRun.Running) sendNow(next, force = false)
    }

    private fun sendNow(next: Signals, force: Boolean) {
        val nextKey = key(next)
        if (nextKey == sentKey && !force) return
        sentKey = nextKey
        signals = next
        level = nextKey.rhythm
        lastSentAt = clock()
        send(level)
        mix(next)
        onChange()
    }

    /** The three readings as levels at the overall ceiling: a change in any one is worth sending. */
    private data class Key(val rhythm: Int, val depth: Int, val build: Int)

    private fun key(s: Signals): Key {
        val top = ceiling()
        return Key(levelFor(s.rhythm, top), levelFor(s.depth, top), levelFor(s.build, top))
    }
}
