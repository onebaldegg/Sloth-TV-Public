package com.example.livetv.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Colour arithmetic for custom themes, kept free of Android classes so it can be tested. Colours are 0xFFRRGGBB. */
object ThemeMath {

    /** "#1A2B3C", "1A2B3C" or "#abc" -> opaque colour; null when it is not a colour. */
    fun parseHex(text: String?): Int? {
        var t = text?.trim()?.removePrefix("#") ?: return null
        if (t.length == 3) t = t.map { "$it$it" }.joinToString("")
        if (t.length == 8) t = t.substring(2)                     // drop an alpha part
        if (t.length != 6 || !t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return 0xFF000000.toInt() or t.toInt(16)
    }

    fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)

    private fun channel(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(c: Int): Double =
        0.2126 * channel((c shr 16) and 0xFF) + 0.7152 * channel((c shr 8) and 0xFF) + 0.0722 * channel(c and 0xFF)

    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a); val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** [from] moved [t] (0..1) of the way to [to]. */
    fun blend(from: Int, to: Int, t: Float): Int {
        fun mix(shift: Int): Int {
            val a = (from shr shift) and 0xFF; val b = (to shr shift) and 0xFF
            return (a + (b - a) * t).toInt().coerceIn(0, 255)
        }
        return 0xFF000000.toInt() or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val INK = 0xFF16181D.toInt()

    /** [colour] nudged lighter or darker, whichever way the background allows, until it reads against [background]. */
    fun readable(colour: Int, background: Int, wanted: Double): Int {
        if (contrast(colour, background) >= wanted) return colour
        val toward = if (luminance(background) < 0.4) WHITE else 0xFF000000.toInt()
        var out = colour
        for (i in 1..20) {
            out = blend(colour, toward, i * 0.05f)
            if (contrast(out, background) >= wanted) break
        }
        return out
    }

    /** What a theme made from a background and an accent is built of. */
    class Look(
        val panel: Int, val accent: Int, val text: Int, val textDim: Int,
        val focusBg: Int, val focusText: Int, val focusDim: Int
    )

    fun look(background: Int, accent: Int): Look {
        var panel = 0xFF000000.toInt() or (background and 0xFFFFFF)
        // a middling colour suits neither dark nor white text: take it darker until white text reads
        for (i in 1..20) {
            if (maxOf(contrast(INK, panel), contrast(WHITE, panel)) >= 4.5) break
            panel = blend(0xFF000000.toInt() or (background and 0xFFFFFF), 0xFF000000.toInt(), i * 0.05f)
        }
        val light = contrast(INK, panel) > contrast(WHITE, panel)
        val text = if (light) INK else WHITE
        val readableAccent = readable(accent, panel, 3.0)
        return if (light) Look(panel, readableAccent, text, blend(text, panel, 0.35f),
            focusBg = INK, focusText = WHITE, focusDim = 0xFFC5C8CF.toInt())
        else Look(panel, readableAccent, text, blend(text, panel, 0.25f),
            focusBg = blend(WHITE, readableAccent, 0.10f), focusText = 0xFF111218.toInt(), focusDim = 0xFF4A4D57.toInt())
    }
}
