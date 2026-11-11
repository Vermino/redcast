package com.oak404.redcast.toys

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.pow

/** What part of the clip a toy (or one of its motors) follows. */
enum class ToyRole(val label: String, val summary: String) {
    Rhythm("Rhythm", "Every stroke or beat, as the track has it"),
    Depth("Depth", "Only the hard, deep strokes come through"),
    Build("Build", "A steady base that rises and falls slowly with the scene"),
    Mirror("Mirror", "Does whatever the first toy does"),
}

/** Whose toy it is, for co-play: each person can stop their own. */
enum class ToyOwner(val label: String) { Me("Me"), Partner("Partner") }

/** How one paired toy plays. Kept in settings by the toy's Bluetooth address. */
data class ToyPref(
    val enabled: Boolean = true,
    /** Its own most (1-20), or null to use the overall strength. Never above the overall. */
    val max: Int? = null,
    val role: ToyRole = ToyRole.Rhythm,
    val owner: ToyOwner = ToyOwner.Me,
    /** Toys with more than one motor give each its own part instead of one level for all. */
    val split: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled).put("max", max ?: JSONObject.NULL)
        .put("role", role.name).put("owner", owner.name).put("split", split)

    companion object {
        fun from(json: JSONObject) = ToyPref(
            enabled = json.optBoolean("enabled", true),
            max = if (json.isNull("max")) null else json.optInt("max").takeIf { it in 1..Lovense.MAX_LEVEL },
            role = ToyRole.entries.firstOrNull { it.name == json.optString("role") } ?: ToyRole.Rhythm,
            owner = ToyOwner.entries.firstOrNull { it.name == json.optString("owner") } ?: ToyOwner.Me,
            split = json.optBoolean("split", true),
        )
    }
}

/** The clip at one moment, read three ways (each 0-1). */
data class Signals(val rhythm: Float, val depth: Float, val build: Float) {
    operator fun get(role: ToyRole): Float = when (role) {
        ToyRole.Depth -> depth
        ToyRole.Build -> build
        else -> rhythm
    }

    companion object {
        val ZERO = Signals(0f, 0f, 0f)

        /** One reading as all three, for callers that only have one. */
        fun of(intensity: Float) = Signals(intensity, intensity, intensity)
    }
}

/** Turning one intensity into roles, and roles into levels for each toy's motors. Pure, for the JVM tests. */
object ToyMix {

    /** Below this a stroke isn't deep: nothing. Above, it opens up to full. */
    private const val DEPTH_FLOOR = 0.35f

    /** Keeps the strong part of each stroke and drops the rest. */
    fun depthOf(intensity: Float): Float {
        if (intensity.isNaN()) return 0f
        val x = ((intensity - DEPTH_FLOOR) / (1f - DEPTH_FLOOR)).coerceIn(0f, 1f)
        return x.pow(1.5f)
    }

    /**
     * A slow follower of the intensity: it takes about [riseMs] to climb and longer to fall,
     * so a build toy swells through a scene instead of pulsing with each stroke.
     */
    class Build(private val riseMs: Float = 4_000f, private val fallMs: Float = 8_000f) {
        private var value = 0f

        fun next(intensity: Float, stepMs: Long): Float {
            val target = if (intensity.isNaN()) 0f else (intensity * BUILD_GAIN).coerceIn(0f, 1f)
            val tau = if (target > value) riseMs else fallMs
            value += (target - value) * (1f - exp(-stepMs / tau))
            return value
        }

        fun reset() {
            value = 0f
        }
    }

    /** The build sits a little higher than the average, which a stroke's dips would pull down. */
    private const val BUILD_GAIN = 1.4f

    /** Each motor's role. [first] is what Mirror copies. */
    fun motorRoles(model: Lovense.Model, pref: ToyPref, first: ToyRole): List<ToyRole> {
        val base = if (pref.role == ToyRole.Mirror) first.takeIf { it != ToyRole.Mirror } ?: ToyRole.Rhythm else pref.role
        if (!pref.split || model.motors.size < 2) return List(model.motors.size) { base }
        val second = if (base == ToyRole.Rhythm) ToyRole.Depth else ToyRole.Rhythm
        return model.motors.mapIndexed { index, motor ->
            when {
                motor.motion == "pump" -> ToyRole.Build
                index == 0 -> base
                motor.motion in MOVING -> if (base == ToyRole.Depth) ToyRole.Rhythm else ToyRole.Depth
                else -> second
            }
        }
    }

    /** Functions that move rather than buzz: they carry the depth of a stroke. */
    internal val MOVING = setOf("rotate", "thrust", "oscillate", "stroke", "fingers", "suction")

    /**
     * The level for each of the toy's motors (0-20): every one scaled to its own top, which is the
     * lower of the overall [ceiling] and the toy's own [ToyPref.max]. A toy that is off, or whose
     * person stopped, gets nothing.
     */
    fun levels(
        model: Lovense.Model,
        pref: ToyPref,
        signals: Signals,
        ceiling: Int,
        first: ToyRole,
        stopped: Boolean,
    ): IntArray {
        if (!pref.enabled || stopped) return IntArray(model.motors.size)
        val top = minOf(ceiling, pref.max ?: ceiling).coerceIn(0, Lovense.MAX_LEVEL)
        val roles = motorRoles(model, pref, first)
        return IntArray(model.motors.size) { levelFor(signals[roles[it]], top) }
    }
}
