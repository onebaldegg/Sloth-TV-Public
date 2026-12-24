package com.example.livetv.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * A vertical list built for a TV remote.
 *
 *  • Wraps around: Down on the last item goes to the first, Up on the first goes to the last.
 *  • Holds focus while you fast-scroll. Normally, when the next row hasn't been laid out yet,
 *    Android's focus search jumps to whatever is nearest below — often a different column (the
 *    groups list) — which "kicks you out" of the list. Here, if focus would leave the list
 *    vertically, we keep it, scroll the target row into view, and focus it once it exists.
 *  • Rows with several focusable cells (the TV guide) keep your horizontal position.
 */
class NavRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var wrapAround = true

    /** Lets the owner choose which cell of the next row to highlight (the guide: the one at the same time). */
    var pickCell: ((View) -> View?)? = null

    /**
     * When focus moves to a row that's off-screen, RecyclerView normally *animates* the scroll to it. Held down on
     * a remote, the selection then races ahead and the scroll lags behind. Scroll instantly instead so the
     * list stays with the selection.
     */
    override fun requestChildRectangleOnScreen(child: View, rect: android.graphics.Rect, immediate: Boolean): Boolean =
        super.requestChildRectangleOnScreen(child, rect, true)

    override fun focusSearch(focused: View, direction: Int): View? {
        // Fast paths. Android's FocusFinder looks at every focusable view in the window on each key press — with
        // hundreds of guide cells per row that is slow enough that scrolling lags behind the selection box.
        (layoutManager as? LinearLayoutManager)?.let { lm ->
            if (lm.orientation == LinearLayoutManager.VERTICAL) {
                if (direction == FOCUS_LEFT || direction == FOCUS_RIGHT) siblingInRow(focused, direction)?.let { return it }
                if (direction == FOCUS_UP || direction == FOCUS_DOWN) fastVertical(focused, direction, lm)?.let { return it }
            }
        }
        val result = super.focusSearch(focused, direction)
        if (direction != FOCUS_DOWN && direction != FOCUS_UP) return result
        val lm = layoutManager as? LinearLayoutManager ?: return result
        if (lm.orientation != LinearLayoutManager.VERTICAL) return result
        if (result != null && isInsideList(result)) return result          // an ordinary move inside the list

        val item = findContainingItemView(focused) ?: return result
        val pos = getChildAdapterPosition(item)
        val count = adapter?.itemCount ?: return result
        if (pos == NO_POSITION || count == 0) return result

        val down = direction == FOCUS_DOWN
        val target = stepFrom(pos, down, count) ?: return focused          // end of a non-wrapping list: stay put
        val loc = IntArray(2).also { focused.getLocationOnScreen(it) }
        val x = loc[0] + focused.width / 2
        scrollToPosition(target)
        focusWhenReady(target, down, x, tries = 12)
        return focused
    }

    /** Left/Right inside a row of cells: the next focusable sibling in the same row, found directly. */
    private fun siblingInRow(focused: View, direction: Int): View? {
        val row = focused.parent as? ViewGroup ?: return null
        if (row === this) return null                       // the item itself is focused (plain lists)
        var i = row.indexOfChild(focused)
        if (i < 0) return null
        val step = if (direction == FOCUS_RIGHT) 1 else -1
        i += step
        while (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c.isFocusable && c.visibility == View.VISIBLE) return c
            i += step
        }
        return null                                         // end of the row: let normal focus search leave it
    }

    /** Up/Down to the neighbouring row if it's already laid out: its cell nearest our horizontal position. */
    private fun fastVertical(focused: View, direction: Int, lm: LinearLayoutManager): View? {
        val item = findContainingItemView(focused) ?: return null
        val pos = getChildAdapterPosition(item)
        val count = adapter?.itemCount ?: return null
        if (pos == NO_POSITION) return null
        val target = if (direction == FOCUS_DOWN) pos + 1 else pos - 1
        if (target !in 0 until count) return null           // ends of the list: handled below (wrap / stay)
        var view = lm.findViewByPosition(target)
        if (view == null) {
            // Scroll by one row now (this lays it out at once) instead of jumping and waiting for it.
            scrollBy(0, if (direction == FOCUS_DOWN) item.height else -item.height)
            view = lm.findViewByPosition(target) ?: return null
        }
        val loc = IntArray(2).also { focused.getLocationOnScreen(it) }
        return pickTarget(view, loc[0] + focused.width / 2)
    }

    private fun isInsideList(v: View): Boolean {
        var p = v.parent
        while (p != null) { if (p === this) return true; p = p.parent }
        return false
    }

    private fun stepFrom(pos: Int, down: Boolean, count: Int): Int? {
        val next = if (down) pos + 1 else pos - 1
        return when {
            next in 0 until count -> next
            wrapAround -> if (next < 0) count - 1 else 0
            else -> null
        }
    }

    /** Focus [pos] once its row exists; rows with nothing focusable (section headers) are skipped. */
    private fun focusWhenReady(pos: Int, down: Boolean, x: Int, tries: Int) {
        val holder = findViewHolderForAdapterPosition(pos)
        if (holder == null) {
            if (tries > 0) postDelayed({ focusWhenReady(pos, down, x, tries - 1) }, 16)
            return
        }
        val target = pickTarget(holder.itemView, x)
        if (target != null) { target.requestFocus(); return }
        val count = adapter?.itemCount ?: return
        val next = stepFrom(pos, down, count) ?: return
        if (next == pos) return
        scrollToPosition(next)
        focusWhenReady(next, down, x, tries = 12)
    }

    /** The row itself if focusable, else its focusable cell closest to horizontal position [x]. */
    private fun pickTarget(itemView: View, x: Int): View? {
        if (itemView.isFocusable) return itemView
        pickCell?.invoke(itemView)?.let { return it }
        val cells = ArrayList<View>()
        itemView.addFocusables(cells, FOCUS_DOWN)
        cells.removeAll { it === itemView }
        if (cells.isEmpty()) return null
        fun span(v: View): Pair<Int, Int> { val l = IntArray(2); v.getLocationOnScreen(l); return l[0] to l[0] + v.width }
        cells.firstOrNull { val (a, b) = span(it); x in a until b }?.let { return it }
        return cells.minByOrNull { val (a, b) = span(it); abs((a + b) / 2 - x) }
    }
}
