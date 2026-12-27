package com.oak404.redcast

import com.oak404.redcast.data.AppTheme
import com.oak404.redcast.data.FeedLayout
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Visibility
import com.oak404.redcast.data.VideoQuality
import com.oak404.redcast.data.aspectRatio
import com.oak404.redcast.data.fitsScreen
import com.oak404.redcast.data.pushRecent
import com.oak404.redcast.data.settingsFrom
import com.oak404.redcast.data.videoUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {

    @Test
    fun viewingPreferencesSurviveBackupAndInvalidValuesFallBack() {
        val chosen = Settings(minimalControls = true, fillVideo = true, hideInLandscape = true,
            hideAfterSec = 0, tapToPause = true, startHidden = true,
            creatorVisibility = Visibility.Always, tagVisibility = Visibility.Never,
            timelineVisibility = Visibility.Always)
        assertEquals(chosen, settingsFrom(chosen.toJson()))
        assertEquals(Settings(), settingsFrom(JSONObject().put("hideAfterSec", -2).put("tagVisibility", "invalid")))
        assertEquals(3, settingsFrom(JSONObject()).hideAfterSec)
        assertTrue(Visibility.Always.shown(false))
        assertFalse(Visibility.Controls.shown(false))
        assertTrue(Visibility.Controls.shown(true))
        assertFalse(Visibility.Never.shown(true))
    }

    private fun clip(width: Int = 0, height: Int = 0) =
        Gif("a", "user", "https://m/a.mp4", "https://m/a-mobile.mp4", "", "", 10.0, emptyList(), width, height)

    @Test
    fun oldBackupsDefaultTo25PercentDiscoveryAndKeepCustomValuesInRange() {
        assertEquals(25, settingsFrom(JSONObject()).discovery)
        assertEquals(100, settingsFrom(JSONObject().put("discovery", 150)).discovery)
        assertEquals(0, settingsFrom(JSONObject().put("discovery", -10)).discovery)
        assertEquals(45, settingsFrom(Settings(discovery = 45).toJson()).discovery)
    }

    @Test
    fun settingsSurviveASaveAndRead() {
        val settings = Settings(AppTheme.Forest, VideoQuality.Sd, FeedLayout.Staggered, 4, "Liked")
        assertEquals(settings, settingsFrom(JSONObject(settings.toJson().toString())))
    }

    @Test
    fun playbackModePersistsAndUnknownValuesKeepTheOldDefault() {
        assertTrue(settingsFrom(JSONObject()).autoscroll)
        assertTrue(settingsFrom(JSONObject().put("autoscroll", "false")).autoscroll)
        for (advance in listOf(true, false)) {
            val settings = Settings(autoscroll = advance)
            assertEquals(settings, settingsFrom(JSONObject(settings.toJson().toString())))
        }
    }

    @Test
    fun matchingTheScreenIsSavedAndOffByDefault() {
        assertFalse(Settings().matchOrientation)
        val on = Settings(matchOrientation = true)
        assertEquals(on, settingsFrom(JSONObject(on.toJson().toString())))
    }

    @Test
    fun uprightClipsSuitPortraitWideOnesLandscapeAndSquareOnesBoth() {
        assertTrue(clip(1080, 1920).fitsScreen(portrait = true))
        assertFalse(clip(1080, 1920).fitsScreen(portrait = false))
        assertTrue(clip(1920, 1080).fitsScreen(portrait = false))
        assertFalse(clip(1920, 1080).fitsScreen(portrait = true))
        assertTrue(clip(720, 720).fitsScreen(portrait = true) && clip(720, 720).fitsScreen(portrait = false))
        // A clip of unknown size isn't left out.
        assertTrue(clip().fitsScreen(portrait = true) && clip().fitsScreen(portrait = false))
    }

    @Test
    fun unknownOrOutOfRangeSettingsFallBack() {
        val read = settingsFrom(JSONObject().put("theme", "Neon").put("columns", 9))
        assertEquals(AppTheme.System, read.theme)
        assertEquals(4, read.columns)
    }

    @Test
    fun autoPicksSdOnlyOnMeteredConnections() {
        assertEquals(clip().hdUrl, clip().videoUrl(VideoQuality.Auto, metered = false))
        assertEquals(clip().sdUrl, clip().videoUrl(VideoQuality.Auto, metered = true))
    }

    @Test
    fun aFixedQualityIgnoresTheConnection() {
        assertEquals(clip().hdUrl, clip().videoUrl(VideoQuality.Hd, metered = true))
        assertEquals(clip().sdUrl, clip().videoUrl(VideoQuality.Sd, metered = false))
    }

    @Test
    fun recentsMoveRepeatsToTheFrontAndStayCapped() {
        assertEquals(listOf("b", "a", "c"), pushRecent(listOf("a", "b", "c"), "b", 5))
        assertEquals(listOf("d", "a"), pushRecent(listOf("a", "b", "c"), "d", 2))
    }

    @Test
    fun aspectRatioHasASaneDefaultAndLimits() {
        assertEquals(9f / 16f, clip().aspectRatio, 0.001f)
        assertEquals(1.8f, clip(1000, 100).aspectRatio, 0.001f)
        assertEquals(0.5f, clip(100, 1000).aspectRatio, 0.001f)
    }
}
