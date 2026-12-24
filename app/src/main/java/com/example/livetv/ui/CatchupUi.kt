package com.example.livetv.ui

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.example.livetv.data.Catchup
import com.example.livetv.model.Channel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Restart this program" and "Past programs" for channels with catch-up. */
@UnstableApi
object CatchupUi {

    const val MODE = "catchup"
    private const val LIVE = "catchup_live"          // the channel's live stream
    private const val NAME = "catchup_channel"
    private const val PART_END = "catchup_part_end"  // the broadcast time at which the file being played ends
    private const val SHOW_END = "catchup_show_end"

    /** The file for what has aired of [start]..[stop] by now, and the broadcast time it ends at. */
    private fun part(context: android.content.Context, live: String, start: Long, stop: Long): Pair<String, Long>? {
        val from = start - start % 60_000L                       // the provider counts in whole minutes
        val minutes = ((minOf(stop, System.currentTimeMillis()) - from) / 60_000L).coerceAtLeast(1)
        val end = from + minutes * 60_000L
        return Catchup.address(context, live, from, end)?.let { it to end }
    }

    fun play(activity: AppCompatActivity, channel: Channel, title: String, start: Long, stop: Long) {
        val (url, end) = part(activity, channel.streamUrl, start, stop) ?: return
        activity.startActivity(Intent(activity, WatchActivity::class.java)
            .putExtra(LIVE, channel.streamUrl)
            .putExtra(NAME, com.example.livetv.data.ChannelOverrides.get(activity).name(channel))
            .putExtra(PART_END, end)
            .putExtra(SHOW_END, stop)
            .putExtra(WatchActivity.EXTRA_URL, url)
            .putExtra(WatchActivity.EXTRA_TITLE, title)
            .putExtra(WatchActivity.EXTRA_USER_AGENT, channel.userAgent)
            .putExtra(WatchActivity.EXTRA_IS_VOD, true)
            .putExtra(WatchActivity.EXTRA_VOD_MODE, MODE)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** The channel a catch-up recording belongs to; null when [intent] is not playing catch-up. */
    fun channelUrl(intent: Intent): String? = intent.getStringExtra(LIVE)

    /** Forgets the catch-up details once playback has left catch-up, so nothing else treats the old channel as current. */
    fun clear(intent: Intent) { listOf(LIVE, NAME, PART_END, SHOW_END).forEach { intent.removeExtra(it) } }

    /** What to do when the file being played runs out. */
    sealed class Onward {
        /** More of the same show has aired since: play on from there. */
        class More(val url: String) : Onward()
        /** Caught up (or the show is over): the channel, live. */
        class Live(val url: String, val name: String) : Onward()
    }

    /** Moves [intent] (the player's) on to what comes next; null if it is not playing catch-up. */
    fun onward(context: android.content.Context, intent: Intent): Onward? {
        val live = intent.getStringExtra(LIVE) ?: return null
        val reached = intent.getLongExtra(PART_END, 0)
        val showEnd = intent.getLongExtra(SHOW_END, 0)
        val now = System.currentTimeMillis()
        // Only part of the show had aired when it was asked for, and a good stretch has aired since.
        if (reached < showEnd - 60_000L && now - reached > 3 * 60_000L) {
            part(context, live, reached, showEnd)?.let { (url, end) ->
                intent.putExtra(PART_END, end)
                return Onward.More(url)
            }
        }
        return live(intent)
    }

    /** Leaves catch-up for the channel's live stream; null if [intent] is not playing catch-up. */
    fun live(intent: Intent): Onward.Live? {
        val url = intent.getStringExtra(LIVE) ?: return null
        val name = intent.getStringExtra(NAME).orEmpty()
        listOf(LIVE, NAME, PART_END, SHOW_END).forEach { intent.removeExtra(it) }
        return Onward.Live(url, name)
    }

    fun pastPrograms(activity: AppCompatActivity, channel: Channel, name: String) {
        Toast.makeText(activity, "Getting past programs...", Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch {
            val list = runCatching { Catchup.programs(activity, channel.streamUrl) }.getOrNull()
            if (activity.isFinishing) return@launch
            if (list.isNullOrEmpty()) {
                Toast.makeText(activity,
                    if (list == null) "The provider did not answer. Try again." else "No past programs are listed for this channel",
                    Toast.LENGTH_LONG).show()
                return@launch
            }
            val day = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
            val now = System.currentTimeMillis()
            val rows = list.map { day.format(Date(it.start)) + "   " + it.title + if (it.stop > now) "   (on now)" else "" }
            AlertDialog.Builder(activity).setTitle("Past programs on $name")
                .setItems(rows.toTypedArray()) { _, i -> play(activity, channel, list[i].title, list[i].start, list[i].stop) }
                .show()
        }
    }
}
