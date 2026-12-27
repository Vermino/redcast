package com.oak404.redcast.data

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

enum class Visibility(val label: String) {
    Always("Always"), Controls("With controls"), Never("Never");

    fun shown(controls: Boolean) = this == Always || this == Controls && controls
}

data class Settings(
    val theme: AppTheme = AppTheme.System,
    val quality: VideoQuality = VideoQuality.Auto,
    val layout: FeedLayout = FeedLayout.Grid,
    val columns: Int = 3,
    val defaultTab: String = "Mix",
    val showPromoted: Boolean = true,
    val listDiscovery: Boolean = true,
    val checkForUpdates: Boolean = true,
    /** Only clips that suit how the screen is held, in the gallery and the player alike. */
    val matchOrientation: Boolean = false,
    val levelAudio: Boolean = true,
    /** Advance to the next clip instead of repeating the current one. */
    val autoscroll: Boolean = true,
    val pictureInPicture: Boolean = true,
    /** Shortest clip to show, in seconds; 0 for any. */
    val minClipSec: Int = 0,
    /** Longest clip to show, in seconds; 0 for any. */
    val maxClipSec: Int = 0,
    /** Columns while the screen is on its side; [columns] is for upright. */
    val landscapeColumns: Int = 4,
    /** Leaves out silent clips. */
    val soundOnly: Boolean = false,
    val hideAfterSec: Int = 3,
    val tapToPause: Boolean = false,
    val minimalControls: Boolean = false,
    val fillVideo: Boolean = false,
    val hideInLandscape: Boolean = false,
    val startHidden: Boolean = false,
    val creatorVisibility: Visibility = Visibility.Controls,
    val tagVisibility: Visibility = Visibility.Controls,
    val timelineVisibility: Visibility = Visibility.Controls,
    /** Preferred share of adjacent interests and new discoveries, as a percentage. */
    val discovery: Int = 25,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("theme", theme.name)
        .put("quality", quality.name)
        .put("layout", layout.name)
        .put("columns", columns)
        .put("landscapeColumns", landscapeColumns)
        .put("defaultTab", defaultTab)
        .put("showPromoted", showPromoted)
        .put("listDiscovery", listDiscovery)
        .put("checkForUpdates", checkForUpdates)
        .put("matchOrientation", matchOrientation)
        .put("levelAudio", levelAudio)
        .put("autoscroll", autoscroll)
        .put("pictureInPicture", pictureInPicture)
        .put("minClipSec", minClipSec)
        .put("maxClipSec", maxClipSec)
        .put("soundOnly", soundOnly)
        .put("hideAfterSec", hideAfterSec)
        .put("tapToPause", tapToPause)
        .put("minimalControls", minimalControls)
        .put("fillVideo", fillVideo)
        .put("hideInLandscape", hideInLandscape)
        .put("startHidden", startHidden)
        .put("creatorVisibility", creatorVisibility.name)
        .put("tagVisibility", tagVisibility.name)
        .put("timelineVisibility", timelineVisibility.name)
        .put("discovery", discovery)

    companion object {
        val TIMEOUTS = listOf(0, 2, 3, 5, 10)

        /** The column counts Settings offers for a screen on its side. */
        val LANDSCAPE_COLUMNS = 3..6

        /** The lengths Settings offers, in seconds; 0 is "any". */
        val MIN_CLIP_CHOICES = listOf(0, 5, 10, 15, 30, 45)
        val MAX_CLIP_CHOICES = listOf(0, 10, 15, 30, 60, 120)
    }
}

internal fun settingsFrom(json: JSONObject): Settings {
    val defaults = Settings()
    return Settings(
        theme = enumOr(json.optString("theme"), defaults.theme),
        quality = enumOr(json.optString("quality"), defaults.quality),
        layout = enumOr(json.optString("layout"), defaults.layout),
        columns = json.optInt("columns", defaults.columns).coerceIn(2, 4),
        landscapeColumns = json.optInt("landscapeColumns", defaults.landscapeColumns).coerceIn(Settings.LANDSCAPE_COLUMNS),
        defaultTab = json.optString("defaultTab").ifEmpty { defaults.defaultTab },
        showPromoted = json.optBoolean("showPromoted", defaults.showPromoted),
        listDiscovery = json.optBoolean("listDiscovery", defaults.listDiscovery),
        checkForUpdates = json.optBoolean("checkForUpdates", defaults.checkForUpdates),
        matchOrientation = json.optBoolean("matchOrientation", defaults.matchOrientation),
        levelAudio = json.optBoolean("levelAudio", defaults.levelAudio),
        autoscroll = json.opt("autoscroll") as? Boolean ?: defaults.autoscroll,
        pictureInPicture = json.optBoolean("pictureInPicture", defaults.pictureInPicture),
        soundOnly = json.optBoolean("soundOnly", defaults.soundOnly),
        hideAfterSec = json.optInt("hideAfterSec", -1).takeIf { it in Settings.TIMEOUTS } ?: defaults.hideAfterSec,
        tapToPause = json.optBoolean("tapToPause", defaults.tapToPause),
        minimalControls = json.optBoolean("minimalControls", defaults.minimalControls),
        fillVideo = json.optBoolean("fillVideo", defaults.fillVideo),
        hideInLandscape = json.optBoolean("hideInLandscape", defaults.hideInLandscape),
        startHidden = json.optBoolean("startHidden", defaults.startHidden),
        creatorVisibility = enumOr(json.optString("creatorVisibility"), defaults.creatorVisibility),
        tagVisibility = enumOr(json.optString("tagVisibility"), defaults.tagVisibility),
        timelineVisibility = enumOr(json.optString("timelineVisibility"), defaults.timelineVisibility),
        discovery = json.optInt("discovery", defaults.discovery).coerceIn(0, 100),
    ).let { loaded ->
        val min = json.optInt("minClipSec", defaults.minClipSec).coerceAtLeast(0)
        // A cap below the minimum would show nothing at all, so it goes.
        val max = json.optInt("maxClipSec", defaults.maxClipSec).coerceAtLeast(0).takeIf { it == 0 || it >= min } ?: 0
        loaded.copy(minClipSec = min, maxClipSec = max)
    }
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

/**
 * Whether this clip suits a screen held this way: upright clips for portrait, wide ones for
 * landscape. Square clips suit both, and so does a clip whose size isn't known.
 */
fun Gif.fitsScreen(portrait: Boolean): Boolean {
    if (width <= 0 || height <= 0) return true
    return if (portrait) width <= height else width >= height
}

/** Newest first, with no repeats. */
internal fun <T> pushRecent(items: List<T>, item: T, limit: Int, same: (T, T) -> Boolean = { a, b -> a == b }): List<T> =
    (listOf(item) + items.filterNot { same(it, item) }).take(limit)
