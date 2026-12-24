package com.example.livetv

import com.example.livetv.playback.FrameRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRateTest {

    /** Times as a stream carries them: in 90 kHz ticks, then microseconds. */
    private fun times(fps: Double, count: Int = 120) = LongArray(count) { Math.round(it * 90000 / fps) * 1_000_000 / 90000 }

    private val shield = listOf(2 to 23.976025f, 12 to 24.000002f, 11 to 25f, 1 to 29.97003f, 10 to 30.000002f,
        9 to 50f, 6 to 59.94006f, 20 to 60.000004f)

    @Test fun measuresTheUsualRates() {
        for (fps in floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f))
            assertEquals(fps, FrameRate.measure(times(fps.toDouble().let { if (it == 29.97f.toDouble()) 30000.0 / 1001 else it }))!!, 0.001f)
    }

    @Test fun aFewDroppedPicturesDoNotChangeTheAnswer() {
        val t = times(50.0).toList().filterIndexed { i, _ -> i % 25 != 7 }.toLongArray()
        assertEquals(50f, FrameRate.measure(t)!!, 0.001f)
    }

    @Test fun unevenTimesGiveNoAnswer() = assertNull(FrameRate.measure(LongArray(120) { it * 20_000L + (it % 3) * 9_000L }))

    @Test fun picksTheMatchingScreenMode() {
        assertEquals(6, FrameRate.bestMode(29.97f, shield))
        assertEquals(6, FrameRate.bestMode(59.94f, shield))
        assertEquals(9, FrameRate.bestMode(25f, shield))
        assertEquals(9, FrameRate.bestMode(50f, shield))
        assertEquals(2, FrameRate.bestMode(23.976f, shield))
        assertEquals(20, FrameRate.bestMode(30f, shield))
    }

    @Test fun fallsBackToANearModeOrNone() {
        assertEquals(20, FrameRate.bestMode(59.94f, listOf(20 to 60.000004f)))
        assertNull(FrameRate.bestMode(25f, listOf(20 to 60.000004f)))
    }
}
