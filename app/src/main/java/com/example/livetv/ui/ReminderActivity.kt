package com.example.livetv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi

/**
 * The on-screen "your program is about to start" prompt. Android TV does not pop up ordinary notifications, so while
 * Sloth TV is on screen a reminder is shown this way, over whatever you are doing.
 */
@UnstableApi
class ReminderActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra("title") ?: run { finish(); return }
        val channel = intent.getStringExtra("channel").orEmpty()
        val url = intent.getStringExtra(WatchActivity.EXTRA_URL) ?: run { finish(); return }
        val ua = intent.getStringExtra(WatchActivity.EXTRA_USER_AGENT)
        val start = intent.getLongExtra("start", 0L)
        val at = if (start > 0) " at " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(start)) else ""
        setFinishOnTouchOutside(false)
        // It stays until one of the two buttons is chosen: no timeout, and Back does not close it.
        val dialog = AlertDialog.Builder(this)
            .setTitle("$title is about to start")
            .setMessage("on $channel$at")
            .setPositiveButton("Change Channel") { _, _ ->
                startActivity(Intent(this, WatchActivity::class.java)
                    .putExtra(WatchActivity.EXTRA_URL, url)
                    .putExtra(WatchActivity.EXTRA_TITLE, channel)
                    .putExtra(WatchActivity.EXTRA_USER_AGENT, ua)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setCancelable(false)
            .create()
        dialog.show()
        // Start on Cancel, so a press meant for something else does not change your channel.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = Unit

    companion object {
        fun intent(ctx: Context, title: String, channel: String, url: String, userAgent: String?, start: Long): Intent =
            Intent(ctx, ReminderActivity::class.java)
                .putExtra("title", title).putExtra("channel", channel).putExtra("start", start)
                .putExtra(WatchActivity.EXTRA_URL, url).putExtra(WatchActivity.EXTRA_USER_AGENT, userAgent)
                // each reminder gets its own pop-up, even while an earlier one is still waiting to be answered
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
    }
}
