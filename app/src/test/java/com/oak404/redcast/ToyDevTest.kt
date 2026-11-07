package com.oak404.redcast

import com.oak404.redcast.sync.ClipNotes
import com.oak404.redcast.sync.FeedbackEntry
import com.oak404.redcast.sync.clock
import com.oak404.redcast.sync.feedbackReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToyDevTest {

    private fun entry(gif: String, pos: Long, label: String, note: String = "") =
        FeedbackEntry(gif, "pumpjav", pos, label, 6, 10, 0.62f, "Prepared", 180, note)

    @Test
    fun reportGroupsByClipWithMomentAndLevels() {
        val report = feedbackReport(
            listOf(entry("a", 12_300, "Too strong"), entry("b", 61_000, "Good"), entry("a", 15_000, "Note", "should stop here")),
            "1.2-toys.20",
        )
        assertTrue(report.startsWith("Redcast toy feedback, build 1.2-toys.20"))
        val a = report.indexOf("pumpjav (a)")
        assertTrue(a >= 0 && a < report.indexOf("pumpjav (b)"))
        assertTrue(report.contains("- 0:12 Too strong | toy 6/10, track 6.2/10, Prepared 180/min\n"))
        assertTrue(report.contains("- 0:15 Note | toy 6/10, track 6.2/10, Prepared 180/min | \"should stop here\"\n"))
        assertTrue(report.contains("- 1:01 Good"))
    }

    @Test
    fun entriesSurviveJson() {
        val e = entry("a", 5_000, "Off-beat", "x").copy(intensity = null, bpm = null, source = null)
        assertEquals(e, FeedbackEntry.from(e.toJson()))
    }

    @Test
    fun clockFormats() {
        assertEquals("0:00", clock(-5))
        assertEquals("1:05", clock(65_999))
    }

    @Test
    fun bundledNotesParseAndCoverTheFourRatedClips() {
        val notes = ClipNotes.parse(File("src/main/assets/vibenotes.json").readText())
        listOf("turquoiseeverycero", "enormousacceptableamericankestrel", "lightsteelbluevengefulsloth", "smallanchoredgrackle")
            .forEach { assertTrue(it, notes[it]!!.expect.isNotBlank() && notes[it]!!.earlier.isNotBlank()) }
    }
}
