package com.example.livetv.ui

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.example.livetv.data.MenuArea
import com.example.livetv.data.MenuLayouts

/**
 * Puts the main menu's buttons in the saved order, and moves one with Up/Down after "Move" is chosen from its
 * hold-OK menu. Log out is not arranged: it stays at the bottom.
 */
class MainMenu(private val activity: Activity, private val buttonIds: Map<String, Int>, private val logoutId: Int) {

    private var moving: String? = null
    private var before: com.example.livetv.data.MenuLayout? = null
    private var pressed = 0          // the key whose press was seen while moving

    private fun view(id: String): View = activity.findViewById(buttonIds.getValue(id))

    /** Order and visibility as saved. Call again whenever they may have changed. */
    fun apply() {
        val layout = MenuLayouts.load(activity)
        val views = layout.main.map { view(it) }
        val panel = views.first().parent as ViewGroup
        val at = views.minOf { panel.indexOfChild(it) }
        val focused = views.firstOrNull { it.hasFocus() }
        if (views.indices.any { panel.indexOfChild(views[it]) != at + it }) {
            views.forEach { panel.removeView(it) }
            views.forEachIndexed { i, v -> panel.addView(v, at + i) }
        }
        layout.main.forEachIndexed { i, id ->
            views[i].visibility = if (layout.isHidden(MenuArea.MAIN, id)) View.GONE else View.VISIBLE
        }
        (layout.visible(MenuArea.MAIN).map { view(it) } + activity.findViewById<View>(logoutId))
            .chainVertically(wrap = false)
        focused?.takeIf { it.visibility == View.VISIBLE }?.requestFocus()
    }

    /** The hold-OK menu for the button [id]. */
    fun arrange(id: String) {
        val at = MenuLayouts.load(activity).visible(MenuArea.MAIN).indexOf(id)
        ArrangeDialog.show(activity, MenuArea.MAIN, id,
        startMove = {
            moving = id
            before = MenuLayouts.load(activity)
            view(id).post { view(id).requestFocus() }
            MoveBar.show(activity, moving = { moving != null }) { view(id) }
            Toast.makeText(activity, "Up or Down to move it, OK to put it there, Back to cancel", Toast.LENGTH_LONG).show()
        },
        changed = { focus ->
            apply()
            val shown = MenuLayouts.load(activity).visible(MenuArea.MAIN)
            // after hiding a button the highlight stays where it was
            val next = focus ?: id.takeIf { it in shown } ?: shown[at.coerceIn(0, shown.lastIndex)]
            view(next).post { view(next).requestFocus() }
        })
    }

    /** While a button is being moved the arrow keys move it. True when the key was used here. */
    fun handleKey(event: KeyEvent): Boolean {
        val id = moving ?: return false
        val k = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount == 0) pressed = k
        val released = event.action == KeyEvent.ACTION_UP && pressed == k
        when (k) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                val step = if (k == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                MenuLayouts.save(activity, MenuLayouts.load(activity).shift(id, MenuArea.MAIN, step))
                apply()
                view(id).requestFocus()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (released) moving = null
            KeyEvent.KEYCODE_BACK -> if (released) {
                before?.let { MenuLayouts.save(activity, it) }
                moving = null
                apply()
                view(id).requestFocus()
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Unit      // stay on the button
            else -> return false
        }
        return true
    }
}
