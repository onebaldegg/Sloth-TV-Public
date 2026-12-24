package com.example.livetv.ai

import android.content.Context
import com.example.livetv.data.ChannelNames
import com.example.livetv.data.ChannelPrefs
import com.example.livetv.recording.RecordingManager
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SLOTH scheduling and cancelling recordings. As with every SLOTH change, a request only becomes a [Personalize.Change]
 * that waits for the user's yes; a blocked channel also needs the PIN. Finished recordings are out of its reach.
 */
class RecordingActions(
    private val context: Context,
    private val channels: ChannelActions,
    private val pending: MutableList<Personalize.Change>
) {
    private val manager = RecordingManager(context)
    private val whenFmt = SimpleDateFormat("EEE, MMM d, h:mm a", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    private fun fail(message: String) = JSONObject().put("error", message)
    private fun waiting() = JSONObject().put("status", "Shown to the user to confirm. Not changed yet.")

    suspend fun list(): JSONObject {
        val names = ChannelNames.from(context)
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("recordings", JSONArray().also { all ->
                for (s in manager.upcoming()) if (!ChannelPrefs.needsPin(context, s.streamUrl)) all.put(JSONObject()
                    .put("id", s.id).put("name", s.title).put("channel", names.current(s.streamUrl, s.channelName))
                    .put("start", whenFmt.format(Date(s.startMillis))).put("stop", whenFmt.format(Date(s.endMillis)))
                    .put("running", s.startMillis <= now))
            })
            .put("series", JSONArray().also { all ->
                for (r in manager.seriesRules()) if (!ChannelPrefs.needsPin(context, r.streamUrl)) all.put(JSONObject()
                    .put("id", r.id).put("title", r.titlePattern).put("channel", names.current(r.streamUrl, r.channelName)))
            })
    }

    fun schedule(channel: String, playlist: String, date: String, start: String, stop: String, name: String): JSONObject {
        val (c, error) = channels.channel(channel, playlist)
        if (c == null) return error!!
        val times = RecordingTimes.parse(System.currentTimeMillis(), date, start, stop)
            ?: return fail("Give start and stop as HH:mm and date as yyyy-MM-dd, within the next two weeks, not already over.")
        val (from, to) = times
        val shown = ChannelNames.from(context).current(c.streamUrl, c.name)
        val called = name.trim().take(100).ifEmpty { shown }
        pending += Personalize.Change(
            "Record $shown, ${whenFmt.format(Date(from))} to ${timeFmt.format(Date(to))}" +
                (if (called != shown) " as \"$called\"" else ""),
            lockedUrl = c.streamUrl
        ) { ctx ->
            val recorder = RecordingManager(ctx)
            val id = recorder.schedule(c, called, maxOf(from, System.currentTimeMillis()), to, prePad = 0, postPad = 0)
            check(id != RecordingManager.NO_CONNECTION) { "No free connection: another recording is already set for that time." }
            check(id != RecordingManager.ALREADY) { "That is already set to record." }
            val app = ctx.applicationContext
            val undo: () -> Unit = {
                later { RecordingManager(app).upcoming().firstOrNull { it.id == id }?.let { RecordingManager(app).cancel(it) } }
            }
            undo
        }
        return waiting()
    }

    suspend fun cancel(id: Long, series: Boolean): JSONObject {
        if (series) {
            val rule = manager.seriesRules().firstOrNull { it.id == id } ?: return fail("No series has that id.")
            pending += Personalize.Change("Stop recording the series \"${rule.titlePattern}\"", lockedUrl = rule.streamUrl,
                permanent = true) { ctx ->
                RecordingManager(ctx).removeSeries(rule)
                val nothing: () -> Unit = {}
                nothing
            }
            return waiting()
        }
        val item = manager.upcoming().firstOrNull { it.id == id } ?: return fail("No recording has that id.")
        val running = item.startMillis <= System.currentTimeMillis()
        pending += Personalize.Change(
            (if (running) "Stop the recording \"" else "Cancel the recording \"") + item.title + "\", " +
                whenFmt.format(Date(item.startMillis)),
            lockedUrl = item.streamUrl, permanent = true
        ) { ctx ->
            RecordingManager(ctx).cancel(item)
            val nothing: () -> Unit = {}
            nothing
        }
        return waiting()
    }

    private fun later(block: suspend () -> Unit) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { block() } }
    }
}
