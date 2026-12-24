package com.example.livetv.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.livetv.R
import com.example.livetv.data.ChannelNames
import com.example.livetv.data.GuideLoader
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.RecordingEntity
import com.example.livetv.recording.RecordingManager
import com.example.livetv.recording.RecordingMeta
import com.example.livetv.recording.RecordingService
import com.example.livetv.recording.RecordingStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lists captured recordings. On a recording: OK plays it, Right reaches PLAY and then DELETE (which asks for
 * confirmation first). Recordings made on a USB drive show as unavailable while it is unplugged. A recording you
 * left part-way through continues from there.
 */
@UnstableApi
class RecordingsActivity : OverlayActivity() {

    private lateinit var recordingList: RecyclerView
    private lateinit var empty: TextView
    private val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
    private var names = ChannelNames(emptyList()) { it.name }      // renamed channels; rebuilt with each list

    private fun channelOf(rec: RecordingEntity) =
        names.current(RecordingMeta.load(this, rec.filePath)?.streamUrl, rec.channelName)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)
        recordingList = findViewById(R.id.recordingList)
        empty = findViewById(R.id.empty)
        recordingList.layoutManager = LinearLayoutManager(this)
        tabRecorded = findViewById(R.id.tabRecorded)
        tabScheduled = findViewById(R.id.tabScheduled)
        applyTheme()
        tabRecorded.setOnClickListener { showTab(false) }
        tabScheduled.setOnClickListener { showTab(true) }
        findViewById<View>(R.id.newTimed).setOnClickListener { chooseChannel() }
        markTab()
    }

    /** Recording by the clock, for events the guide does not list: pick the channel in the TV guide, then the times. */
    private val pickChannel = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        findViewById<View>(R.id.recRoot).visibility = View.VISIBLE
        val url = result.data?.getStringExtra(WatchActivity.EXTRA_URL) ?: return@registerForActivityResult
        val name = result.data?.getStringExtra(WatchActivity.EXTRA_TITLE).orEmpty()
        lifecycleScope.launch {
            val channel = GuideLoader.load(this@RecordingsActivity)?.channels?.firstOrNull { it.streamUrl == url }
            if (channel == null) {
                Toast.makeText(this@RecordingsActivity, "That channel could not be found", Toast.LENGTH_LONG).show()
                return@launch
            }
            PinDialog.guard(this@RecordingsActivity, url) {
                TimedRecordingDialog.show(this@RecordingsActivity, channel, name.ifBlank { channel.name }) {
                    scheduledTab = true
                    markTab()
                    load(focusAt = -1)
                }
            }
        }
    }

    private fun chooseChannel() {
        findViewById<View>(R.id.recRoot).visibility = View.INVISIBLE      // the guide is see-through: keep this from showing under it
        pickChannel.launch(Intent(this, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_PICK, true))
    }

    private lateinit var tabRecorded: Button
    private lateinit var tabScheduled: Button
    private var scheduledTab = false
    private lateinit var palette: Palette

    /** The theme's colours over the channel that keeps playing behind (the same panel the guide uses). */
    private fun applyTheme() {
        palette = Themes.current(this)
        findViewById<View>(R.id.recRoot).setBackgroundColor(palette.contentPanel(Themes.panelAlpha(this)))
        findViewById<TextView>(R.id.recHeading).setTextColor(palette.text)
        empty.setTextColor(palette.textDim)
        val radius = resources.displayMetrics.density * 8
        for (tab in listOf(tabRecorded, tabScheduled, findViewById<Button>(R.id.newTimed))) {
            tab.background = palette.rowBackground(radius)
            tab.setTextColor(palette.titleColors())
        }
    }

    /** One row of either list, in the theme. */
    private fun style(row: View) {
        val radius = resources.displayMetrics.density * 8
        row.findViewById<View>(R.id.recMain).background = palette.rowBackground(radius)
        // the texts follow their row: dark on the highlight, the theme's colours otherwise
        row.findViewById<TextView>(R.id.recTitle).apply { isDuplicateParentStateEnabled = true; setTextColor(palette.titleColors()) }
        row.findViewById<TextView>(R.id.recSubtitle).apply { isDuplicateParentStateEnabled = true; setTextColor(palette.dimColors()) }
        row.findViewById<Button>(R.id.recPlay).apply { background = palette.rowBackground(radius); setTextColor(palette.titleColors()) }
        row.findViewById<Button>(R.id.recDelete).background = palette.rowBackground(radius)
    }

    /** Up from the first row goes to the tabs (the list would otherwise wrap to its last row). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP && event.action == android.view.KeyEvent.ACTION_DOWN) {
            val row = currentFocus?.let { recordingList.findContainingItemView(it) }
            if (row != null && recordingList.getChildAdapterPosition(row) == 0) {
                recordingList.scrollToPosition(0)
                (if (scheduledTab) tabScheduled else tabRecorded).requestFocus()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showTab(scheduled: Boolean) {
        scheduledTab = scheduled
        markTab()
        load(focusAt = -1)      // stay on the tab; Down goes into the list
    }

    private fun markTab() {
        for ((tab, on) in listOf(tabRecorded to !scheduledTab, tabScheduled to scheduledTab)) {
            tab.alpha = if (on) 1f else 0.55f
            tab.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
    }

    override fun onResume() {
        super.onResume()
        applyTheme()
        load()   // refresh status (RUNNING -> COMPLETED) and resume positions
    }

    /** @param focusAt the row to put the highlight on afterwards, or -1 to leave it where it is. */
    private fun load(focusAt: Int = 0) {
        if (scheduledTab) { loadScheduled(focusAt); return }
        lifecycleScope.launch {
            val dao = AppDatabase.get(this@RecordingsActivity).recordingDao()
            // A recording left "RUNNING" by an app that was closed or crashed is not running any more.
            if (!RecordingService.active) withContext(Dispatchers.IO) {
                for (r in dao.running()) dao.finish(
                    r.id, if (File(r.filePath).length() > 256 * 1024) RecordingEntity.COMPLETED else RecordingEntity.FAILED,
                    System.currentTimeMillis())
            }
            val items = dao.all()
            names = ChannelNames.from(this@RecordingsActivity)
            val where = RecordingStorage.chosen(this@RecordingsActivity)
            empty.text = "No recordings yet.\n" + (where?.let { "New recordings are saved to: ${it.label}\n${RecordingStorage.gb(it.free)} free" }
                ?: "No storage is available for recordings.")
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            recordingList.adapter = Adapter(items)
            focusRow(focusAt, items.size)
        }
    }

    private fun focusRow(focusAt: Int, count: Int) {
        if (focusAt < 0) return
        if (count == 0) { (if (scheduledTab) tabScheduled else tabRecorded).requestFocus(); return }
        val pos = focusAt.coerceIn(0, count - 1)
        recordingList.scrollToPosition(pos)
        recordingList.post {
            recordingList.findViewHolderForAdapterPosition(pos)?.itemView?.findViewById<View>(R.id.recMain)?.requestFocus()
        }
    }

    // ---------------------------------------------------------------- scheduled and series

    /** A line on the Scheduled tab: a series rule, or one planned recording. */
    private class Planned(val title: String, val detail: String, val button: String, val question: String,
                          val explain: String, val remove: suspend () -> Unit)

    private fun loadScheduled(focusAt: Int) {
        lifecycleScope.launch {
            val manager = RecordingManager(this@RecordingsActivity)
            val upcoming = manager.upcoming()
            val rules = manager.seriesRules()
            val now = System.currentTimeMillis()
            val end = SimpleDateFormat("h:mm a", Locale.getDefault())
            names = ChannelNames.from(this@RecordingsActivity)
            val rows = rules.map { r ->
                val channel = names.current(r.streamUrl, r.channelName)
                val n = upcoming.count { it.seriesRuleId == r.id }
                Planned("Series:  ${r.titlePattern}",
                    "$channel  -  Every showing is recorded  -  $n coming up", "STOP SERIES",
                    "Stop recording this series?",
                    "\"${r.titlePattern}\" on $channel\n\nShowings that have not started are cancelled. Recordings you already have are kept.") {
                    manager.removeSeries(r)
                }
            } + upcoming.map { s ->
                val running = s.startMillis <= now && RecordingService.isRecording(s.streamUrl)
                val series = s.seriesRuleId != null && rules.any { it.id == s.seriesRuleId }
                val channel = names.current(s.streamUrl, s.channelName)
                val detail = listOfNotNull(channel, fmt.format(Date(s.startMillis)) + " to " + end.format(Date(s.endMillis)),
                    if (running) "Recording now" else "Scheduled", if (series) "Part of a series" else null).joinToString("  -  ")
                Planned(if (running) "●  ${s.title}" else s.title, detail, "CANCEL",
                    if (running) "Stop this recording?" else "Cancel this recording?",
                    "\"${s.title}\"\n$channel - ${fmt.format(Date(s.startMillis))}" +
                        (if (running) "\n\nWhat has been recorded so far is kept." else "") +
                        (if (series) "\n\nOnly this showing is cancelled. The series stays on." else "")) {
                    manager.cancel(s)
                }
            }
            if (!scheduledTab) return@launch
            empty.text = "Nothing is scheduled.\nIn the TV guide, hold OK on a program to record it or its series,\nor choose + SET A TIME to record a channel between two times."
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            recordingList.adapter = PlannedAdapter(rows)
            focusRow(focusAt, rows.size)
        }
    }

    private fun confirmRemove(row: Planned, position: Int) {
        val dlg = AlertDialog.Builder(this)
            .setTitle(row.question)
            .setMessage(row.explain)
            .setPositiveButton("Yes") { _, _ ->
                lifecycleScope.launch {
                    row.remove()
                    load(position)
                }
            }
            .setNegativeButton("No", null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private inner class PlannedAdapter(private val rows: List<Planned>) : RecyclerView.Adapter<PlannedAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false)
            style(v)
            v.findViewById<View>(R.id.recPlay).visibility = View.GONE
            v.findViewById<View>(R.id.recMain).nextFocusRightId = R.id.recDelete
            v.findViewById<Button>(R.id.recDelete).apply {
                nextFocusLeftId = R.id.recMain
                layoutParams.width = (160 * resources.displayMetrics.density).toInt()
            }
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = rows[position]
            holder.itemView.findViewById<TextView>(R.id.recTitle).text = row.title
            holder.itemView.findViewById<TextView>(R.id.recSubtitle).text = row.detail
            val button = holder.itemView.findViewById<Button>(R.id.recDelete)
            button.text = row.button
            val ask = View.OnClickListener { confirmRemove(row, holder.bindingAdapterPosition.coerceAtLeast(0)) }
            button.setOnClickListener(ask)
            holder.itemView.findViewById<View>(R.id.recMain).setOnClickListener(ask)
        }

        override fun getItemCount() = rows.size
    }

    private fun play(rec: RecordingEntity) {
        if (rec.status == RecordingEntity.RUNNING) {
            Toast.makeText(this, "Still recording. Stop it first.", Toast.LENGTH_SHORT).show()
            return
        }
        val file = File(rec.filePath)
        if (!file.exists()) {
            Toast.makeText(this, "The file is not available. Is the USB drive connected?", Toast.LENGTH_LONG).show()
            return
        }
        if (file.length() == 0L) {
            Toast.makeText(this, "This recording is empty", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, WatchActivity::class.java).apply {
            putExtra(WatchActivity.EXTRA_URL, Uri.fromFile(file).toString())
            putExtra(WatchActivity.EXTRA_TITLE, rec.title)
            putExtra(WatchActivity.EXTRA_IS_VOD, true)              // seekable, and not remembered as a live channel
            putExtra(WatchActivity.EXTRA_VOD_MODE, "recordings")
            putExtra(WatchActivity.EXTRA_REC_CHANNEL, channelOf(rec))
            putExtra(WatchActivity.EXTRA_REC_STARTED, rec.startMillis)
        })
    }

    private fun confirmDelete(rec: RecordingEntity, position: Int) {
        if (rec.status == RecordingEntity.RUNNING && RecordingService.active) {
            Toast.makeText(this, "Still recording. Stop it before deleting.", Toast.LENGTH_LONG).show()
            return
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Delete recording?")
            .setMessage("\"${rec.title}\"\n${channelOf(rec)} - ${fmt.format(Date(rec.startMillis))}\n\nThe file is removed from the drive and cannot be recovered.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        val f = File(rec.filePath)
                        val gone = !f.exists() || f.delete()
                        if (gone) {
                            AppDatabase.get(this@RecordingsActivity).recordingDao().delete(rec)
                            RecordingMeta.delete(this@RecordingsActivity, rec.filePath)
                        }
                        gone
                    }
                    Toast.makeText(this@RecordingsActivity,
                        if (removed) "Deleted" else "Could not delete the file", Toast.LENGTH_SHORT).show()
                    load(position)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()      // the safe choice is highlighted first
    }

    private fun size(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / 1073741824.0) else "%d MB".format(bytes shr 20)

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private inner class Adapter(private val items: List<RecordingEntity>) : RecyclerView.Adapter<Adapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val main: View = v.findViewById(R.id.recMain)
            val title: TextView = v.findViewById(R.id.recTitle)
            val subtitle: TextView = v.findViewById(R.id.recSubtitle)
            val play: Button = v.findViewById(R.id.recPlay)
            val delete: Button = v.findViewById(R.id.recDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false).also { style(it) })

        override fun onBindViewHolder(holder: VH, position: Int) {
            val rec = items[position]
            val file = File(rec.filePath)
            val running = rec.status == RecordingEntity.RUNNING
            holder.title.text = if (running) "●  ${rec.title}" else rec.title
            val status = when {
                running -> "Recording now"
                rec.status == RecordingEntity.FAILED -> "Failed"
                !file.exists() -> "Not available (drive disconnected?)"
                else -> "Recorded"
            }
            val extras = mutableListOf<String>()
            if (file.exists()) extras += size(file.length())
            val end = rec.endMillis
            if (end != null && end > rec.startMillis) extras += "${(end - rec.startMillis) / 60000} min"
            val resume = RecordingMeta.resume(this@RecordingsActivity, rec.filePath)
            if (resume > 0) extras += "Continue from ${clock(resume)}"
            holder.subtitle.text = (listOf(channelOf(rec), status, fmt.format(Date(rec.startMillis))) + extras).joinToString("  -  ")
            holder.play.text = if (running) "STOP" else if (resume > 0) "RESUME" else "PLAY"
            val act = {
                if (running) { RecordingService.stopFile(this@RecordingsActivity, rec.filePath); recordingList.postDelayed({ load(position) }, 1500); Unit }
                else play(rec)
            }
            holder.main.setOnClickListener { act() }
            holder.play.setOnClickListener { act() }
            holder.delete.setOnClickListener { confirmDelete(rec, holder.bindingAdapterPosition.coerceAtLeast(0)) }
        }

        override fun getItemCount() = items.size
    }
}
