package com.example.livetv.ui

import android.app.Activity
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.example.livetv.data.ChannelPrefs
import com.example.livetv.data.PinGuard

/** The 4-digit parental PIN: asking for it, and creating it the first time. */
object PinDialog {

    private fun enter(a: Activity, title: String, message: String, onCancel: () -> Unit, counted: Boolean = false, onPin: (String) -> Boolean) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "4 digits"; setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val box = FrameLayout(a).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dlg = AlertDialog.Builder(a).setTitle(title).setMessage(message).setView(box)
            .setPositiveButton("OK", null).setNegativeButton("Cancel") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }.create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dlg.show()
        fun submit() {
            val p = input.text.toString()
            if (counted) {
                val wait = PinGuard.remainingMs(a)
                if (wait > 0) {
                    Toast.makeText(a, "Too many wrong tries. Try again in ${PinGuard.describe(wait)}.", Toast.LENGTH_LONG).show()
                    input.setText(""); return
                }
            }
            if (p.length == 4 && onPin(p)) { if (counted) PinGuard.reset(a); dlg.dismiss() }
            else {
                val said = when {
                    p.length != 4 -> "Enter 4 digits"
                    counted -> PinGuard.failed(a).let { w -> if (w > 0) "Wrong PIN. Try again in ${PinGuard.describe(w)}." else "Wrong PIN" }
                    else -> "Wrong PIN"
                }
                Toast.makeText(a, said, Toast.LENGTH_LONG).show(); input.setText("")
            }
        }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        input.setOnEditorActionListener { v, _, _ ->
            (a.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
            true
        }
        input.requestFocus()
    }

    /** Ask for the existing PIN, or create one if none is set. [onOk] runs only after success. */
    fun require(a: Activity, reason: String, onCancel: () -> Unit = {}, onOk: () -> Unit) {
        if (!ChannelPrefs.hasPin(a)) { create(a, onCancel, onOk = onOk); return }
        enter(a, "Parental PIN", reason, onCancel, counted = true) { p -> ChannelPrefs.checkPin(a, p).also { if (it) onOk() } }
    }

    /** Runs [action] straight away, or after the PIN when [url] is a blocked channel (recording would sidestep the block). */
    fun guard(a: Activity, url: String, action: () -> Unit) {
        if (!ChannelPrefs.needsPin(a, url)) action()
        else require(a, "This channel is locked. Enter your PIN to record it.", onOk = action)
    }

    fun create(a: Activity, onCancel: () -> Unit = {},
               why: String = "Choose 4 digits. You need them to watch or unblock blocked channels.", onOk: () -> Unit) {
        enter(a, "Create a parental PIN", why, onCancel) { first ->
            enter(a, "Confirm PIN", "Enter the same 4 digits again.", onCancel) { second ->
                if (second == first) {
                    ChannelPrefs.setPin(a, first)
                    Toast.makeText(a, "PIN saved", Toast.LENGTH_SHORT).show()
                    onOk(); true
                } else false
            }
            true
        }
    }
}
