package com.example.livetv.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.ScheduledRecordingEntity
import com.example.livetv.data.local.SeriesRuleEntity
import com.example.livetv.model.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Orchestrates recording: manual start/stop, EPG-scheduled recordings via exact
 * alarms, and a series-record engine that scans the guide for matching airings.
 *
 * Scheduling uses AlarmManager (not WorkManager) because a DVR needs to fire at a
 * precise minute. Alarms are re-armed after a reboot by RecordingReceiver.
 */
class RecordingManager(context: Context) {

    private val app = context.applicationContext
    private val db = AppDatabase.get(app)
    private val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private val settings = com.example.livetv.settings.SettingsStore(app)

    /** Settings → Recordings: start N min before a program / stop N min after it (default 1 and 1). */
    val prePadMs: Long get() = (settings.getString("rec_pre_pad", "1").toLongOrNull() ?: 1L) * 60_000L
    val postPadMs: Long get() = (settings.getString("rec_post_pad", "1").toLongOrNull() ?: 1L) * 60_000L

    /**
     * The other recordings on [url]'s subscription, as times: scheduled ones, and any under way without a set end.
     */
    private suspend fun slotsFor(url: String): List<ConnectionPlan.Slot> {
        val login = Connections.logins(app)
        val key = login(url) ?: return emptyList()
        val now = System.currentTimeMillis()
        val planned = db.scheduleDao().all().filter { it.endMillis > now }
        val open = RecordingService.liveNow().filter { r -> planned.none { it.id == r.scheduleId } }
        return planned.filter { login(it.streamUrl) == key }.map { ConnectionPlan.Slot(it.startMillis, it.endMillis) } +
            open.filter { login(it.url) == key }.map { ConnectionPlan.Slot(it.started, Long.MAX_VALUE) }
    }

    private suspend fun limitFor(url: String): Int {
        val key = Connections.logins(app)(url) ?: return Connections.UNLIMITED
        if (Connections.limit(app, key) == Connections.UNLIMITED) runCatching { Connections.refresh(app) }
        return Connections.limit(app, key)
    }

    /** Whether a recording without a set end can start on [url] now. */
    suspend fun canStartNow(url: String): Boolean {
        val now = System.currentTimeMillis()
        return ConnectionPlan.peak(slotsFor(url), now, now + 60_000L) < limitFor(url)
    }

    /** When the next recording that would need [url]'s last connection starts, if there is one. */
    suspend fun nextClash(url: String): Long? {
        val limit = limitFor(url)
        val now = System.currentTimeMillis()
        val slots = slotsFor(url)
        return slots.filter { it.start > now }.sortedBy { it.start }
            .firstOrNull { ConnectionPlan.peak(slots, it.start, it.start + 60_000L) >= limit }?.start
    }

    // --- one-off scheduled ---
    /** Schedule a single program. Returns the row id, [ALREADY] or [NO_CONNECTION]. */
    suspend fun schedule(
        channel: Channel, title: String, startMillis: Long, stopMillis: Long,
        prePad: Long = prePadMs, postPad: Long = postPadMs, seriesRuleId: Long? = null
    ): Long {
        if (db.scheduleDao().countAt(channel.streamUrl, startMillis - prePad) > 0) return ALREADY
        // Every recording uses one of the subscription's connections.
        val fitted = ConnectionPlan.fit(slotsFor(channel.streamUrl), startMillis - prePad, stopMillis + postPad,
            startMillis, stopMillis, limitFor(channel.streamUrl)) ?: return NO_CONNECTION
        val start = fitted.start
        val end = fitted.end
        if (db.scheduleDao().countAt(channel.streamUrl, start) > 0) return ALREADY
        val id = db.scheduleDao().insert(
            ScheduledRecordingEntity(
                title = title, channelName = channel.name, streamUrl = channel.streamUrl,
                userAgent = channel.userAgent, startMillis = start, endMillis = end, seriesRuleId = seriesRuleId
            )
        )
        if (start <= System.currentTimeMillis() + 2_000) {
            // Already time: start right away and only arm the stop.
            RecordingService.start(app, channel.streamUrl, title, channel.name, channel.userAgent, id)
            setExact(end, pending(id, ACTION_ALARM_STOP))
        } else {
            arm(id, start, end)
        }
        return id
    }

    /** Drops one schedule entry and its alarms. */
    suspend fun forget(id: Long) {
        disarm(id)
        db.scheduleDao().deleteById(id)
    }

    /**
     * A playlist was deleted: scheduled recordings, series rules, reminders and recordings under way on its channels
     * go with it ([mine] says whether a stream address belonged to it). Logging out does not call this: the playlists
     * stay saved then, so what was planned still works.
     */
    suspend fun forgetWhere(mine: (String) -> Boolean) {
        for (s in db.scheduleDao().all()) if (mine(s.streamUrl)) {
            disarm(s.id)
            db.scheduleDao().deleteById(s.id)
        }
        for (rule in db.seriesDao().all()) if (mine(rule.streamUrl)) removeSeries(rule)
        for (r in com.example.livetv.reminder.Reminders.upcoming(app)) if (mine(r.url)) com.example.livetv.reminder.Reminders.remove(app, r.key)
        RecordingService.liveNow().filter { mine(it.url) }.forEach { RecordingService.stop(app, it.url) }
    }

    /** Drops schedule entries whose time window is now, for one channel or (null) all of them. */
    suspend fun forgetCurrent(url: String?) {
        val now = System.currentTimeMillis()
        for (s in db.scheduleDao().all())
            if (s.startMillis <= now && s.endMillis > now && (url == null || s.streamUrl == url)) {
                disarm(s.id)                       // its stop alarm must not go off later
                db.scheduleDao().deleteById(s.id)
            }
    }

    /**
     * Re-arm every scheduled recording that has not ended. Alarms are lost on a reboot, an app update or a force stop,
     * so this runs after boot, after an update and each time the app starts.
     */
    suspend fun rearmAll() {
        val now = System.currentTimeMillis()
        for (s in db.scheduleDao().upcoming(now)) arm(s.id, s.startMillis, s.endMillis)
    }

    private fun arm(id: Long, start: Long, end: Long) {
        setExact(start, pending(id, ACTION_ALARM_START))
        setExact(end, pending(id, ACTION_ALARM_STOP))
    }

    // --- viewing and cancelling ---
    suspend fun upcoming(): List<ScheduledRecordingEntity> = db.scheduleDao().upcoming(System.currentTimeMillis())

    suspend fun seriesRules(): List<SeriesRuleEntity> = db.seriesDao().all()

    /** Cancels one scheduled recording, stopping it if it is running. A series will not bring this showing back. */
    suspend fun cancel(item: ScheduledRecordingEntity) {
        disarm(item.id)
        db.seriesDao().all()
            .filter { it.id == item.seriesRuleId || (it.streamUrl == item.streamUrl && sameShow(it.titlePattern, item.title)) }
            .forEach { skip(it.id, item.startMillis) }
        db.scheduleDao().deleteById(item.id)
        RecordingService.stopSchedule(app, item.id)
    }

    /** Stops a series: the rule goes, and so do its showings that have not started yet. */
    suspend fun removeSeries(rule: SeriesRuleEntity) {
        db.seriesDao().delete(rule)
        val now = System.currentTimeMillis()
        for (s in db.scheduleDao().upcoming(now))
            if (s.seriesRuleId == rule.id && s.startMillis > now) { disarm(s.id); db.scheduleDao().deleteById(s.id) }
    }

    private fun disarm(id: Long) {
        alarmManager.cancel(pending(id, ACTION_ALARM_START))
        alarmManager.cancel(pending(id, ACTION_ALARM_STOP))
    }

    // --- series ---
    /** @return the new rule's id, or the existing one if this series is already set. */
    suspend fun addSeriesRule(channel: Channel, titlePattern: String): Long =
        db.seriesDao().all().firstOrNull { it.streamUrl == channel.streamUrl && sameShow(it.titlePattern, titlePattern) }?.id
            ?: db.seriesDao().insert(
                SeriesRuleEntity(
                    titlePattern = titlePattern, channelTvgId = channel.tvgId,
                    channelName = channel.name, streamUrl = channel.streamUrl,
                    userAgent = channel.userAgent
                )
            )

    /**
     * Scan the loaded guide and schedule every upcoming showing that matches a rule, except ones already
     * scheduled or cancelled by hand.
     */
    suspend fun scanSeries(guide: PlaylistRepository.Guide) = scanLock.withLock {
        val now = System.currentTimeMillis()
        val rules = db.seriesDao().all()
        for (rule in rules) {
            val channel = guide.channels.firstOrNull { it.streamUrl == rule.streamUrl } ?: continue
            val programs = channel.tvgId?.let { guide.epg[it] } ?: continue
            val planned = db.scheduleDao().upcoming(now).filter { it.streamUrl == rule.streamUrl }
            val skipped = skips(rule.id)
            for (p in programs) {
                if (p.startMillis <= now) continue
                if (!sameShow(rule.titlePattern, p.title)) continue
                val start = p.startMillis - prePadMs
                // "Near" rather than equal: the start-early setting may have changed since it was scheduled.
                if (planned.any { Math.abs(it.startMillis - start) < NEAR_MS && sameShow(it.title, p.title) }) continue
                if (skipped.any { Math.abs(it - start) < NEAR_MS }) continue
                schedule(channel, p.title, p.startMillis, p.stopMillis, seriesRuleId = rule.id)
            }
        }
    }

    /** The series [item] is recorded as part of, or null for a one-off recording. */
    fun ruleFor(item: ScheduledRecordingEntity, rules: List<SeriesRuleEntity>): SeriesRuleEntity? =
        rules.firstOrNull { it.id == item.seriesRuleId }
            ?: rules.firstOrNull { it.streamUrl == item.streamUrl && sameShow(it.titlePattern, item.title) }

    /** The same show, ignoring case and the guide's small "New"/"Live" markers. */
    private fun sameShow(a: String, b: String): Boolean = plain(a).equals(plain(b), ignoreCase = true)

    private fun plain(title: String): String =
        title.replace(Regex("[\\u02B0-\\u02FF\\u1D00-\\u1DBF\\u2070-\\u209F]+"), "").trim()

    private val skipPrefs get() = app.getSharedPreferences("series_skips", Context.MODE_PRIVATE)

    private fun skips(ruleId: Long): List<Long> =
        skipPrefs.getStringSet("list", emptySet()).orEmpty()
            .mapNotNull { e -> e.split('|').takeIf { it.size == 2 && it[0] == ruleId.toString() }?.get(1)?.toLongOrNull() }

    private fun skip(ruleId: Long, startMillis: Long) {
        val old = System.currentTimeMillis() - 24 * 3_600_000L
        val kept = skipPrefs.getStringSet("list", emptySet()).orEmpty()
            .filter { (it.substringAfter('|').toLongOrNull() ?: 0L) > old }
        skipPrefs.edit().putStringSet("list", (kept + "$ruleId|$startMillis").toSet()).apply()
    }

    // --- alarm plumbing ---
    private fun setExact(triggerAt: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                // No exact-alarm permission: fall back to an inexact (but idle-safe) alarm.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } else {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    private fun pending(id: Long, action: String): PendingIntent {
        val intent = Intent(app, RecordingReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_ID, id)
        }
        val requestCode = (id.toInt() shl 1) or (if (action == ACTION_ALARM_START) 0 else 1)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(app, requestCode, intent, flags)
    }

    companion object {
        const val ALREADY = -1L
        const val NO_CONNECTION = -2L
        const val ACTION_ALARM_START = "com.example.livetv.action.ALARM_START"
        const val ACTION_ALARM_STOP = "com.example.livetv.action.ALARM_STOP"
        const val EXTRA_ID = "scheduled_id"
        private const val NEAR_MS = 10 * 60_000L
        private val scanLock = Mutex()
    }
}
