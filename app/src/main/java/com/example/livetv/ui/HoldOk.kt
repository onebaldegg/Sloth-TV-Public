package com.example.livetv.ui

import android.view.KeyEvent
import android.view.View
import com.example.livetv.R

/**
 * Holding OK on a button that carries an action in [R.id.tag_long_press], judged from the remote's repeats, the same
 * way the guide does it. Call from the activity's dispatchKeyEvent; true when the key was used here.
 */
class HoldOk {
    private var done = false

    fun handle(event: KeyEvent, focused: View?): Boolean {
        val k = event.keyCode
        if (k != KeyEvent.KEYCODE_DPAD_CENTER && k != KeyEvent.KEYCODE_ENTER && k != KeyEvent.KEYCODE_NUMPAD_ENTER) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        // A new press starts fresh (the menu opened by a hold may have received the release instead of us).
        if (down && event.repeatCount == 0) { done = false; return false }
        if (done) { if (!down) done = false; return true }
        if (!down) return false
        val action = focused?.getTag(R.id.tag_long_press) as? Runnable ?: return false
        done = true
        focused.isPressed = false
        action.run()
        return true
    }
}
