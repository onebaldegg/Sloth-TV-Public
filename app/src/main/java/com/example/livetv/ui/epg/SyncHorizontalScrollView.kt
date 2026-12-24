package com.example.livetv.ui.epg

import android.content.Context
import android.util.AttributeSet
import android.widget.HorizontalScrollView

/**
 * A HorizontalScrollView that reports its scrolling to a shared [EpgScrollSync] so
 * the whole EPG grid scrolls as one. When the D-pad moves focus to a program cell
 * off-screen, the framework auto-scrolls this view to reveal it — and that scroll
 * is mirrored to every other row and the time header automatically.
 */
class SyncHorizontalScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    var controller: EpgScrollSync? = null
        set(value) {
            if (field === value) return
            field?.unregister(this)
            field = value
            value?.register(this)
        }

    private var layingOut = false

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect?): Int =
        if (controller?.holdColumn == true) 0 else super.computeScrollDeltaToGetChildRectOnScreen(rect)

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        keepTitlesInView()
        if (!layingOut) controller?.onScrolled(this, l)
    }

    /** A new row can only take the shared position once it has been measured; it must not move the others. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layingOut = true
        super.onLayout(changed, l, t, r, b)
        controller?.let { if (scrollX != it.scrollX) scrollTo(it.scrollX, 0) }
        layingOut = false
        keepTitlesInView()
    }

    /** Tells the program blocks cut off by the left edge how much of them is out of sight. */
    private fun keepTitlesInView() {
        val lane = getChildAt(0) as? android.view.ViewGroup ?: return
        val x = scrollX
        for (i in 0 until lane.childCount) {
            val cell = lane.getChildAt(i) as? ProgramCell ?: continue
            cell.hideLeft(if (cell.left < x && cell.right > x) x - cell.left else 0)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        controller?.register(this)
    }

    override fun onDetachedFromWindow() {
        controller?.unregister(this)
        super.onDetachedFromWindow()
    }
}
