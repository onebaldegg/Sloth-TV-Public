package com.example.livetv.recording

/** Whether a recording fits within the connections a subscription allows. Times are in milliseconds. */
object ConnectionPlan {

    class Slot(val start: Long, val end: Long)

    /** The most of [slots] running at the same moment between [from] and [to]. */
    fun peak(slots: List<Slot>, from: Long, to: Long): Int {
        val inside = slots.filter { it.start < to && it.end > from }
        return inside.maxOfOrNull { s -> val at = maxOf(s.start, from); inside.count { it.start <= at && it.end > at } } ?: 0
    }

    /**
     * The times a new recording can have without using more than [limit] connections, or null if it cannot fit.
     * Wanted: [start]..[end] (the program [programStart]..[programStop] plus the early and late minutes). When only
     * those extra minutes collide with another recording, the new one gives them up; others are never changed.
     */
    fun fit(others: List<Slot>, start: Long, end: Long, programStart: Long, programStop: Long, limit: Int): Slot? {
        if (peak(others, start, end) < limit) return Slot(start, end)
        val margin = 10 * 60_000L
        val late = others.map { it.end }.filter { it > start && it <= programStart + margin }.maxOrNull() ?: start
        val early = others.map { it.start }.filter { it < end && it >= programStop - margin }.minOrNull() ?: end
        return if (late < early && peak(others, late, early) < limit) Slot(late, early) else null
    }
}
