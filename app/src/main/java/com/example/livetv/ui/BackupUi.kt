package com.example.livetv.ui

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.example.livetv.data.BackupManager
import com.example.livetv.recording.RecordingStorage
import java.io.File

/** The parts of backing up and restoring that Settings and the sign-in screen share. */
object BackupUi {

    fun usbBackupDir(v: RecordingStorage.Vol) = File(v.dir, "Backups")

    /** Backups this app can find by itself (newest first): on a USB drive, and in the Shield's Download folder. */
    fun found(activity: Activity): List<Pair<String, Uri>> {
        val out = ArrayList<Pair<String, Uri>>()
        RecordingStorage.volumes(activity).filter { it.removable }.forEach { v ->
            usbBackupDir(v).listFiles()?.filter { it.name.endsWith(BackupManager.EXTENSION) }
                ?.sortedByDescending { it.lastModified() }?.forEach { out += "USB:  ${it.name}" to Uri.fromFile(it) }
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
            val base = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            activity.contentResolver.query(base, arrayOf("_id", "_display_name"), "_display_name LIKE ?",
                arrayOf("%." + BackupManager.EXTENSION), "date_added DESC")?.use { c ->
                while (c.moveToNext()) out += "Shield:  ${c.getString(1)}" to android.content.ContentUris.withAppendedId(base, c.getLong(0))
            }
        }
        return out
    }

    /** "Restore from": the backups found, then the file picker. [pick] gets the chosen file; [browse] opens the picker. */
    fun chooseBackup(activity: Activity, pick: (Uri) -> Unit, browse: () -> Unit) {
        val found = found(activity)
        val items = found.map { it.first } + "Browse for a file..."
        AlertDialog.Builder(activity).setTitle("Restore from")
            .setItems(items.toTypedArray()) { _, i -> if (i < found.size) pick(found[i].second) else browse() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Passphrase prompt. The on-screen keyboard stays hidden until you press OK on the field. */
    fun askPassphrase(activity: Activity, title: String, message: String, onDone: (String) -> Unit) {
        val input = android.widget.EditText(activity).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Passphrase"
            setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val box = android.widget.FrameLayout(activity).apply { setPadding(48, 16, 48, 0); addView(input) }
        val dlg = AlertDialog.Builder(activity)
            .setTitle(title).setMessage(message).setView(box)
            .setPositiveButton("OK") { _, _ ->
                val p = input.text.toString()
                if (p.length < 8) {
                    Toast.makeText(activity, "Use at least 8 characters", Toast.LENGTH_LONG).show()
                    askPassphrase(activity, title, message, onDone)
                } else onDone(p)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dlg.show()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        input.clearFocus()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
    }
}
