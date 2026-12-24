package com.example.livetv.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Remind me": a pop-up shortly before a program starts, offering to change to its channel. Reminders are kept on the device and re-armed after a reboot (alarms don't survive one).
 */
object Reminders {

    const val ACTION_FIRE = "com.example.livetv.action.REMINDER"
    const val EXTRA_KEY = "reminder_key"
    /** Settings > Other > Reminders > Remind before program start. */
    private fun leadMs(context: Context): Long =
        (com.example.livetv.settings.SettingsStore(context).getString("rem_before", "2").toLongOrNull() ?: 2L) * 60_000L
    private const val PREFS = "reminders"

    data class Reminder(
        val key: String, val title: String, val channelName: String,
        val url: String, val userAgent: String?, val startMillis: Long, val endMillis: Long,
        val providerName: String? = null    // the channel's own name, in case a rename is undone
    )

    /** @return false if the program has already started (nothing to remind about). */
    fun schedule(context: Context, channel: Channel, channelName: String, program: Program): Boolean {
        val triggerAt = program.startMillis - leadMs(context)
        if (program.startMillis <= System.currentTimeMillis()) return false
        val r = Reminder(keyFor(channel.streamUrl, program), program.title, channelName,
            channel.streamUrl, channel.userAgent, program.startMillis, program.stopMillis, channel.name)
        save(context, load(context).filter { it.key != r.key } + r)
        arm(context, r, maxOf(triggerAt, System.currentTimeMillis() + 2_000))
        return true
    }

    /**
     * What the reminder's channel is called now: it may have been renamed since the reminder was set. Works with or
     * without the guide loaded (the pop-up can come after a restart).
     */
    fun nameNow(context: Context, r: Reminder): String {
        val overrides = com.example.livetv.data.ChannelOverrides.get(context)
        val channel = com.example.livetv.data.GuideHolder.guide?.channels?.firstOrNull { it.streamUrl == r.url }
        return channel?.let { overrides.name(it) } ?: overrides.editedName(r.url) ?: r.providerName ?: r.channelName
    }

    /** Reminders for programs that have not started yet. */
    fun upcoming(context: Context): List<Reminder> = System.currentTimeMillis().let { now -> load(context).filter { it.startMillis > now } }

    /** The key of the reminder for [program] on this stream (see [get] and [remove]). */
    fun keyFor(streamUrl: String, program: Program) = "$streamUrl@${program.startMillis}"

    fun get(context: Context, key: String): Reminder? = load(context).firstOrNull { it.key == key }

    fun remove(context: Context, key: String) = save(context, load(context).filter { it.key != key })

    /** Re-arm everything still in the future (called after boot). */
    fun rearmAll(context: Context) {
        val now = System.currentTimeMillis()
        val live = load(context).filter { it.startMillis > now }
        save(context, live)
        live.forEach { arm(context, it, maxOf(it.startMillis - leadMs(context), now + 2_000)) }
    }

    private fun arm(context: Context, r: Reminder, triggerAt: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            context.applicationContext, r.key.hashCode(),
            Intent(context.applicationContext, ReminderReceiver::class.java)
                .setAction(ACTION_FIRE).putExtra(EXTRA_KEY, r.key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms())
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    private fun load(context: Context): List<Reminder> {
        val arr = runCatching {
            JSONArray(com.example.livetv.data.UrlVault.open(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "[]") ?: "[]"))
        }.getOrDefault(JSONArray())
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Reminder(o.getString("key"), o.getString("title"), o.optString("ch"), o.getString("url"),
                o.optString("ua").ifBlank { null }, o.getLong("at"),
                o.optLong("end", o.getLong("at") + 30 * 60_000L),      // set by an earlier version: assume half an hour
                o.optString("own").ifBlank { null })
        }
    }

    private fun save(context: Context, list: List<Reminder>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("key", it.key).put("title", it.title).put("ch", it.channelName)
                .put("url", it.url).put("ua", it.userAgent ?: "").put("at", it.startMillis).put("end", it.endMillis)
                .put("own", it.providerName ?: ""))
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("list", com.example.livetv.data.UrlVault.seal(arr.toString())).apply()
    }
}
