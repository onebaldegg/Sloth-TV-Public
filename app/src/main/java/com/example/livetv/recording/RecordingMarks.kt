package com.example.livetv.recording

import android.content.Context
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.ScheduledRecordingEntity
import com.example.livetv.data.local.SeriesRuleEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What is being recorded, what will be, and what has a reminder, for drawing on the TV guide's timeline. */
object RecordingMarks {

    enum class Kind { RECORDING, SCHEDULED, REMINDER }

    /** [end] is null for a recording with no set end. */
    class Mark(val start: Long, val end: Long?, val kind: Kind, val planned: ScheduledRecordingEntity? = null,
               val series: SeriesRuleEntity? = null, val key: String? = null) {
        val live get() = kind == Kind.RECORDING

        /** "9:05 – 11:30 PM", or "since 9:05 PM" without a set end. */
        fun times(): String {
            val full = SimpleDateFormat("h:mm a", Locale.getDefault())
            val until = end ?: return "since " + full.format(Date(start))
            val half = SimpleDateFormat("a", Locale.getDefault())
            val first = if (half.format(Date(start)) == half.format(Date(until)))
                SimpleDateFormat("h:mm", Locale.getDefault()) else full
            return first.format(Date(start)) + " – " + full.format(Date(until))
        }
    }

    /**
     * Whether [mark] is about the program running [start]..[stop], not merely touching it with the few minutes of
     * early start or late finish. The show before runs a minute into this one: that must not count, or the next
     * show could not be set to record.
     */
    fun covers(mark: Mark, start: Long, stop: Long, now: Long = System.currentTimeMillis()): Boolean {
        val shared = minOf(mark.end ?: now, stop) - maxOf(mark.start, start)
        if (shared <= 0) return false
        // being recorded while it is on, unless that is only the show before running a few minutes late
        if (mark.live && start <= now && stop > now &&
            (mark.end == null || mark.start >= start - 6 * 60_000L || mark.end >= minOf(stop, start + 11 * 60_000L))
        ) return true
        // set to begin with this show: it is this show's recording, however early it is to end
        if (mark.start in (start - 6 * 60_000L)..(start + 60_000L)) return true
        return shared >= minOf((stop - start) / 2, 20 * 60_000L)
    }

    /** Marks by stream address: recordings under way, then scheduled ones still to come, then reminders. */
    suspend fun load(context: Context): Map<String, List<Mark>> {
        val now = System.currentTimeMillis()
        val out = HashMap<String, MutableList<Mark>>()
        fun add(url: String, mark: Mark) = out.getOrPut(url) { ArrayList() }.add(mark)
        val scheduled = AppDatabase.get(context).scheduleDao().all().filter { it.endMillis > now }
        val manager = RecordingManager(context)
        val rules = manager.seriesRules()
        // Under way: from when it really started, to the scheduled end if it has one.
        for (r in RecordingService.liveNow()) {
            val plan = scheduled.firstOrNull { it.id == r.scheduleId }
            add(r.url, Mark(minOf(r.started, plan?.startMillis ?: r.started), plan?.endMillis, Kind.RECORDING,
                series = plan?.let { manager.ruleFor(it, rules) }, key = r.key))
        }
        val begun = RecordingService.liveNow().map { it.scheduleId }.toSet()
        for (s in scheduled) if (s.startMillis > now && s.id !in begun) add(s.streamUrl, Mark(s.startMillis, s.endMillis, Kind.SCHEDULED, s, manager.ruleFor(s, rules)))
        // reminders last, so a recording's wording comes first where a program has both
        for (r in com.example.livetv.reminder.Reminders.upcoming(context)) add(r.url, Mark(r.startMillis, r.endMillis, Kind.REMINDER))
        return out
    }
}
