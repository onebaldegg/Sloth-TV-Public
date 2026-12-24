package com.example.livetv.ai

import com.example.livetv.recording.StopTime
import java.util.Calendar
import java.util.TimeZone

/** Turns the day and clock times SLOTH gives for a recording into moments. */
object RecordingTimes {

    private const val DAYS = 14

    private fun clock(text: String): Pair<Int, Int>? {
        val m = Regex("""(\d{1,2}):(\d{2})""").matchEntire(text.trim()) ?: return null
        val (h, min) = m.destructured
        return (h.toInt() to min.toInt()).takeIf { it.first < 24 && it.second < 60 }
    }

    /**
     * Start and stop for [date] (yyyy-MM-dd, or blank for the next time the clock reads [start]) with 24-hour times.
     * Null when unreadable, already over, or more than two weeks away.
     */
    fun parse(now: Long, date: String, start: String, stop: String, zone: TimeZone = TimeZone.getDefault()): Pair<Long, Long>? {
        val (sh, sm) = clock(start) ?: return null
        val (eh, em) = clock(stop) ?: return null
        fun at(day: Int, hour: Int, minute: Int) =
            StopTime.on(now, day, if (hour % 12 == 0) 12 else hour % 12, minute, hour >= 12, zone)
        fun end(from: Long) = StopTime.next(from, if (eh % 12 == 0) 12 else eh % 12, em, eh >= 12, zone)
        val day = if (date.isBlank()) {
            // today if it is still to come, or has begun and is not over; otherwise tomorrow
            if (end(at(0, sh, sm)) > now) 0 else 1
        } else {
            val wanted = date.trim()
            (-1..DAYS).firstOrNull { n ->
                val c = Calendar.getInstance(zone).apply { timeInMillis = now; add(Calendar.DAY_OF_MONTH, n) }
                wanted == "%04d-%02d-%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
            } ?: return null
        }
        val from = at(day, sh, sm)
        val to = end(from)
        return if (to <= now) null else from to to
    }
}
