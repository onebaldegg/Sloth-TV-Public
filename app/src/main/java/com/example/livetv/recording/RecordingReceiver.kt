package com.example.livetv.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.livetv.data.local.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Receives the exact alarms that start and stop scheduled recordings, and re-arms
 * all future recordings after a device reboot (alarms don't survive a reboot).
 */
class RecordingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            RecordingManager.ACTION_ALARM_START -> startScheduled(context, intent)
            RecordingManager.ACTION_ALARM_STOP -> stopScheduled(context, intent)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> rearm(context)
        }
    }

    private fun startScheduled(context: Context, intent: Intent) {
        val id = intent.getLongExtra(RecordingManager.EXTRA_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        val appContext = context.applicationContext
        runBlockingBackground {
            val item = AppDatabase.get(appContext).scheduleDao().byId(id)
            if (item != null) {
                android.util.Log.i("SlothRecord", "start alarm $id: '${item.title}'")
                RecordingService.start(
                    appContext, item.streamUrl, item.title, item.channelName, item.userAgent, item.id
                )
            }
            pending.finish()
        }
    }

    /**
     * Stops just the recording this alarm belongs to, so other recordings (also of the same channel) keep going. An
     * alarm whose schedule is gone does nothing.
     */
    private fun stopScheduled(context: Context, intent: Intent) {
        val id = intent.getLongExtra(RecordingManager.EXTRA_ID, -1)
        val pending = goAsync()
        val appContext = context.applicationContext
        runBlockingBackground {
            val dao = AppDatabase.get(appContext).scheduleDao()
            val item = if (id >= 0) dao.byId(id) else null
            android.util.Log.i("SlothRecord", "stop alarm $id: " +
                if (item == null) "its schedule is gone, ignored" else "stopping '${item.title}'")
            if (item != null) {
                RecordingService.stopSchedule(appContext, item.id)
                dao.deleteById(item.id)
            }
            pending.finish()
        }
    }

    private fun rearm(context: Context) {
        val pending = goAsync()
        val appContext = context.applicationContext
        runBlockingBackground {
            RecordingManager(appContext).rearmAll()
            pending.finish()
        }
    }

    /** Small helper to run suspend work off the main thread within a receiver. */
    private fun runBlockingBackground(block: suspend () -> Unit) = runBlocking {
        withContext(Dispatchers.IO) { block() }
    }
}
