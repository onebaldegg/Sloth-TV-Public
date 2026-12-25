package com.example.livetv.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.livetv.auth.CredentialStore
import com.example.livetv.data.ErrorText
import com.example.livetv.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The questions around updating, for the player (on opening the app) and Settings > General > Check for updates. */
object UpdateUi {

    /** Looks once, quietly. [found] is called only when there is a newer version. */
    fun checkQuietly(activity: AppCompatActivity, found: (Updater.Update) -> Unit) {
        activity.lifecycleScope.launch {
            val update = withContext(Dispatchers.IO) {
                runCatching {
                    val source = Updater.source(activity) ?: return@runCatching null
                    Updater.check(activity, source, CredentialStore(activity).updateKey)
                }.getOrNull()
            }
            if (update != null) found(update)
        }
    }

    /** The user asked: always answers. */
    fun checkNow(activity: AppCompatActivity) {
        val source = Updater.source(activity)
            ?: return tell(activity, "Updates", "This copy was built with its own signing key, so it has no updates to check for.")
        val key = CredentialStore(activity).updateKey
        if (source.needsKey && key.isNullOrBlank()) return askKey(activity, "Checking for updates needs your access key.")
        val wait = show(activity, AlertDialog.Builder(activity).setTitle("Checking for updates...")) ?: return
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Updater.check(activity, source, key) } }
            wait.dismiss()
            result.onSuccess { update ->
                if (update != null) offer(activity, update)
                else tell(activity, "Updates", "You have the latest version (${Updater.versionName(activity)}).")
            }.onFailure {
                if (it is Updater.KeyRefused) askKey(activity, "GitHub did not accept the access key.")
                else tell(activity, "Could not check", ErrorText.of(it))
            }
        }
    }

    fun offer(activity: AppCompatActivity, update: Updater.Update) {
        val message = "${update.name} is ready. You have ${Updater.versionName(activity)}.\n\n" +
            "Your playlists, favorites, settings and recordings are kept." +
            if (update.notes.isEmpty()) "" else "\n\nWhat is new:\n${update.notes}"
        show(activity, AlertDialog.Builder(activity).setTitle("Update available").setMessage(message)
            .setPositiveButton("Update now") { _, _ -> start(activity, update) }
            .setNegativeButton("Later", null))
    }

    private fun start(activity: AppCompatActivity, update: Updater.Update) {
        val source = Updater.source(activity) ?: return
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) return askPermission(activity)
        val wait = show(activity, AlertDialog.Builder(activity).setTitle("Downloading update")
            .setMessage("0%").setCancelable(false)) ?: return
        val app = activity.applicationContext
        activity.lifecycleScope.launch {
            val result = runCatching {
                if (Updater.recordingInTheWay(app)) return@runCatching false
                withContext(Dispatchers.IO) {
                    val file = Updater.download(app, source, CredentialStore(app).updateKey, update) { percent ->
                        activity.runOnUiThread { wait.setMessage("$percent%") }
                    }
                    if (Updater.recordingInTheWay(app)) { file.delete(); false } else { Updater.install(app, file); true }
                }
            }
            wait.dismiss()
            result.onSuccess { started ->
                if (!started) tell(activity, "Update later",
                    "A recording is running or about to start, and updating would stop it. " +
                        "Use Settings > General > Check for updates afterwards.")
            }.onFailure { tell(activity, "Update failed", ErrorText.of(it)) }
        }
    }

    private fun askPermission(activity: AppCompatActivity) {
        show(activity, AlertDialog.Builder(activity).setTitle("Allow updates")
            .setMessage("Android needs your permission for Sloth TV to install its updates. Turn it on in the next " +
                "screen, press Back, then choose Settings > General > Check for updates.")
            .setPositiveButton("Open Android settings") { _, _ ->
                runCatching {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")))
                }.onFailure {
                    runCatching { activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                        .onFailure { tell(activity, "Allow updates", "Open the TV's Settings and allow Sloth TV to install apps.") }
                }
            }
            .setNegativeButton("Cancel", null))
    }

    private fun askKey(activity: AppCompatActivity, why: String) {
        val box = EditText(activity).apply {
            hint = "Access key"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val pad = (activity.resources.displayMetrics.density * 20).toInt()
        val body = FrameLayout(activity).apply { setPadding(pad, pad / 2, pad, 0); addView(box) }
        val dialog = AlertDialog.Builder(activity).setTitle("Update access key")
            .setMessage("$why\n\nPaste or type a GitHub key that can only read your private repository. " +
                "It is stored encrypted on this TV.")
            .setView(body)
            .setPositiveButton("Save and check") { _, _ ->
                val v = box.text.toString().trim()
                if (v.isNotEmpty()) { CredentialStore(activity).updateKey = v; checkNow(activity) }
            }
            .setNegativeButton("Cancel", null).create()
        // As on the other forms: the keyboard waits for OK on the box, so it does not cover the buttons.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        if (activity.isFinishing || activity.isDestroyed) return
        dialog.show()
        box.requestFocus()
    }

    private fun tell(activity: AppCompatActivity, title: String, message: String) {
        show(activity, AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK", null))
    }

    private fun show(activity: AppCompatActivity, dialog: AlertDialog.Builder): AlertDialog? =
        if (activity.isFinishing || activity.isDestroyed) null
        else dialog.show().also { it.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus() }      // for the remote
}
