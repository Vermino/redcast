package com.oak404.redcast

import com.oak404.redcast.sync.PreparedTracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreparedTracksTest {

    @Test
    fun readsTracksAtTheTimelineStep() {
        val tracks = PreparedTracks.parse(
            """{"v":1,"tracks":{
                "a":{"step":50,"bpm":96,"levels":[0,50,100,120]},
                "b":{"step":50,"bpm":null,"levels":[10]},
                "c":{"step":100,"bpm":60,"levels":[10,20]},
                "d":{"step":50,"bpm":60,"levels":[]}}}""",
        )
        assertEquals(setOf("a", "b"), tracks.keys)
        val a = tracks.getValue("a")
        assertEquals(96, a.bpm)
        assertEquals(0.5f, a.intensityAt(50), 1e-4f)
        // Halfway between steps is halfway between levels; over 100 is capped.
        assertEquals(0.75f, a.intensityAt(75), 1e-4f)
        assertEquals(1f, a.intensityAt(150), 1e-4f)
        assertNull(tracks.getValue("b").bpm)
    }

    @Test
    fun readsTheTestListWithItsBuildTime() {
        val gif = """{"id":"x","userName":"u","type":1,"gallery":null,"urls":{"hd":"h","sd":"s"}}"""
        val image = """{"id":"y","type":2,"urls":{"hd":"h"}}"""
        val list = PreparedTracks {
            """{"built":42,"tracks":{},"testList":{"name":"Toy test","gifs":[$gif,$image]}}"""
        }.testList!!
        assertEquals("Toy test", list.name)
        assertEquals(listOf("x"), list.gifs.map { it.id })
        assertEquals(42L, list.built)
        assertNull(PreparedTracks { """{"tracks":{}}""" }.testList)
    }

    @Test
    fun aMissingOrBrokenFileMeansNoTracks() {
        assertEquals(0, PreparedTracks { null }.size)
        assertEquals(0, PreparedTracks { "not json" }.size)
        assertNull(PreparedTracks { """{"tracks":{}}""" }["a"])
    }
}
