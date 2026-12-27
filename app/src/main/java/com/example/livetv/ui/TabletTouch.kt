package com.example.livetv.ui

import android.content.Context
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Tablet build only: touch gestures on the video, standing in for the remote. */
class TabletTouch(
    private val view: View,
    private val onTap: () -> Unit,
    private val onDoubleTap: () -> Unit,
    private val onHold: () -> Unit,
    private val onSwipe: (dx: Int, dy: Int) -> Unit,
) : View.OnTouchListener {
    private var volumeDrag = false
    private var dragged = 0f

    private val detector = GestureDetector(view.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            volumeDrag = e.x > view.width * 2 / 3
            dragged = 0f
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { this@TabletTouch.onDoubleTap(); return true }
        override fun onLongPress(e: MotionEvent) = onHold()

        /** Dragging up or down on the right third changes the volume, one step at a time. */
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!volumeDrag) return false
            dragged += distanceY
            val step = 32 * view.resources.displayMetrics.density
            val audio = view.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            while (abs(dragged) >= step) {
                val up = dragged > 0
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                dragged += if (up) -step else step
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            val start = e1 ?: return false
            val x = e2.x - start.x
            val y = e2.y - start.y
            val min = 60 * view.resources.displayMetrics.density
            if (abs(x) > abs(y)) { if (abs(x) > min) onSwipe(if (x > 0) 1 else -1, 0) }
            else if (!volumeDrag && abs(y) > min) onSwipe(0, if (y < 0) 1 else -1)
            return true
        }
    })

    override fun onTouch(v: View, event: MotionEvent): Boolean { detector.onTouchEvent(event); return true }
}
