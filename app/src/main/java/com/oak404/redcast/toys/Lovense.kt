package com.oak404.redcast.toys

/**
 * What each Lovense toy can do and the text it takes over Bluetooth:
 * `Vibrate:N;` (0-20), `Vibrate1:N;`/`Vibrate2:N;`, `Rotate:N;`,
 * `Air:Level:N;` (0-3) and `Mply:a:b:c;`, as buttplug.io drives them.
 * Ported from 404 Oak's Chronicle app (ToyLink.kt); the name pattern and
 * commands follow buttplug's Lovense protocol, whose licence is in
 * NOTICE-buttplug.txt at the top of this repository.
 *
 * Redcast drives one level for the whole toy, so every motor follows it.
 * Pure Kotlin (no Android), so the JVM tests run it as it is.
 */
object Lovense {
    const val MAX_LEVEL = 20
    const val NAME_PREFIX = "LVS-"

    /** One function of a toy. */
    data class Motor(val motion: String)

    /**
     * A toy model: how its functions go over the wire ([wire]: single, dual,
     * rotate, max, mply, stroker) and its motors in wire order.
     */
    data class Model(
        val key: String,
        val name: String,
        val types: List<String>,
        val names: List<String>,
        val wire: String,
        val motors: List<Motor>,
        val minFirmware: Int = 0,
        val zeroRange: Boolean = false,
    )

    private val VIBE = listOf(Motor("vibrate"))

    private fun vibe(key: String, name: String, types: List<String>, names: List<String>) =
        Model(key, name, types, names, "single", VIBE)

    private fun motors(vararg motions: String) = motions.map(::Motor)

    /** Longer names first: "lush anal" before "lush", "solace pro" before "solace". */
    val MODELS: List<Model> = listOf(
        vibe("lush-anal", "Lush Anal", listOf("AN"), listOf("lush anal")),
        vibe("lush-mini", "Lush Mini", listOf(), listOf("lush mini")),
        vibe("lush-4", "Lush 4", listOf("S"), listOf("lush 4", "lush4")),
        vibe("lush-3", "Lush 3", listOf("S"), listOf("lush 3", "lush3")),
        vibe("lush-2", "Lush 2", listOf("S"), listOf("lush")),
        vibe("ferri", "Ferri", listOf("X"), listOf("ferri")),
        Model("flexer", "Flexer", listOf("EI"), listOf(), "mply", motors("vibrate1", "vibrate2", "fingers"), minFirmware = 3),
        vibe("flexer", "Flexer", listOf("EI"), listOf("flexer")),
        vibe("hush-2", "Hush 2", listOf("Z"), listOf("hush")),
        Model("nora", "Nora", listOf("A", "C"), listOf("nora"), "rotate", motors("vibrate", "rotate")),
        vibe("domi-2", "Domi 2", listOf("W"), listOf("domi")),
        Model("gemini", "Gemini", listOf("N"), listOf("gemini"), "dual", motors("vibrate1", "vibrate2")),
        Model("spinel", "Spinel", listOf("WD"), listOf("spinel"), "dual", motors("vibrate", "thrust")),
        vibe("fizz", "Fizz", listOf("QB"), listOf("fizz")),
        Model("ridge", "Ridge", listOf("EL"), listOf("ridge"), "rotate", motors("vibrate", "rotate")),
        Model("dolce", "Dolce", listOf("J"), listOf("dolce", "quake"), "dual", motors("vibrate1", "vibrate2")),
        Model("velvo", "Velvo", listOf("CB"), listOf("velvo"), "rotate", motors("vibrate", "rotate")),
        vibe("ambi", "Ambi", listOf("L"), listOf("ambi")),
        vibe("mission-2", "Mission 2", listOf("V", "CA"), listOf("mission")),
        Model("lapis", "Lapis", listOf("U"), listOf("lapis"), "mply", motors("vibrate1", "vibrate2", "vibrate3")),
        Model("osci-3", "Osci 3", listOf("OC"), listOf("osci 3", "osci3"), "dual", motors("vibrate", "oscillate")),
        vibe("osci", "Osci", listOf("O"), listOf("osci")),
        Model("hyphy", "Hyphy", listOf("EB"), listOf("hyphy"), "dual", motors("vibrate1", "vibrate2")),
        Model("vulse", "Vulse", listOf("SD"), listOf("vulse"), "single", motors("thrust")),
        vibe("exomoon", "Exomoon", listOf(), listOf("exomoon")),
        Model("tenera-2", "Tenera 2", listOf("Q"), listOf("tenera"), "single", motors("suction")),
        Model("gravity", "Gravity", listOf("EA"), listOf("gravity"), "dual", motors("vibrate", "thrust")),
        Model("mini-sex-machine", "Mini Sex Machine", listOf("FS"), listOf("mini sex machine", "mini machine"), "single", motors("thrust")),
        Model("sex-machine", "Sex Machine", listOf("F"), listOf("sex machine", "machine"), "single", motors("thrust")),
        Model("max-2", "Max 2", listOf("B"), listOf("max"), "max", motors("vibrate", "pump")),
        Model("edge-2", "Edge 2", listOf("P"), listOf("edge"), "dual", motors("vibrate1", "vibrate2")),
        vibe("gush-2", "Gush 2", listOf("EZ", "ED"), listOf("gush")),
        Model("solace-pro", "Solace Pro", listOf("BA"), listOf("solace pro"), "stroker", motors("stroke")),
        vibe("diamo", "Diamo", listOf("R"), listOf("diamo")),
        Model("solace", "Solace", listOf("H"), listOf("solace"), "stroker", motors("stroke"), zeroRange = true),
        vibe("calor", "Calor", listOf("T"), listOf("calor")),
    )

    /** A toy we can't place still buzzes. */
    val UNKNOWN = vibe("", "Lovense toy", listOf(), listOf())

    /** The toy that answered `DeviceType;` with [type], or the one its name says. */
    fun modelFor(type: String, firmware: Int, name: String): Model {
        fun byType(kind: String, fw: Int) = MODELS.firstOrNull { model ->
            model.types.any { it.equals(kind, ignoreCase = true) } && fw >= model.minFirmware
        }
        val lower = name.lowercase()
        fun byName() = MODELS.firstOrNull { model -> model.minFirmware == 0 && model.names.any { lower.contains(it) } }
        if (type.isNotBlank()) {
            byType(type.trim(), firmware)?.let { typed ->
                // A Lush 4 answers `S` like every Lush: its name says which one.
                val named = byName()
                return if (named != null && named.wire == typed.wire && named.motors == typed.motors) named else typed
            }
        }
        // buttplug's `LVS-([A-Z]+)\d+`: the type letters are in the name.
        Regex("^LVS-([A-Z]+)\\d").find(name.trim())?.let { match -> byType(match.groupValues[1], 0)?.let { return it } }
        return byName() ?: UNKNOWN
    }

    /** The air pump runs 0-3: 0 only when asked for nothing. */
    internal fun pumpLevel(level: Int): Int =
        if (level <= 0) 0 else ((level.coerceAtMost(MAX_LEVEL) * 3 + MAX_LEVEL - 1) / MAX_LEVEL).coerceAtLeast(1)

    /** The text commands for one moment: [levels] (already capped) per motor. */
    fun commands(model: Model, levels: IntArray): List<String> {
        fun at(index: Int) = levels.getOrElse(index) { 0 }.coerceIn(0, MAX_LEVEL)
        return when (model.wire) {
            "dual" -> model.motors.indices.map { "Vibrate${it + 1}:${at(it)};" }
            "rotate", "max" -> model.motors.mapIndexed { index, motor ->
                when (motor.motion) {
                    "rotate" -> "Rotate:${at(index)};"
                    "pump" -> "Air:Level:${pumpLevel(at(index))};"
                    else -> "Vibrate:${at(index)};"
                }
            }
            "mply" -> listOf("Mply:${model.motors.indices.joinToString(":") { at(it).toString() }};")
            "stroker" -> {
                val speed = at(0)
                listOf("Mply:$speed:${if (speed == 0 && model.zeroRange) 0 else 20};")
            }
            else -> listOf("Vibrate:${at(0)};")
        }
    }

    /**
     * Each motor's level for one [level]: every vibrator follows it, and a toy
     * with no vibrator feels it through its main function. Rotation, the air
     * pump and the rest stay off, as Chronicle does when nothing names them.
     */
    fun motorLevels(model: Model, level: Int): IntArray {
        val vibrates = model.motors.any { it.motion.startsWith("vibrate") }
        return IntArray(model.motors.size) { index ->
            val motion = model.motors[index].motion
            if (motion.startsWith("vibrate") || (index == 0 && !vibrates)) level else 0
        }
    }

    /** What a command sets: a newer one replaces an older one still waiting. */
    fun slot(command: String): String =
        if (command.startsWith("Mply:")) "Mply" else command.substringBeforeLast(':')
}
