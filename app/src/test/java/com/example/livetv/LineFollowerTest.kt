package com.example.livetv

import com.example.livetv.playback.LineFollower
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineFollowerTest {

    /** The numbers taken from a playlist of [count] pieces starting at [first]. */
    private fun LineFollower.take(first: Long, count: Int = 6) = pick(first, count).let { p -> (p.from until count).map { first + it } }

    @Test fun takesTheNewestFirstThenOnlyNewOnes() {
        val f = LineFollower(2)
        assertEquals(listOf(104L, 105L), f.take(100))
        assertEquals(emptyList<Long>(), f.take(100))
        assertEquals(listOf(106L), f.take(101))
    }

    @Test fun ignoresTheOtherServersNumbering() {
        val f = LineFollower(2)
        f.take(2194)                                         // up to 2199
        assertEquals(emptyList<Long>(), f.take(2083))        // the other server
        assertEquals(listOf(2200L), f.take(2195))
        assertEquals(emptyList<Long>(), f.take(2084))
        assertEquals(listOf(2201L, 2202L), f.take(2197))
    }

    @Test fun movesAcrossWhenOnlyTheOtherNumberingAnswers() {
        val f = LineFollower(2)
        f.take(2194)
        repeat(19) { assertEquals(emptyList<Long>(), f.take(2083)) }
        val p = f.pick(2084, 6)
        assertTrue(p.jumped)
        assertEquals(5, p.from)                              // just the newest
        assertEquals(listOf(2090L), f.take(2085))
    }

    @Test fun anOlderCopyOfTheSameListAddsNothing() {
        val f = LineFollower(3)
        f.take(50)
        assertEquals(emptyList<Long>(), f.take(48))
        assertEquals(listOf(56L), f.take(51))
    }
}
