package com.example.livetv.recording

import java.util.Calendar
import java.util.TimeZone

/** The arithmetic behind choosing when a recording ends. */
object StopTime {

    /** Minutes are offered in steps of this many. */
    const val STEP = 5

    /** The next moment the clock reads [hour12]:[minute] AM or PM: later today, otherwise tomorrow. */
    fun next(now: Long, hour12: Int, minute: Int, pm: Boolean, zone: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour12 % 12 + if (pm) 12 else 0)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** The clock time [hour12]:[minute] AM or PM on the day [daysAhead] days after [now]'s (0 is today). */
    fun on(now: Long, daysAhead: Int, hour12: Int, minute: Int, pm: Boolean, zone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(zone).apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, daysAhead)
            set(Calendar.HOUR_OF_DAY, hour12 % 12 + if (pm) 12 else 0)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /** [time] moved on to the next whole step: the starting suggestion. */
    fun roundUp(time: Long): Long {
        val step = STEP * 60_000L
        return (time + step - 1) / step * step
    }
}
