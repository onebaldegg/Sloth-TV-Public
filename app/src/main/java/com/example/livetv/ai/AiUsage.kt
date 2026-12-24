package com.example.livetv.ai

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Counts what the assistant uses each day on this device: requests sent to the AI service, the tokens it reports
 * back, and how often it refused for a usage limit. Only numbers are kept, never what was asked.
 */
object AiUsage {

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("ai_usage", Context.MODE_PRIVATE)
    }

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    @Synchronized
    private fun add(vararg amounts: Pair<String, Long>) {
        val p = prefs ?: return
        val edit = p.edit()
        if (p.getString("day", "") != today()) edit.clear().putString("day", today())
        val fresh = p.getString("day", "") != today()
        for ((key, amount) in amounts) edit.putLong(key, (if (fresh) 0L else p.getLong(key, 0L)) + amount)
        edit.apply()
    }

    /** One answered request. [input] and [output] are tokens (output includes the model's "thinking"). */
    fun request(model: String, input: Long, output: Long) {
        Log.i("SlothAI", "request ok: $model, $input tokens in, $output out")
        add("requests" to 1L, "input" to input, "output" to output)
    }

    /** The service refused. [detail] names the limit when the service says which one. */
    fun refused(model: String, code: Int, detail: String) {
        Log.w("SlothAI", "request refused: $model, HTTP $code $detail")
        if (code == 429) add("limited" to 1L)
    }

    fun todayText(): String {
        val p = prefs ?: return "No AI use yet today."
        if (p.getString("day", "") != today()) return "No AI use yet today."
        return "Today on this TV: %,d requests answered, %,d tokens sent, %,d tokens received, %,d refused for a usage limit."
            .format(p.getLong("requests", 0), p.getLong("input", 0), p.getLong("output", 0), p.getLong("limited", 0))
    }
}
