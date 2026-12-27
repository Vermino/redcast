package com.oak404.redcast

import com.oak404.redcast.data.mixRotation
import org.junit.Assert.assertEquals
import org.junit.Test

class MixRotationTest {

    private val sources = listOf("t1", "c1", "t2", "c2", "t3", "c3", "t4", "c4", "t5")

    @Test
    fun eachPageAsksAFewSourcesInTurn() {
        assertEquals(listOf("t1" to 1, "c1" to 1, "t2" to 1, "c2" to 1), mixRotation(sources, 1, 4))
        assertEquals(listOf("t3" to 1, "c3" to 1, "t4" to 1, "c4" to 1), mixRotation(sources, 2, 4))
        // Round again: the sources that came up already go on to their second page.
        assertEquals(listOf("t5" to 1, "t1" to 2, "c1" to 2, "t2" to 2), mixRotation(sources, 3, 4))
    }

    @Test
    fun everySourceComesUpAndNoPageOfOneIsAskedTwice() {
        val asked = (1..9).flatMap { mixRotation(sources, it, 4) }
        assertEquals(asked.size, asked.toSet().size)
        sources.forEach { source -> assertEquals((1..4).toList(), asked.filter { it.first == source }.map { it.second }) }
    }

    @Test
    fun fewSourcesAreAllAskedEveryPage() {
        assertEquals(listOf("a" to 3, "b" to 3), mixRotation(listOf("a", "b"), 3, 4))
        assertEquals(emptyList<Pair<String, Int>>(), mixRotation(emptyList<String>(), 1, 4))
    }
}
