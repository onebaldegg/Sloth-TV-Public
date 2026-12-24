package com.example.livetv.recording

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class StopTimeTest {

    private val zone = TimeZone.getTimeZone("America/Los_Angeles")

    private fun at(day: Int, hour: Int, minute: Int) = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.NOVEMBER, day, hour, minute)
    }.timeInMillis

    @Test fun theChosenTimeIsLaterTodayOrElseTomorrow() {
        val now = at(28, 21, 40)
        assertEquals(at(28, 23, 30), StopTime.next(now, 11, 30, pm = true, zone = zone))
        assertEquals(at(29, 0, 15), StopTime.next(now, 12, 15, pm = false, zone = zone))
        assertEquals(at(29, 21, 30), StopTime.next(now, 9, 30, pm = true, zone = zone))
        assertEquals(at(29, 12, 0), StopTime.next(now, 12, 0, pm = true, zone = zone))
    }

    @Test fun theSuggestionRoundsUpToFiveMinutes() {
        assertEquals(at(28, 22, 5), StopTime.roundUp(at(28, 22, 1)))
        assertEquals(at(28, 22, 5), StopTime.roundUp(at(28, 22, 5)))
    }

    @Test fun aChosenDayAndTimeWithItsStopPastMidnight() {
        val now = at(28, 21, 40)
        val start = StopTime.on(now, 2, 11, 0, pm = true, zone = zone)
        assertEquals(at(30, 23, 0), start)
        assertEquals(at(31, 2, 0), StopTime.next(start, 2, 0, pm = false, zone = zone))
        assertEquals(at(28, 0, 30), StopTime.on(now, 0, 12, 30, pm = false, zone = zone))
    }
}
