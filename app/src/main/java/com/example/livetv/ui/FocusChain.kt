package com.example.livetv.ui

import android.view.View

/**
 * Makes D-pad Up/Down walk a menu strictly in order — and loop. Without this, Android's geometric
 * focus search can leap into the neighbouring column (e.g. Settings → a group) and skip items that
 * sit far below, like Log out. With [wrap], Down on the last item goes to the first and Up on the
 * first goes to the last.
 */
fun List<View>.chainVertically(wrap: Boolean = true) {
    if (isEmpty()) return
    forEach { if (it.id == View.NO_ID) it.id = View.generateViewId() }
    forEachIndexed { i, v ->
        v.nextFocusDownId = getOrNull(i + 1)?.id ?: if (wrap) first().id else v.id
        v.nextFocusUpId = getOrNull(i - 1)?.id ?: if (wrap) last().id else v.id
    }
}

/** Same for a horizontal strip (the quick bar / transport bar): Right past the end loops to the start. */
fun List<View>.chainHorizontally(wrap: Boolean = true) {
    if (isEmpty()) return
    forEach { if (it.id == View.NO_ID) it.id = View.generateViewId() }
    forEachIndexed { i, v ->
        v.nextFocusRightId = getOrNull(i + 1)?.id ?: if (wrap) first().id else v.id
        v.nextFocusLeftId = getOrNull(i - 1)?.id ?: if (wrap) last().id else v.id
    }
}
