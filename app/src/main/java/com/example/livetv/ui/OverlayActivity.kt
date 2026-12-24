package com.example.livetv.ui

import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity

/**
 * Base for every screen that opens over the live channel (menu, TV guide, settings, movies, shows,
 * recordings). Holding Back on any of them clears every overlay at once and leaves only the
 * playing channel on screen. A normal tap of Back still steps back one level as before.
 */
open class OverlayActivity : AppCompatActivity() {

    /** The remote's microphone / assistant button. Overlays open the assistant; the assistant itself starts listening. */
    protected open fun onAssistKey() {
        startActivity(android.content.Intent(this, AssistantActivity::class.java))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ASSIST || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || keyCode == KeyEvent.KEYCODE_SEARCH) {
            onAssistKey(); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            WatchActivity.clearOverlays(this)
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }
}
