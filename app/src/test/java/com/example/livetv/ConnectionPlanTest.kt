package com.example.livetv

import com.example.livetv.recording.ConnectionPlan
import com.example.livetv.recording.ConnectionPlan.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionPlanTest {

    private fun min(m: Int) = m * 60_000L
    private fun fit(others: List<Slot>, programStart: Int, programStop: Int, limit: Int = 1) =
        ConnectionPlan.fit(others, min(programStart - 1), min(programStop + 1), min(programStart), min(programStop), limit)
            ?.let { it.start / 60_000L to it.end / 60_000L }

    @Test fun peakCountsOnlyWhatRunsTogether() {
        val slots = listOf(Slot(0, 10), Slot(10, 20), Slot(15, 30))
        assertEquals(1, ConnectionPlan.peak(slots, 0, 12))
        assertEquals(2, ConnectionPlan.peak(slots, 0, 30))
        assertEquals(0, ConnectionPlan.peak(slots, 30, 40))
    }

    @Test fun fitsWhenNothingCollides() = assertEquals(99L to 161L, fit(listOf(Slot(0, min(61))), 100, 160))

    @Test fun backToBackGivesUpTheExtraMinutes() {
        // one program 0..60 is already set (recording until 61); the next one, 60..90, starts when it ends
        assertEquals(61L to 91L, fit(listOf(Slot(0, min(61))), 60, 90))
        // and the other way round: a program just before one already set ends when that one starts
        assertEquals(29L to 59L, fit(listOf(Slot(min(59), min(121))), 30, 60))
    }

    @Test fun realOverlapDoesNotFit() = assertNull(fit(listOf(Slot(0, min(61))), 30, 90))

    @Test fun openEndedRecordingBlocksLaterOnes() = assertNull(fit(listOf(Slot(0, Long.MAX_VALUE)), 100, 160))

    @Test fun secondConnectionAllowsAnOverlap() = assertEquals(29L to 91L, fit(listOf(Slot(0, min(61))), 30, 90, limit = 2))
}
