package com.oak404.redcast

import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.settingsFrom
import com.oak404.redcast.sync.FeedbackEntry
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.Signals
import com.oak404.redcast.toys.ToyGovernor
import com.oak404.redcast.toys.ToyMix
import com.oak404.redcast.toys.ToyOwner
import com.oak404.redcast.toys.ToyPref
import com.oak404.redcast.toys.ToyRole
import com.oak404.redcast.ui.perToyLevels
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToyMixTest {

    private fun model(key: String) = Lovense.MODELS.first { it.key == key }
    private val lush = Lovense.UNKNOWN
    private val nora = model("nora")
    private val max = model("max-2")
    private val edge = model("edge-2")

    @Test
    fun depthDropsTheLightPartOfAStroke() {
        assertEquals(0f, ToyMix.depthOf(0.3f), 0f)
        assertEquals(0f, ToyMix.depthOf(Float.NaN), 0f)
        assertEquals(1f, ToyMix.depthOf(1f), 1e-6f)
        assertTrue(ToyMix.depthOf(0.7f) < 0.7f)
    }

    @Test
    fun buildSwellsSlowlyAndFallsSlower() {
        val build = ToyMix.Build()
        var level = 0f
        repeat(20) { level = build.next(1f, 50) } // one second of full strokes
        assertTrue("climbs only a little in a second: $level", level in 0.1f..0.5f)
        repeat(600) { level = build.next(1f, 50) } // half a minute in, it has caught up
        assertEquals(1f, level, 0.05f)
        repeat(20) { level = build.next(0f, 50) }
        assertTrue("still high a second after it stops: $level", level > 0.8f)
        build.reset()
        assertEquals(0f, build.next(0f, 50), 0f)
    }

    @Test
    fun aToysOwnStrengthNeverPassesTheOverall() {
        val full = Signals.of(1f)
        assertArrayEquals(intArrayOf(10), ToyMix.levels(lush, ToyPref(), full, 10, ToyRole.Rhythm, false))
        assertArrayEquals(intArrayOf(4), ToyMix.levels(lush, ToyPref(max = 4), full, 10, ToyRole.Rhythm, false))
        assertArrayEquals(intArrayOf(6), ToyMix.levels(lush, ToyPref(max = 15), full, 6, ToyRole.Rhythm, false))
    }

    @Test
    fun offOrStoppedToysGetNothing() {
        val full = Signals.of(1f)
        assertArrayEquals(intArrayOf(0, 0), ToyMix.levels(nora, ToyPref(enabled = false), full, 10, ToyRole.Rhythm, false))
        assertArrayEquals(intArrayOf(0, 0), ToyMix.levels(nora, ToyPref(owner = ToyOwner.Partner), full, 10, ToyRole.Rhythm, true))
    }

    @Test
    fun eachRoleFollowsItsOwnSignal() {
        val signals = Signals(rhythm = 1f, depth = 0.5f, build = 0.2f)
        assertArrayEquals(intArrayOf(10), ToyMix.levels(lush, ToyPref(role = ToyRole.Rhythm), signals, 10, ToyRole.Rhythm, false))
        assertArrayEquals(intArrayOf(5), ToyMix.levels(lush, ToyPref(role = ToyRole.Depth), signals, 10, ToyRole.Rhythm, false))
        assertArrayEquals(intArrayOf(2), ToyMix.levels(lush, ToyPref(role = ToyRole.Build), signals, 10, ToyRole.Rhythm, false))
        // Mirror copies the first toy, and never itself.
        assertArrayEquals(intArrayOf(2), ToyMix.levels(lush, ToyPref(role = ToyRole.Mirror), signals, 10, ToyRole.Build, false))
        assertArrayEquals(intArrayOf(10), ToyMix.levels(lush, ToyPref(role = ToyRole.Mirror), signals, 10, ToyRole.Mirror, false))
    }

    @Test
    fun splitMotorsGetTheirOwnParts() {
        assertEquals(listOf(ToyRole.Rhythm, ToyRole.Depth), ToyMix.motorRoles(nora, ToyPref(), ToyRole.Rhythm))
        assertEquals(listOf(ToyRole.Depth, ToyRole.Rhythm), ToyMix.motorRoles(nora, ToyPref(role = ToyRole.Depth), ToyRole.Rhythm))
        assertEquals(listOf(ToyRole.Rhythm, ToyRole.Build), ToyMix.motorRoles(max, ToyPref(), ToyRole.Rhythm))
        assertEquals(listOf(ToyRole.Rhythm, ToyRole.Depth), ToyMix.motorRoles(edge, ToyPref(), ToyRole.Rhythm))
        assertEquals(listOf(ToyRole.Rhythm, ToyRole.Rhythm), ToyMix.motorRoles(nora, ToyPref(split = false), ToyRole.Rhythm))
    }

    @Test
    fun theGovernorHandsEveryChangeToTheMixAndZeroOnStop() {
        val clock = FakeScheduler()
        val mixed = ArrayList<Signals>()
        val governor = ToyGovernor(clock, { clock.now }, { 10 }, {}, mix = { mixed += it })
        governor.start()
        governor.feed(Signals(1f, 0.5f, 0.2f))
        clock.advance(200)
        assertEquals(Signals(1f, 0.5f, 0.2f), mixed.last())
        governor.stopByYou()
        assertEquals(Signals.ZERO, mixed.last())
    }

    @Test
    fun toyPrefsSurviveASaveAndRead() {
        val settings = Settings(
            toyPrefs = mapOf(
                "AA:BB" to ToyPref(max = 6, role = ToyRole.Depth, owner = ToyOwner.Partner, split = false),
                "CC:DD" to ToyPref(enabled = false),
            ),
        )
        assertEquals(settings.toyPrefs, settingsFrom(JSONObject(settings.toJson().toString())).toyPrefs)
        assertEquals(emptyMap<String, ToyPref>(), settingsFrom(JSONObject()).toyPrefs)
    }

    @Test
    fun feedbackNamesEachToysLevels() {
        assertEquals("", perToyLevels(mapOf("x" to intArrayOf(5)), emptyList()))
        assertEquals("Nora 5/2 · AA:BB 3", perToyLevels(
            linkedMapOf("n" to intArrayOf(5, 2), "AA:BB" to intArrayOf(3)),
            listOf(com.oak404.redcast.toys.ToyInfo("n", "LVS-Nora", "nora", "Nora", "connected", null)),
        ))
        val entry = FeedbackEntry("g", "c", 0, "Good", 5, 10, 0.5f, null, null, toys = "Nora 5/2")
        assertEquals(entry, FeedbackEntry.from(JSONObject(entry.toJson().toString())))
    }
}
