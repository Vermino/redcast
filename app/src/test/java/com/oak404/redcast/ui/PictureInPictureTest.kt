package com.oak404.redcast.ui

import android.graphics.Rect
import android.util.Rational
import com.oak404.redcast.data.Gif
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When the player may shrink into a window, and what shape that window is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PictureInPictureTest {

    private val playing = PipState(
        allowed = true,
        casting = false,
        updateOffered = false,
        clip = Gif("a", "u", "", "", "", "", 5.0, emptyList()),
        playing = true,
        hasNext = true,
    )

    @Test
    fun onlyAPlayingClipOnThePhoneShrinksIntoAWindow() {
        assertTrue(playing.mayEnter)
        assertTrue(playing.copy(hasNext = false).mayEnter)
        assertFalse("switched off", playing.copy(allowed = false).mayEnter)
        assertFalse("casting", playing.copy(casting = true).mayEnter)
        assertFalse("an update is offered", playing.copy(updateOffered = true).mayEnter)
        assertFalse("no clip yet", playing.copy(clip = null).mayEnter)
        assertFalse("paused", playing.copy(playing = false).mayEnter)
    }

    @Test
    fun theWindowTakesTheShapeOfTheClip() {
        assertEquals(Rational(1080, 1920), windowShape(1080, 1920))
        assertEquals(Rational(1920, 1080), windowShape(1920, 1080))
        assertEquals(Rational(1, 1), windowShape(720, 720))
    }

    @Test
    fun aVeryLongOrTallClipIsKeptWithinWhatAndroidTakes() {
        for ((width, height) in listOf(4000 to 400, 400 to 4000, 239 to 100, 100 to 239, Int.MAX_VALUE to 1)) {
            val shape = windowShape(width, height).toFloat()
            assertTrue("$width x $height gave $shape", shape >= 1 / 2.39f && shape <= 2.39f)
        }
        assertTrue(windowShape(4000, 400).toFloat() > 2f)
        assertTrue(windowShape(400, 4000).toFloat() < 0.5f)
    }

    @Test
    fun aClipOfUnknownSizeGetsAnUprightWindow() {
        assertEquals(Rational(9, 16), windowShape(0, 0))
        assertEquals(Rational(9, 16), windowShape(1080, 0))
        assertEquals(Rational(9, 16), windowShape(-1, 1920))
    }

    @Test
    fun theWindowGrowsOutOfWhereTheClipIs() {
        // A wide clip across an upright screen, and an upright one in the middle of a wide screen.
        assertEquals(Rect(0, 896, 1080, 1504), fittedBounds(1080, 2400, Rational(135, 76)))
        assertEquals(Rect(896, 0, 1504, 1080), fittedBounds(2400, 1080, Rational(76, 135)))
        assertEquals(Rect(0, 0, 1080, 1920), fittedBounds(1080, 1920, Rational(9, 16)))
    }
}
