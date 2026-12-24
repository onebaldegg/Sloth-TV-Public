package com.example.livetv.data

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.example.livetv.model.Channel
import org.json.JSONObject

/**
 * User edits to channel names and numbers, kept on the device only and keyed by stream URL
 * (so they survive playlist refreshes). A channel's default number is its position in the
 * provider's list; an edited number moves it in the guide.
 */
class ChannelOverrides private constructor(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("channel_overrides", Context.MODE_PRIVATE)
    private val names = HashMap<String, String>()
    private val numbers = HashMap<String, Int>()

    init {
        runCatching {
            val o = JSONObject(UrlVault.open(prefs.getString(KEY, "{}") ?: "{}"))
            o.keys().forEach { url ->
                val e = o.getJSONObject(url)
                e.optString("n").takeIf { it.isNotBlank() }?.let { names[url] = it }
                if (e.has("num")) numbers[url] = e.getInt("num")
            }
        }
    }

    /** "Channel names editor" off = show the provider's names without losing your edits. */
    private val editorOn get() = com.example.livetv.settings.SettingsStore(app).getBool("names_editor", true)
    fun name(c: Channel): String = (if (editorOn) names[c.streamUrl] else null) ?: c.name
    fun nameIsEdited(c: Channel) = c.streamUrl in names
    /** Your name for the channel at [url], if you gave it one; for when only the address is at hand. */
    fun editedName(url: String): String? = if (editorOn) names[url] else null
    fun setName(url: String, name: String?) = set(url, name, numbers[url])
    fun number(c: Channel, default: Int): Int = numbers[c.streamUrl] ?: default
    fun isEdited(c: Channel) = c.streamUrl in names || c.streamUrl in numbers

    /** Goes up with every edit, so an open guide knows to arrange itself again. */
    var version = 0
        private set

    /** Blank name / null number clears that override. */
    fun set(url: String, name: String?, number: Int?) {
        if (name.isNullOrBlank()) names.remove(url) else names[url] = name.trim()
        if (number == null) numbers.remove(url) else numbers[url] = number
        val o = JSONObject()
        (names.keys + numbers.keys).toSet().forEach { u ->
            val e = JSONObject()
            names[u]?.let { e.put("n", it) }
            numbers[u]?.let { e.put("num", it) }
            o.put(u, e)
        }
        prefs.edit().putString(KEY, UrlVault.seal(o.toString())).apply()
        version++
    }

    /** "Edit channel" dialog: rename + renumber, or reset to the provider's values. */
    fun showEditDialog(context: Context, channel: Channel, defaultNumber: Int, onSaved: () -> Unit) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val nameBox = EditText(context).apply {
            setText(name(channel)); setSingleLine(); hint = "Channel name"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val numBox = EditText(context).apply {
            setText(number(channel, defaultNumber).toString()); setSingleLine(); hint = "Channel number"
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(context).apply { text = "Name" })
            addView(nameBox)
            addView(TextView(context).apply { text = "Number"; setPadding(0, pad / 2, 0, 0) })
            addView(numBox)
        }
        AlertDialog.Builder(context)
            .setTitle("Edit channel")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val newName = nameBox.text.toString().trim().takeIf { it.isNotBlank() && it != channel.name }
                val newNum = numBox.text.toString().trim().toIntOrNull()?.takeIf { it != defaultNumber }
                set(channel.streamUrl, newName, newNum)
                onSaved()
            }
            .setNeutralButton("Reset") { _, _ -> set(channel.streamUrl, null, null); onSaved() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        private const val KEY = "map"
        @Volatile private var instance: ChannelOverrides? = null
        /** After a restore: read the file again next time. */
        fun reset() { instance = null }
        fun get(context: Context): ChannelOverrides =
            instance ?: synchronized(this) { instance ?: ChannelOverrides(context).also { instance = it } }
    }
}
