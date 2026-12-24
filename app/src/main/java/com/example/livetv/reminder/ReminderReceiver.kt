package com.example.livetv.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.livetv.R
import com.example.livetv.ui.WatchActivity

/** Posts the reminder notification when its alarm fires; re-arms reminders after a reboot. */
@androidx.media3.common.util.UnstableApi
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Reminders.rearmAll(context)
            Reminders.ACTION_FIRE -> {
                val key = intent.getStringExtra(Reminders.EXTRA_KEY) ?: return
                val saved = Reminders.get(context, key) ?: return
                val r = saved.copy(channelName = Reminders.nameNow(context, saved))
                notify(context, r)
                // On screen: Android TV does not pop up notifications, so show our own prompt.
                if (appOnScreen()) runCatching {
                    context.startActivity(com.example.livetv.ui.ReminderActivity.intent(context, r.title, r.channelName, r.url, r.userAgent, r.startMillis))
                }
                Reminders.remove(context, key)
            }
        }
    }

    private fun appOnScreen(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        // A recording in the background also counts as "foreground service": only a visible window qualifies.
        return info.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun notify(context: Context, r: Reminders.Reminder) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Program reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val open = PendingIntent.getActivity(
            context, r.key.hashCode(),
            Intent(context, WatchActivity::class.java)
                .putExtra(WatchActivity.EXTRA_URL, r.url)
                .putExtra(WatchActivity.EXTRA_TITLE, r.channelName)
                .putExtra(WatchActivity.EXTRA_USER_AGENT, r.userAgent)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.sloth_tv_logo)
            .setContentTitle("${r.title} is about to start")
            .setContentText("on ${r.channelName} — select to watch")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        nm.notify(r.key.hashCode(), n)
    }

    private companion object { const val CHANNEL = "reminders" }
}
