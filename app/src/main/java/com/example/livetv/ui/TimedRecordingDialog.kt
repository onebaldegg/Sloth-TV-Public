package com.example.livetv.ui

import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
 * Records a channel between two clock times the user picks, with no help from the guide: for pay-per-view and other
 * events the guide does not list. Exactly those times are recorded (no minutes early or late are added). A stop time
 * that is not after the start time means the next day.
 */
object TimedRecordingDialog {

    private const val DAYS = 14

    fun show(a: AppCompatActivity, channel: Channel, name: String, onScheduled: () -> Unit) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        val dayFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        val opened = System.currentTimeMillis()      // the days listed are counted from here, even past midnight

        // Suggest the next half hour, for three hours.
        val half = 30 * 60_000L
        val suggestedStart = (opened / half + 1) * half
        val suggestedStop = suggestedStart + 3 * 60 * 60_000L

        val days = (0 until DAYS).map { n ->
            val date = dayFmt.format(Date(StopTime.on(opened, n, 12, 0, true)))
            when (n) { 0 -> "Today, $date"; 1 -> "Tomorrow, $date"; else -> date }
        }
        val firstDay = if (Calendar.getInstance().apply { timeInMillis = opened }.get(Calendar.DAY_OF_YEAR) ==
            Calendar.getInstance().apply { timeInMillis = suggestedStart }.get(Calendar.DAY_OF_YEAR)) 0 else 1
        val day = RecordUi.dropDown(a, days, firstDay)

        val hours = (1..12).toList()
        val minutes = (0 until 60 step StopTime.STEP).toList()
        class Clock(suggested: Long) {
            private val c = Calendar.getInstance().apply { timeInMillis = suggested }
            val hour = RecordUi.dropDown(a, hours.map { it.toString() }, hours.indexOf(((c.get(Calendar.HOUR) + 11) % 12) + 1))
            val minute = RecordUi.dropDown(a, minutes.map { "%02d".format(it) }, c.get(Calendar.MINUTE) / StopTime.STEP)
            val amPm = RecordUi.dropDown(a, listOf("AM", "PM"), if (c.get(Calendar.AM_PM) == Calendar.PM) 1 else 0)
            val lists: List<Spinner> = listOf(hour, minute, amPm)
            val h get() = hours[hour.selectedItemPosition]
            val m get() = minutes[minute.selectedItemPosition]
            val pm get() = amPm.selectedItemPosition == 1
            fun row(label: String) = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
                addView(TextView(a).apply { text = label; textSize = 15f }, LinearLayout.LayoutParams(dp(60), -2))
                addView(hour, LinearLayout.LayoutParams(dp(90), -2))
                addView(TextView(a).apply { text = ":"; textSize = 20f; setPadding(dp(8), 0, dp(8), 0) })
                addView(minute, LinearLayout.LayoutParams(dp(90), -2))
                addView(amPm, LinearLayout.LayoutParams(dp(90), -2).apply { marginStart = dp(14) })
            }
        }
        val from = Clock(suggestedStart)
        val to = Clock(suggestedStop)

        fun startAt() = StopTime.on(opened, day.selectedItemPosition, from.h, from.m, from.pm)
        fun stopAt() = StopTime.next(startAt(), to.h, to.m, to.pm)

        val title = EditText(a).apply {
            id = View.generateViewId()
            hint = "Name (optional), for example the event"
            setSingleLine()
            textSize = 15f
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(100))
        }
        val result = TextView(a).apply { textSize = 15f; setPadding(0, dp(10), 0, 0) }
        fun describe() {
            val start = startAt()
            val stop = stopAt()
            val total = ((stop - start) / 60_000L).toInt()
            val length = (if (total >= 60) "${total / 60} hr " else "") + "${total % 60} min"
            val now = System.currentTimeMillis()
            result.text = when {
                stop <= now -> "That time has already passed."
                start <= now -> "Starts now and records until ${timeFmt.format(Date(stop))}."
                else -> "Records ${dayFmt.format(Date(start))}, ${timeFmt.format(Date(start))} to " +
                    "${timeFmt.format(Date(stop))}  ($length)"
            }
        }
        val onPick = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = describe()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        (listOf(day) + from.lists + to.lists).forEach { it.onItemSelectedListener = onPick }

        val form = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(day, LinearLayout.LayoutParams(dp(260), -2))
            addView(from.row("Start"))
            addView(to.row("Stop"))
            addView(title)
            addView(result)
        }
        describe()

        val dialog = AlertDialog.Builder(a)
            .setTitle("Record $name")
            .setView(ScrollView(a).apply { addView(form) })
            .setPositiveButton("Schedule", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        day.post { day.requestFocus() }
        val schedule = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        schedule.setOnClickListener {
            val start = startAt()
            val stop = stopAt()
            val now = System.currentTimeMillis()
            if (stop <= now) {
                Toast.makeText(a, "That time has already passed", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val called = title.text.toString().trim().ifEmpty { name }
            dialog.dismiss()
            a.lifecycleScope.launch {
                val id = RecordingManager(a).schedule(channel, called, maxOf(start, now), stop, prePad = 0, postPad = 0)
                Toast.makeText(a, when {
                    id >= 0 -> "Recording scheduled: $called"
                    id == RecordingManager.NO_CONNECTION -> "No free connection: another recording is already set for that time"
                    else -> "Already recording this"
                }, Toast.LENGTH_LONG).show()
                if (id >= 0) onScheduled()
            }
        }
    }
}
