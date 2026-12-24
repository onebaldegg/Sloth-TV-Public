package com.example.livetv

import com.example.livetv.recording.RecordingMarks
import com.example.livetv.recording.RecordingMarks.Kind
import com.example.livetv.recording.RecordingMarks.Mark
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkCoversTest {

    private fun min(m: Int) = m * 60_000L

    /** A show on from 0 to 60, being recorded until a minute after it ends. */
    private val current = Mark(min(5), min(61), Kind.RECORDING)

    @Test fun theShowBeingRecordedIsCovered() = assertTrue(RecordingMarks.covers(current, 0, min(60), now = min(30)))

    @Test fun theNextShowIsFreeToBeRecorded() {
        assertFalse(RecordingMarks.covers(current, min(60), min(120), now = min(30)))
        // even a short one, and one set to record a minute early beforehand
        assertFalse(RecordingMarks.covers(current, min(60), min(90), now = min(30)))
        assertFalse(RecordingMarks.covers(Mark(min(-1), min(61), Kind.SCHEDULED), min(60), min(120), now = min(-30)))
    }

    @Test fun aShowSetToRecordIsCoveredEvenWithAnEarlyEnd() {
        assertTrue(RecordingMarks.covers(Mark(min(59), min(121), Kind.SCHEDULED), min(60), min(120), now = min(30)))
        assertTrue(RecordingMarks.covers(Mark(min(59), min(70), Kind.SCHEDULED), min(60), min(120), now = min(30)))
    }

    @Test fun theShowBeforeRunningLateDoesNotClaimTheNextOneOnceItStarts() {
        assertFalse(RecordingMarks.covers(current, min(60), min(120), now = min(60) + 30_000))
        // while the next show's own recording does
        assertTrue(RecordingMarks.covers(Mark(min(59), min(121), Kind.RECORDING), min(60), min(120), now = min(60) + 30_000))
    }
}
