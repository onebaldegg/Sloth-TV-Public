package com.example.livetv.ui

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.livetv.model.Channel
import com.example.livetv.recording.RecordingManager
import com.example.livetv.recording.StopTime
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The two "record now" choices, shared by the player (hold OK) and the TV guide (hold OK on a program):
 * until the program ends (plus the minutes in Settings → Recordings), or until a time you pick.
 */
object RecordUi {

    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    /** Minutes after a program ends that recordings keep going (Settings → Recordings). */
    fun postPadMinutes(a: AppCompatActivity): Int = (RecordingManager(a).postPadMs / 60_000L).toInt()

    /** "Record now until the program ends" — plus the configured minutes after it. */
    fun untilProgramEnd(a: AppCompatActivity, channel: Channel, title: String, programStop: Long) {
        a.lifecycleScope.launch {
            val mgr = RecordingManager(a)
            val id = mgr.schedule(channel, title, System.currentTimeMillis(), programStop, prePad = 0)
            val until = timeFmt.format(Date(programStop + mgr.postPadMs))
            Toast.makeText(a, when {
                id >= 0 -> "Recording $title until $until"
                id == RecordingManager.NO_CONNECTION -> "No free connection: another recording is already set for that time"
                else -> "Already recording this"
            }, Toast.LENGTH_LONG).show()
        }
    }

    /** A drop-down list that shows clearly when the remote is on it. */
    fun dropDown(a: AppCompatActivity, items: List<String>, selected: Int): Spinner {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        return Spinner(a, Spinner.MODE_DROPDOWN).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, items)
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(selected)
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = false        // so it is highlighted as soon as the dialog opens
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(0x33FFFFFF); setStroke(dp(2), 0xFFFFFFFF.toInt()); cornerRadius = dp(8).toFloat()
                })
                addState(intArrayOf(), GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = dp(8).toFloat() })
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
    }

    /**
     * "Record now until a set time…": you pick the clock time it ends from drop-down lists (hour, minute, AM/PM),
     * so it can run well past the scheduled end. A time already passed today means tomorrow.
     * With [programStart] it is a show still to come: the recording is scheduled to begin there (less the usual
     * minutes early) and the picked time is when it ends.
     */
    fun untilChosenTime(
        a: AppCompatActivity, channel: Channel, title: String, programStop: Long?, programStart: Long? = null
    ) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val now = System.currentTimeMillis()

        // Suggest the scheduled end plus the usual extra, to the minute; without guide data, an hour from now.
        val earliest = programStart ?: now                 // the end is the first such clock time after this
        val suggested = programStop?.let { it + RecordingManager(a).postPadMs }?.takeIf { it > earliest + 60_000L }
            ?: StopTime.roundUp(earliest + 3_600_000L)
        val start = Calendar.getInstance().apply { timeInMillis = suggested }

        val hours = (1..12).toList()
        // every five minutes, plus the suggested one (such as :01, a minute after a show ends)
        val minutes = ((0 until 60 step StopTime.STEP) + start.get(Calendar.MINUTE)).distinct().sorted()
        fun list(items: List<String>, selected: Int) = dropDown(a, items, selected)
        val hour = list(hours.map { it.toString() }, hours.indexOf(((start.get(Calendar.HOUR) + 11) % 12) + 1))
        val minute = list(minutes.map { "%02d".format(it) }, minutes.indexOf(start.get(Calendar.MINUTE)).coerceAtLeast(0))
        val half = list(listOf("AM", "PM"), if (start.get(Calendar.AM_PM) == Calendar.PM) 1 else 0)

        val explain = TextView(a).apply {
            textSize = 15f
            text = if (programStop != null) "This program is scheduled to end at ${timeFmt.format(Date(programStop))}.\nStop recording at:"
            else "No guide information for this channel.\nStop recording at:"
        }
        val result = TextView(a).apply { textSize = 15f; setPadding(0, dp(10), 0, 0) }
        fun chosen() = StopTime.next(maxOf(programStart ?: 0L, System.currentTimeMillis()), hours[hour.selectedItemPosition],
            minutes[minute.selectedItemPosition], half.selectedItemPosition == 1)
        fun describe() {
            val stop = chosen()
            val total = ((stop - System.currentTimeMillis()) / 60_000L).toInt()
            val today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR) ==
                Calendar.getInstance().apply { timeInMillis = stop }.get(Calendar.DAY_OF_YEAR)
            if (programStart != null) {
                val from = programStart - RecordingManager(a).prePadMs
                val long = ((stop - from) / 60_000L).toInt()
                result.text = "Records from ${timeFmt.format(Date(from))} until ${timeFmt.format(Date(stop))}  (" +
                    (if (long >= 60) "${long / 60} hr " else "") + "${long % 60} min)"
                return
            }
            result.text = "Records until ${timeFmt.format(Date(stop))} ${if (today) "today" else "tomorrow"}" +
                "  (" + (if (total >= 60) "${total / 60} hr " else "") + "${total % 60} min from now)"
        }
        val onPick = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = describe()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        listOf(hour, minute, half).forEach { it.onItemSelectedListener = onPick }

        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
            addView(hour, LinearLayout.LayoutParams(dp(90), -2))
            addView(TextView(a).apply { text = ":"; textSize = 20f; setPadding(dp(8), 0, dp(8), 0) })
            addView(minute, LinearLayout.LayoutParams(dp(90), -2))
            addView(half, LinearLayout.LayoutParams(dp(90), -2).apply { marginStart = dp(14) })
        }
        val form = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(explain); addView(row); addView(result)
        }
        describe()

        val dialog = AlertDialog.Builder(a)
            .setTitle(if (programStart != null) "Record this program" else "Record now")
            .setView(form)
            .setPositiveButton("Record") { _, _ ->
                val stop = chosen()
                a.lifecycleScope.launch {
                    val manager = RecordingManager(a)
                    val id = if (programStart != null) manager.schedule(channel, title, programStart, stop, postPad = 0)
                    else manager.schedule(channel, title, System.currentTimeMillis(), stop, prePad = 0, postPad = 0)
                    Toast.makeText(a, when {
                        id >= 0 -> (if (programStart != null) "Recording scheduled: $title, until " else "Recording $title until ") +
                            timeFmt.format(Date(stop))
                        id == RecordingManager.NO_CONNECTION -> "No free connection: another recording is already set for that time"
                        else -> "Already recording this"
                    }, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
        hour.post { hour.requestFocus() }         // OK opens its list; Down goes to Record
        val record = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        listOf(hour, minute, half).forEach { it.nextFocusDownId = record.id }
    }
}
