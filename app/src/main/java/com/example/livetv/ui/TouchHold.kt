package com.example.livetv.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.livetv.R

/**
 * What holding OK does, for a remote and for a finger. The remote's hold is judged from the key repeats (see
 * [HoldOk]); the long-click listener answers only a finger, so nothing runs twice.
 */
fun View.onHold(action: Runnable) {
    setTag(R.id.tag_long_press, action)
    setOnLongClickListener { if (isInTouchMode) { action.run(); true } else false }
}

/**
 * Moving a channel, group, playlist or button takes arrow keys, which a touch screen does not have. This puts them on
 * screen: each button sends the key the remote would, so the move itself works the same way. Nothing is shown to a
 * remote. The layer covers the screen, so nothing else can be touched until the move ends.
 */
object MoveBar {
    private const val TAG = "move_bar"

    fun showing(activity: Activity) = content(activity).findViewWithTag<View>(TAG) != null

    /**
     * [sideways] for buttons that move left and right; otherwise up and down. The bar goes away by itself when
     * [moving] turns false. [target] is what is being moved: it gets an outline, as there is no highlight by touch.
     */
    fun show(activity: Activity, sideways: Boolean = false, moving: () -> Boolean, target: () -> View?) {
        if (!activity.window.decorView.isInTouchMode || showing(activity)) return
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun box(fill: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(10).toFloat() }

        val layer = FrameLayout(activity).apply { tag = TAG; isClickable = true; isFocusable = false; elevation = dp(30).toFloat() }
        var outlined: View? = null
        fun end() {
            outlined?.foreground = null
            (layer.parent as? ViewGroup)?.removeView(layer)
        }
        fun outline() {
            val now = target()
            if (now !== outlined) outlined?.foreground = null
            outlined = now ?: return
            if (now.foreground == null) {
                now.foreground = GradientDrawable().apply { setStroke(dp(3), Color.WHITE); cornerRadius = dp(8).toFloat() }
                now.requestRectangleOnScreen(Rect(0, 0, now.width, now.height), true)
            }
        }
        val check = object : Runnable {
            override fun run() {
                if (!moving()) return end()
                outline()
                layer.postDelayed(this, 150)
            }
        }

        val bar = LinearLayout(activity).apply {
            orientation = if (sideways) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            background = box(0xE6101216.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun button(label: String, description: String, code: Int) = bar.addView(TextView(activity).apply {
            text = label
            contentDescription = description
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = box(0x33FFFFFF)
            minWidth = dp(96); minHeight = dp(60)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            isFocusable = false
            setOnClickListener {
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                if (!moving()) end() else layer.post { outline() }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })

        if (sideways) {
            button("\u25C0", "Move left", KeyEvent.KEYCODE_DPAD_LEFT)
            button("\u25B6", "Move right", KeyEvent.KEYCODE_DPAD_RIGHT)
        } else {
            button("\u25B2", "Move up", KeyEvent.KEYCODE_DPAD_UP)
            button("\u25BC", "Move down", KeyEvent.KEYCODE_DPAD_DOWN)
        }
        button("Put here", "Put it here", KeyEvent.KEYCODE_DPAD_CENTER)
        button("Cancel", "Cancel the move", KeyEvent.KEYCODE_BACK)

        // Out of the way of what is moving: the player's buttons are at the bottom, the lists are on the left.
        val place = if (sideways) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL or Gravity.END
        layer.addView(bar, FrameLayout.LayoutParams(-2, -2, place).apply { setMargins(dp(16), dp(40), dp(16), dp(16)) })
        content(activity).addView(layer, ViewGroup.LayoutParams(-1, -1))
        layer.post(check)
    }

    private fun content(activity: Activity) = activity.findViewById<ViewGroup>(android.R.id.content)
}
