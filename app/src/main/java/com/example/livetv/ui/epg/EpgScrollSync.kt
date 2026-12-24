package com.example.livetv.ui.epg

/**
 * Keeps every horizontal scroller in the EPG grid at the same X offset — the time
 * header and all channel rows move together. One instance per grid.
 *
 * Rows are recycled, so views register on attach (and are snapped to the current
 * offset) and unregister on detach. A reentrancy guard stops the programmatic
 * scrollTo() calls from echoing back into an infinite loop.
 */
class EpgScrollSync {

    var scrollX = 0
        private set

    private val views = mutableSetOf<SyncHorizontalScrollView>()
    private var syncing = false

    /** On while moving up or down: a newly highlighted cell must not drag the grid to a different time. */
    var holdColumn = false

    /** Notified with the new X whenever the grid scrolls (used to move the "now" line). */
    var listener: ((Int) -> Unit)? = null

    fun register(view: SyncHorizontalScrollView) {
        views.add(view)
        if (view.scrollX != scrollX) view.scrollTo(scrollX, 0)
    }

    fun unregister(view: SyncHorizontalScrollView) {
        views.remove(view)
    }

    /** Called by a scroller when it moves; mirror the new X onto all the others. */
    fun onScrolled(source: SyncHorizontalScrollView, x: Int) {
        if (syncing || x == scrollX) return
        syncing = true
        scrollX = x
        for (v in views) {
            if (v !== source && v.scrollX != x) v.scrollTo(x, 0)
        }
        syncing = false
        listener?.invoke(x)
    }
}
