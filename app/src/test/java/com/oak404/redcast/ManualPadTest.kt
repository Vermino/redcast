package com.oak404.redcast

import com.oak404.redcast.data.Taste
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.ManualPad
import com.oak404.redcast.toys.Signals
import com.oak404.redcast.toys.ToyMix
import com.oak404.redcast.toys.ToyPref
import com.oak404.redcast.toys.ToyRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualPadTest {

    private fun model(key: String) = Lovense.MODELS.first { it.key == key }

    @Test
    fun aFingerDrivesItsLaneAndLiftingStopsIt() {
        val pad = ManualPad()
        pad.touch(0, 0.7f)
        assertEquals(Signals(0.7f, 0f, 0.7f), pad.sample(0))
        pad.touch(1, 0.4f)
        assertEquals(Signals(0.7f, 0.4f, 0.7f), pad.sample(50))
        pad.touch(0, null)
        assertEquals(Signals(0f, 0.4f, 0f), pad.sample(100))
        pad.touch(1, null)
        assertEquals(Signals.ZERO, pad.sample(150))
    }

    @Test
    fun holdKeepsTheLevelAfterLiftingAndTurningItOffLetsGo() {
        val pad = ManualPad()
        pad.hold = true
        pad.touch(0, 0.6f)
        pad.sample(0)
        pad.touch(0, null)
        assertEquals(0.6f, pad.sample(50).rhythm)
        pad.hold = false
        assertEquals(0f, pad.sample(100).rhythm)
    }

    @Test
    fun loopRepeatsWhatWasDrawnOnceEveryFingerIsUp() {
        val pad = ManualPad(loopMs = 1_000)
        // A ramp up over 200 ms, sampled every 50 ms.
        listOf(0.2f, 0.4f, 0.6f, 0.8f, 1f).forEachIndexed { i, level ->
            pad.touch(0, level)
            pad.sample(i * 50L)
        }
        pad.touch(0, null)
        assertTrue(pad.canLoop)
        // Without loop, lifting is still.
        assertEquals(0f, pad.sample(250).rhythm)
        pad.loop = true
        // The drawing is 200 ms long and starts over from when the finger lifted (t=250).
        assertEquals(0.2f, pad.sample(250).rhythm)
        assertEquals(0.6f, pad.sample(350).rhythm)
        assertEquals(0.2f, pad.sample(450).rhythm)
        // A finger back down is live again.
        pad.touch(0, 0.3f)
        assertEquals(0.3f, pad.sample(500).rhythm)
    }

    @Test
    fun loopOnlyKeepsTheLastFewSecondsAndClearForgetsEverything() {
        val pad = ManualPad(loopMs = 100)
        pad.touch(0, 0.9f)
        pad.sample(0)
        pad.touch(0, 0.1f)
        for (t in 500L..600L step 50) pad.sample(t)
        pad.touch(0, null)
        pad.loop = true
        // The early 0.9 fell out of the window.
        for (t in 650L..900L step 50) assertEquals(0.1f, pad.sample(t).rhythm)
        pad.hold = true
        pad.clear()
        assertFalse(pad.canLoop)
        assertFalse(pad.loop)
        assertEquals(Signals.ZERO, pad.sample(1_000))
    }

    @Test
    fun aLevelIsFullAtTheTopAndOffAtTheBottom() {
        assertEquals(1f, ManualPad.levelAt(0f, 400f))
        assertEquals(0.5f, ManualPad.levelAt(200f, 400f))
        assertEquals(0f, ManualPad.levelAt(400f, 400f))
        assertEquals(1f, ManualPad.levelAt(-30f, 400f))
        assertEquals(0f, ManualPad.levelAt(10f, 0f))
    }

    @Test
    fun lanesFollowWhatTheToysCanDo() {
        // Nothing connected, or a plain vibrator: one power lane.
        assertEquals(listOf("Power"), ManualPad.lanesFor(emptyList()).map { it.label })
        assertEquals(listOf("Power"), ManualPad.lanesFor(listOf(model("lush-3") to ToyPref())).map { it.label })
        // A stroker on its own is one lane, named for what it does.
        assertEquals(listOf("Stroke"), ManualPad.lanesFor(listOf(model("solace") to ToyPref())).map { it.label })
        // Vibration plus thrust: power and stroke.
        val both = ManualPad.lanesFor(listOf(model("gravity") to ToyPref()))
        assertEquals(listOf("Power", "Stroke"), both.map { it.label })
        assertEquals(listOf(ToyRole.Rhythm, ToyRole.Depth), both.map { it.signal })
        // Vibration plus rotation.
        assertEquals(listOf("Power", "Rotate"), ManualPad.lanesFor(listOf(model("nora") to ToyPref())).map { it.label })
        // Two vibrators split: the second gets its own lane.
        assertEquals(listOf("Power", "Second"), ManualPad.lanesFor(listOf(model("edge-2") to ToyPref())).map { it.label })
        // Unsplit, or switched off, it is back to one.
        assertEquals(listOf("Power"), ManualPad.lanesFor(listOf(model("edge-2") to ToyPref(split = false))).map { it.label })
        assertEquals(listOf("Power"), ManualPad.lanesFor(listOf(model("gravity") to ToyPref(enabled = false))).map { it.label })
    }

    @Test
    fun theLanesReachTheMotorsTheyAreNamedFor() {
        val gravity = model("gravity")
        val levels = ToyMix.levels(gravity, ToyPref(), Signals(rhythm = 1f, depth = 0.5f, build = 1f), 10, ToyRole.Rhythm, stopped = false)
        // Vibration takes the power lane at the ceiling; thrust takes the second lane.
        assertEquals(listOf(10, 5), levels.toList())
    }

    @Test
    fun myMixChipsAreTheViewersOwnTagsNotTheSitesTrending() {
        val popular = listOf("Trending A", "Trending B", "Hidden")
        val fresh = Taste(hiddenTags = setOf("Hidden"))
        // Nothing learned yet: the site's tags, as suggestions only.
        assertEquals(listOf("Trending A", "Trending B"), fresh.mixChips(popular).suggested)

        val learned = fresh.copy(
            tagScores = mapOf("Beach" to 9.0, "Blonde" to 3.0, "Skipped" to -2.0, "Pinned" to 5.0, "Hidden" to 8.0),
            pinnedTags = listOf("Pinned"),
            mutedWords = setOf("blonde"),
        )
        val chips = learned.mixChips(popular)
        assertEquals(listOf("Pinned"), chips.pinned)
        // Strongest first; nothing pinned twice, hidden, muted or disliked.
        assertEquals(listOf("Beach"), chips.learned)
        assertTrue(chips.suggested.isEmpty())
    }
}
