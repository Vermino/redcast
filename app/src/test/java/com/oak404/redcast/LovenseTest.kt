package com.oak404.redcast

import com.oak404.redcast.toys.Lovense
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LovenseTest {

    @Test
    fun aToyIsKnownByItsTypeAnswerOrItsName() {
        assertEquals("Lush 3", Lovense.modelFor("S", 0, "LVS-Lush3").name)
        // A bare `S` answer takes the first Lush in the table, as Chronicle does.
        assertEquals("Lush 4", Lovense.modelFor("S", 0, "LVS-S001").name)
        assertEquals("Edge 2", Lovense.modelFor("", 0, "LVS-P36").name)
        assertEquals("Flexer", Lovense.modelFor("EI", 3, "LVS-Flexer").name)
        assertEquals("mply", Lovense.modelFor("EI", 3, "LVS-Flexer").wire)
        assertEquals("single", Lovense.modelFor("EI", 2, "LVS-Flexer").wire)
        assertEquals(Lovense.UNKNOWN, Lovense.modelFor("", 0, "LVS-Mystery"))
    }

    @Test
    fun commandsMatchTheProtocol() {
        val lush = Lovense.modelFor("S", 0, "")
        assertEquals(listOf("Vibrate:7;"), Lovense.commands(lush, intArrayOf(7)))
        val edge = Lovense.modelFor("P", 0, "")
        assertEquals(listOf("Vibrate1:4;", "Vibrate2:9;"), Lovense.commands(edge, intArrayOf(4, 9)))
        val nora = Lovense.modelFor("A", 0, "")
        assertEquals(listOf("Vibrate:5;", "Rotate:0;"), Lovense.commands(nora, intArrayOf(5, 0)))
        val max = Lovense.modelFor("B", 0, "")
        assertEquals(listOf("Vibrate:20;", "Air:Level:3;"), Lovense.commands(max, intArrayOf(20, 20)))
        val solace = Lovense.modelFor("H", 0, "")
        assertEquals(listOf("Mply:0:0;"), Lovense.commands(solace, intArrayOf(0)))
    }

    @Test
    fun commandsNeverCarryMoreThanTwenty() {
        val lush = Lovense.modelFor("S", 0, "")
        assertEquals(listOf("Vibrate:20;"), Lovense.commands(lush, intArrayOf(99)))
        assertEquals(listOf("Vibrate:0;"), Lovense.commands(lush, intArrayOf(-3)))
    }

    @Test
    fun oneLevelDrivesTheVibratorsAndLeavesTheRestAlone() {
        val nora = Lovense.modelFor("A", 0, "")
        assertArrayEquals(intArrayOf(8, 0), Lovense.motorLevels(nora, 8))
        val edge = Lovense.modelFor("P", 0, "")
        assertArrayEquals(intArrayOf(8, 8), Lovense.motorLevels(edge, 8))
        val max = Lovense.modelFor("B", 0, "")
        assertArrayEquals(intArrayOf(8, 0), Lovense.motorLevels(max, 8))
        // No vibrator at all: the main function takes the level.
        val machine = Lovense.modelFor("F", 0, "")
        assertArrayEquals(intArrayOf(8), Lovense.motorLevels(machine, 8))
    }

    @Test
    fun aNewerCommandReplacesAnOlderOneForTheSameMotor() {
        assertEquals("Vibrate", Lovense.slot("Vibrate:3;"))
        assertEquals("Vibrate1", Lovense.slot("Vibrate1:3;"))
        assertEquals("Air:Level", Lovense.slot("Air:Level:2;"))
        assertEquals("Mply", Lovense.slot("Mply:1:2:3;"))
    }
}
