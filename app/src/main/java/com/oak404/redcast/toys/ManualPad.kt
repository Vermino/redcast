package com.oak404.redcast.toys

/**
 * One strip of the manual pad. [signal] is the reading it feeds: [ToyRole.Rhythm] for the first
 * lane (which also stands in for the slow build) and [ToyRole.Depth] for the second.
 */
data class PadLane(val signal: ToyRole, val label: String, val note: String)

/**
 * The manual pad: the viewer's fingers drive the toys instead of the clip. Each lane is a fader,
 * full at the top and off at the bottom. Lifting a finger stops that lane unless [hold] is on;
 * with [loop] on, the last [loopMs] of what was drawn repeats once every finger is up.
 *
 * Pure Kotlin on the caller's clock, so the JVM tests run it as it is. One thread only.
 */
class ManualPad(private val loopMs: Long = LOOP_MS) {

    private class Sample(val atMs: Long, val power: Float, val second: Float)

    private val levels = FloatArray(LANES)
    private val down = BooleanArray(LANES)
    private val drawn = ArrayDeque<Sample>()
    private var liftedAtMs: Long? = null

    /** Keep a lane's level when its finger lifts. */
    var hold = false
        set(value) {
            field = value
            if (!value) for (lane in 0 until LANES) if (!down[lane]) levels[lane] = 0f
        }

    /** Repeat what was drawn while no finger is down. */
    var loop = false

    /** Whether there is anything drawn to repeat yet. */
    val canLoop: Boolean get() = drawn.size > 1

    /** A finger on [lane] at [level] (0-1), or lifted off it when null. */
    fun touch(lane: Int, level: Float?) {
        if (lane !in 0 until LANES) return
        if (level == null) {
            down[lane] = false
            if (!hold) levels[lane] = 0f
        } else {
            down[lane] = true
            levels[lane] = level.coerceIn(0f, 1f)
        }
    }

    /** What a lane shows now: live, held, or the loop's place. */
    fun level(lane: Int, nowMs: Long): Float = current(nowMs)[lane]

    /** The stop button: everything to nothing, and nothing held or repeating. */
    fun clear() {
        levels.fill(0f)
        down.fill(false)
        drawn.clear()
        liftedAtMs = null
        loop = false
    }

    /** The reading for this moment. Call it about every tick; it also keeps the drawing for [loop]. */
    fun sample(nowMs: Long): Signals {
        if (down.any { it }) {
            liftedAtMs = null
            drawn.addLast(Sample(nowMs, levels[0], levels[1]))
            while (drawn.size > 1 && nowMs - drawn.first().atMs > loopMs) drawn.removeFirst()
        } else if (liftedAtMs == null) {
            liftedAtMs = nowMs
        }
        val now = current(nowMs)
        return Signals(rhythm = now[0], depth = now[1], build = now[0])
    }

    private fun current(nowMs: Long): FloatArray {
        val lifted = liftedAtMs
        if (!loop || lifted == null || down.any { it } || drawn.size < 2) return levels
        val first = drawn.first().atMs
        val length = (drawn.last().atMs - first).coerceAtLeast(1)
        val at = first + (nowMs - lifted).coerceAtLeast(0) % length
        val sample = drawn.lastOrNull { it.atMs <= at } ?: drawn.first()
        return floatArrayOf(sample.power, sample.second)
    }

    companion object {
        const val LANES = 2
        const val LOOP_MS = 8_000L

        private val POWER = PadLane(ToyRole.Rhythm, "Power", "vibration")
        private val STROKES = setOf("stroke", "thrust")

        /** The level for a finger [y] px down a lane [height] px tall: full at the top, off at the bottom. */
        fun levelAt(y: Float, height: Float): Float =
            if (height <= 0f) 0f else (1f - y / height).coerceIn(0f, 1f)

        /**
         * The lanes these toys need, from the part each motor already plays: motors that follow
         * the rhythm or the build share the first lane, and motors that take the depth of a
         * stroke (a second motor, or one that moves rather than buzzes) get a lane of their own.
         * With no toy to go by, one power lane.
         */
        fun lanesFor(toys: List<Pair<Lovense.Model, ToyPref>>): List<PadLane> {
            val on = toys.filter { it.second.enabled }
            val first = on.firstOrNull()?.second?.role ?: ToyRole.Rhythm
            val parts = on.flatMap { (model, pref) ->
                ToyMix.motorRoles(model, pref, first).zip(model.motors.map { it.motion })
            }
            val main = parts.filter { it.first != ToyRole.Depth }.map { it.second }
            val second = parts.filter { it.first == ToyRole.Depth }.map { it.second }
            return buildList {
                if (main.isNotEmpty() || second.isEmpty()) add(named(ToyRole.Rhythm, main, POWER))
                if (second.isNotEmpty()) add(named(ToyRole.Depth, second, PadLane(ToyRole.Depth, "Second", "second motor")))
            }
        }

        private fun named(signal: ToyRole, motions: List<String>, otherwise: PadLane): PadLane = when {
            motions.isEmpty() -> otherwise.copy(signal = signal)
            motions.all { it in STROKES } -> PadLane(signal, "Stroke", "speed")
            motions.all { it == "rotate" } -> PadLane(signal, "Rotate", "speed")
            motions.all { it in ToyMix.MOVING } -> PadLane(signal, "Motion", "speed")
            motions.all { it.startsWith("vibrate") } && signal == ToyRole.Rhythm -> POWER
            else -> otherwise.copy(signal = signal)
        }
    }
}
