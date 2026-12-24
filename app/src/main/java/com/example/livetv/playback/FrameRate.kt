package com.example.livetv.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Auto frame rate: working out how many pictures a second a stream really has, and which of the TV's modes shows
 * them evenly. Live streams usually do not say, so it is measured from the pictures' own timestamps.
 */
object FrameRate {

    private val STANDARD = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)

    /** Pictures a second from their times in microseconds, in display order; null if they are too uneven to tell. */
    fun measure(timesUs: LongArray): Float? {
        if (timesUs.size < 30) return null
        val gaps = LongArray(timesUs.size - 1) { timesUs[it + 1] - timesUs[it] }
        val middle = gaps.sorted()[gaps.size / 2]
        if (middle <= 0) return null
        val usual = gaps.filter { abs(it - middle) <= middle / 10 }          // leaves out dropped pictures and jumps
        if (usual.size < gaps.size * 8 / 10) return null
        val fps = (1_000_000.0 / usual.average()).toFloat()
        val nearest = STANDARD.minByOrNull { abs(it - fps) }!!
        return if (abs(nearest - fps) / nearest < 0.003f) nearest else fps
    }

    /**
     * The TV mode (id to refresh rate) that shows [fps] evenly: a whole number of refreshes for each picture,
     * the fastest such mode. An exact match (59.94 for 29.97) is preferred over a near one (60). Null: none fits.
     */
    fun bestMode(fps: Float, modes: List<Pair<Int, Float>>): Int? {
        fun off(rate: Float): Float {
            val times = (rate / fps).roundToInt()
            return if (times < 1) Float.MAX_VALUE else abs(rate / fps - times) / times
        }
        for (allowed in floatArrayOf(0.0005f, 0.002f))
            modes.filter { off(it.second) < allowed }.maxByOrNull { it.second }?.let { return it.first }
        return null
    }
}
