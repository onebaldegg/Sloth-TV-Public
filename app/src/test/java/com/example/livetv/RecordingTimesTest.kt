package com.example.livetv

import com.example.livetv.ai.RecordingTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class RecordingTimesTest {

    private val zone = TimeZone.getTimeZone("America/Los_Angeles")

    private fun at(day: Int, hour: Int, minute: Int) = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.NOVEMBER, day, hour, minute)
    }.timeInMillis

    private val now = at(10, 21, 0)

    private fun parse(date: String, start: String, stop: String) = RecordingTimes.parse(now, date, start, stop, zone)

    @Test fun aNamedDayWithAStopPastMidnight() {
        assertEquals(at(14, 19, 0) to at(15, 0, 30), parse("2026-11-14", "19:00", "00:30"))
    }

    @Test fun withoutADayItIsTheNextTime() {
        assertEquals(at(10, 22, 0) to at(10, 23, 0), parse("", "22:00", "23:00"))
        assertEquals(at(10, 20, 30) to at(10, 23, 0), parse("", "20:30", "23:00"))     // already on
        assertEquals(at(11, 12, 0) to at(11, 13, 0), parse("", "12:00", "13:00"))
    }

    @Test fun whatCannotBeRecordedIsRefused() {
        assertNull(parse("2026-11-09", "10:00", "11:00"))
        assertNull(parse("2026-12-30", "10:00", "11:00"))
        assertNull(parse("", "25:00", "11:00"))
        assertNull(parse("tomorrow", "10:00", "11:00"))
    }
}
