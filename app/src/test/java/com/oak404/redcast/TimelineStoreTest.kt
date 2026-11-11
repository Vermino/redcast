package com.oak404.redcast

import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.TOY_DEFAULT_LEAD_MS
import com.oak404.redcast.data.TOY_MAX_LEAD_MS
import com.oak404.redcast.data.settingsFrom
import com.oak404.redcast.sync.MotionTimeline
import com.oak404.redcast.sync.TimelineStore
import com.oak404.redcast.sync.ToySync
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TimelineStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun timeline(steps: Int = 200, bpm: Int? = 96) = MotionTimeline(FloatArray(steps) { (it % 11) / 10f }, bpm)

    @Test
    fun aTimelineComesBackAsItWent() {
        val store = TimelineStore(folder.root)
        val made = timeline()
        store.write("someclip/Whole", made)

        val read = store.read("someclip/Whole")!!

        assertEquals(96, read.bpm)
        assertEquals(made.levels.size, read.levels.size)
        // A level a byte: within half a 255th.
        for (i in made.levels.indices) assertEquals(made.levels[i], read.levels[i], 0.003f)
        assertNull(store.read("someclip/Center"))
    }

    @Test
    fun noRhythmStaysNoRhythm() {
        val store = TimelineStore(folder.root)
        store.write("still", timeline(bpm = null))
        assertNull(store.read("still")!!.bpm)
    }

    @Test
    fun aDamagedFileIsReadAgainNotTrusted() {
        val store = TimelineStore(folder.root)
        store.write("clip", timeline())
        val file = folder.root.listFiles()!!.single()
        file.writeBytes(file.readBytes().copyOf(20))

        assertNull(store.read("clip"))
        assertEquals(0, folder.root.listFiles()!!.size)
    }

    @Test
    fun onlyTheMostRecentAreKept() {
        val store = TimelineStore(folder.root, keep = 3)
        for (i in 1..5) {
            store.write("clip$i", timeline())
            // Apart in time, as real clips are; file times can be as coarse as a second.
            folder.root.listFiles()!!.forEach { if (it.name.startsWith("clip$i")) it.setLastModified(1_000_000L * i) }
        }
        store.write("clip6", timeline())

        assertEquals(3, folder.root.listFiles()!!.size)
        assertNull(store.read("clip1"))
        assertNotNull(store.read("clip6"))
    }

    @Test
    fun timelinesFromAnOlderReaderAreClearedOut() {
        File(folder.root, "oldclip_Whole.v1.tl").writeBytes(ByteArray(40))
        val store = TimelineStore(folder.root)
        store.write("clip", timeline())
        assertEquals(listOf("clip.v${MotionTimeline.READER_VERSION}.tl"), folder.root.list()!!.toList())
    }

    @Test
    fun theLeadIsKeptAndKeptInRange() {
        val settings = Settings(toyLeadMs = 225, toyCastLeadMs = 50)
        val back = settingsFrom(JSONObject(settings.toJson().toString()))
        assertEquals(225, back.toyLeadMs)
        assertEquals(50, back.toyCastLeadMs)
        assertEquals(TOY_DEFAULT_LEAD_MS, settingsFrom(JSONObject()).toyLeadMs)
        assertEquals(TOY_MAX_LEAD_MS, settingsFrom(JSONObject().put("toyLeadMs", 5_000)).toyLeadMs)
        assertEquals(0, settingsFrom(JSONObject().put("toyCastLeadMs", -40)).toyCastLeadMs)
        // The phone and the TV each have their own.
        assertEquals(225L, ToySync.leadMs(settings, casting = false))
        assertEquals(50L, ToySync.leadMs(settings, casting = true))
    }

    @Test
    fun aTrackIsReadAheadByTheLead() {
        // A step up at 2 s: read 150 ms ahead, the toy is told just before the picture gets there.
        val track = MotionTimeline(FloatArray(100) { if (it >= 40) 1f else 0f }, null)
        assertEquals(0f, track.intensityAt(1_900), 0f)
        assertEquals(1f, track.intensityAt(1_900 + 150), 0f)
    }
}
