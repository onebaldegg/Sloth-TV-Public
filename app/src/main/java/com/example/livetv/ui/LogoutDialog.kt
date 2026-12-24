package com.example.livetv.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.example.livetv.data.ChannelPrefs

/**
 * "Are you sure?" before logging out. Cancel is highlighted, so a stray OK press changes nothing. Signing back in
 * to the saved playlists needs the PIN, so one is created here first if there is none (cancel = stay signed in).
 */
object LogoutDialog {
    fun confirm(activity: Activity, onLogout: () -> Unit) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Log out?")
            .setMessage("Are you sure? Your playlists, PIN, AI key, backup passphrase, scheduled recordings, reminders and recordings stay on this device. " +
                "Signing back in to the playlists needs your PIN. To remove a playlist and what was planned on it, delete it in " +
                "Settings > Playlists.")
            .setPositiveButton("Log out") { _, _ ->
                if (ChannelPrefs.hasPin(activity)) onLogout()
                else PinDialog.create(activity, why = "Choose 4 digits. You need them to sign back in to your " +
                    "saved playlists.", onOk = onLogout)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }
}
