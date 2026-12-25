package com.example.livetv.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import com.example.livetv.settings.SettingsStore

/** Shows Android's "install this update?" question, and opens the app again once the update is in. */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STATUS -> when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    runCatching {
                        context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
                    }
                }
                PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit    // done, or declined
                else -> Toast.makeText(context, "The update was not installed: " +
                    intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(120), Toast.LENGTH_LONG).show()
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val store = SettingsStore(context)
                if (!store.getBool(REOPEN, false)) return
                store.setBool(REOPEN, false)
                // Android lets an app open itself only with "display over other apps"; without it, the installer's
                // Open button does the job.
                if (android.provider.Settings.canDrawOverlays(context)) {
                    context.startActivity(Intent(context, com.example.livetv.ui.WatchActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    companion object {
        const val ACTION_STATUS = "com.example.livetv.update.STATUS"
        const val REOPEN = "update_reopen"
    }
}
