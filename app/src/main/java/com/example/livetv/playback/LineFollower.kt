package com.example.livetv.playback

/**
 * Decides which pieces of a live playlist are new, by their numbers. Some providers answer from two servers that
 * number the same video differently, so a playlist far from where we are is ignored. Only when several in a row
 * are far off has the stream really moved (it restarted, or one server dropped out), and we carry on from there
 * without fetching again what we already have.
 */
class LineFollower(private val startPieces: Int) {

    /** Take the pieces from index [from] of the playlist; [jumped]: they do not follow on from the last ones. */
    class Pick(val from: Int, val jumped: Boolean)

    private var last = -1L
    private var strays = 0

    /** [first] is the number of the playlist's first piece, [count] how many it lists. */
    fun pick(first: Long, count: Int): Pick {
        if (count <= 0) return Pick(0, false)
        val end = first + count - 1
        if (last < 0) {
            last = end
            return Pick((count - startPieces).coerceAtLeast(0), false)
        }
        if (end >= last - NEAR && end <= last + NEAR) {
            strays = 0
            val from = (last + 1 - first).coerceIn(0, count.toLong()).toInt()
            val gap = first > last + 1
            last = maxOf(last, end)
            return Pick(from, gap)
        }
        if (++strays < PATIENCE) return Pick(count, false)
        strays = 0
        last = end
        return Pick(count - 1, true)                  // only the newest, so nothing repeats
    }

    private companion object { const val NEAR = 30L; const val PATIENCE = 20 }
}
