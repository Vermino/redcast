package com.oak404.redcast.data

import com.oak404.redcast.toys.ToyPref
import org.json.JSONObject

enum class AppTheme(val label: String) {
    System("System"),
    Light("Light"),
    Dark("Dark"),
    Amoled("AMOLED"),
    Midnight("Midnight"),
    Sunset("Sunset"),
    Forest("Forest"),
}

enum class VideoQuality(val label: String) {
    Auto("Auto"),
    Hd("HD"),
    Sd("SD"),
}

enum class FeedLayout(val label: String) {
    Grid("Grid"),
    Staggered("Staggered"),
    List("List"),
}

/** What a paired toy follows in the player. */
enum class ToyMode(val label: String) {
    Off("Off"),
    Sound("Sound"),
    Motion("Motion"),
}

/** How much the toy jumps with each sound: [amount] 0 is steady, 1 punchy. */
enum class ToyResponse(val label: String, val amount: Float) {
    Steady("Steady", 0f),
    Balanced("Balanced", 0.5f),
    Punchy("Punchy", 1f),
}

/** Which part of the frame counts when following motion. */
enum class MotionArea(val label: String) {
    Whole("Whole frame"),
    Center("Centre"),
}

/** Toy levels run 0-20; half power until the viewer says otherwise. */
const val TOY_MAX_LEVEL = 20
const val TOY_DEFAULT_CEILING = 10

data class Settings(
    val theme: AppTheme = AppTheme.System,
    val quality: VideoQuality = VideoQuality.Auto,
    val layout: FeedLayout = FeedLayout.Grid,
    val columns: Int = 3,
    val defaultTab: String = "Mix",
    val showPromoted: Boolean = true,
    val swipeToCurate: Boolean = true,
    val toyMode: ToyMode = ToyMode.Off,
    /** The most the toy is ever sent (1-20); a clip's loudest moment reaches it. */
    val toyCeiling: Int = TOY_DEFAULT_CEILING,
    val motionArea: MotionArea = MotionArea.Whole,
    val toyResponse: ToyResponse = ToyResponse.Balanced,
    /** Follow a clip's prepared vibe track when it has one. */
    val toyPrepared: Boolean = true,
    /** Dev builds: show the track, notes and feedback buttons over the player. */
    val toyDev: Boolean = false,
    /** With the toy on, the player only shows clips at least this long (0: any). */
    val toyMinClipSec: Int = 0,
    /** How each paired toy plays, by its Bluetooth address. */
    val toyPrefs: Map<String, ToyPref> = emptyMap(),
    val listDiscovery: Boolean = true,
    val checkForUpdates: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("theme", theme.name)
        .put("quality", quality.name)
        .put("layout", layout.name)
        .put("columns", columns)
        .put("defaultTab", defaultTab)
        .put("showPromoted", showPromoted)
        .put("swipeToCurate", swipeToCurate)
        .put("toyMode", toyMode.name)
        .put("toyCeiling", toyCeiling)
        .put("motionArea", motionArea.name)
        .put("toyResponse", toyResponse.name)
        .put("toyPrepared", toyPrepared)
        .put("toyDev", toyDev)
        .put("toyMinClipSec", toyMinClipSec)
        .put("toyPrefs", JSONObject().also { all -> toyPrefs.forEach { (address, pref) -> all.put(address, pref.toJson()) } })
        .put("listDiscovery", listDiscovery)
        .put("checkForUpdates", checkForUpdates)
}

internal fun settingsFrom(json: JSONObject): Settings {
    val defaults = Settings()
    return Settings(
        theme = enumOr(json.optString("theme"), defaults.theme),
        quality = enumOr(json.optString("quality"), defaults.quality),
        layout = enumOr(json.optString("layout"), defaults.layout),
        columns = json.optInt("columns", defaults.columns).coerceIn(2, 4),
        defaultTab = json.optString("defaultTab").ifEmpty { defaults.defaultTab },
        showPromoted = json.optBoolean("showPromoted", defaults.showPromoted),
        swipeToCurate = json.optBoolean("swipeToCurate", defaults.swipeToCurate),
        toyMode = enumOr(json.optString("toyMode"), defaults.toyMode),
        toyCeiling = json.optInt("toyCeiling", defaults.toyCeiling).coerceIn(1, TOY_MAX_LEVEL),
        motionArea = enumOr(json.optString("motionArea"), defaults.motionArea),
        toyResponse = enumOr(json.optString("toyResponse"), defaults.toyResponse),
        toyPrepared = json.optBoolean("toyPrepared", defaults.toyPrepared),
        toyDev = json.optBoolean("toyDev", defaults.toyDev),
        toyMinClipSec = json.optInt("toyMinClipSec", defaults.toyMinClipSec).takeIf { it in TOY_CLIP_LENGTHS } ?: 0,
        toyPrefs = json.optJSONObject("toyPrefs")?.let { all ->
            all.keys().asSequence().mapNotNull { address -> all.optJSONObject(address)?.let { address to ToyPref.from(it) } }.toMap()
        }.orEmpty(),
        listDiscovery = json.optBoolean("listDiscovery", defaults.listDiscovery),
        checkForUpdates = json.optBoolean("checkForUpdates", defaults.checkForUpdates),
    )
}

private inline fun <reified T : Enum<T>> enumOr(name: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: fallback

/** The file for this clip: Auto saves mobile data by taking SD on a metered connection. */
fun Gif.videoUrl(quality: VideoQuality, metered: Boolean): String = when (quality) {
    VideoQuality.Hd -> hdUrl
    VideoQuality.Sd -> sdUrl
    VideoQuality.Auto -> if (metered) sdUrl else hdUrl
}

/** Width over height, kept within limits so one odd clip can't swallow a whole column. */
val Gif.aspectRatio: Float
    get() = if (width > 0 && height > 0) (width.toFloat() / height).coerceIn(0.5f, 1.8f) else 9f / 16f

/** Newest first, with no repeats. */
internal fun <T> pushRecent(items: List<T>, item: T, limit: Int, same: (T, T) -> Boolean = { a, b -> a == b }): List<T> =
    (listOf(item) + items.filterNot { same(it, item) }).take(limit)

/** The clip lengths the toy setting offers, in seconds (0: any). */
val TOY_CLIP_LENGTHS = listOf(0, 15, 30, 45)
