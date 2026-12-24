package com.example.livetv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.livetv.settings.SettingsStore

/** Opens Sloth TV after the device restarts, when Settings > General > Auto start app on boot is on. */
class BootReceiver : BroadcastReceiver() {

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !SettingsStore(context).getBool(KEY, false)) return
        if (!android.provider.Settings.canDrawOverlays(context)) {
            android.util.Log.w("SlothBoot", "auto start skipped: display over other apps is not allowed")
            return
        }
        android.util.Log.i("SlothBoot", "auto start")
        context.startActivity(Intent(context, com.example.livetv.ui.WatchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object { const val KEY = "gen_boot_start" }
}
