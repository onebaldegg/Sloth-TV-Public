package com.example.livetv

import com.example.livetv.ui.ThemeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeMathTest {
    @Test fun readsColours() {
        assertEquals(0xFF1A2B3C.toInt(), ThemeMath.parseHex("#1a2b3c"))
        assertEquals(0xFF1A2B3C.toInt(), ThemeMath.parseHex("1A2B3C"))
        assertEquals(0xFFAABBCC.toInt(), ThemeMath.parseHex("#abc"))
        assertEquals(0xFF1A2B3C.toInt(), ThemeMath.parseHex("#FF1A2B3C"))
        assertNull(ThemeMath.parseHex("midnight"))
        assertNull(ThemeMath.parseHex("#12345"))
        assertNull(ThemeMath.parseHex(null))
        assertEquals("#1A2B3C", ThemeMath.hex(0xFF1A2B3C.toInt()))
    }

    @Test fun everyThemeIsReadable() {
        val backgrounds = listOf(0xFF000000, 0xFF0B1A4D, 0xFF1B5E20, 0xFFFFD700, 0xFFFFFFFF, 0xFF808080, 0xFFE53935, 0xFF552583)
        val accents = listOf(0xFFE53935, 0xFFFFD700, 0xFF0B1A4D, 0xFF808080, 0xFFFFFFFF, 0xFF000000)
        for (b in backgrounds) for (a in accents) {
            val look = ThemeMath.look(b.toInt(), a.toInt())
            assertTrue("text on ${ThemeMath.hex(b.toInt())}", ThemeMath.contrast(look.text, look.panel) >= 4.5)
            assertTrue("accent ${ThemeMath.hex(a.toInt())} on ${ThemeMath.hex(b.toInt())}",
                ThemeMath.contrast(look.accent, look.panel) >= 2.9)
            assertTrue("highlight", ThemeMath.contrast(look.focusText, look.focusBg) >= 7.0)
        }
    }

    @Test fun lightBackgroundsGetDarkText() {
        assertEquals(0xFF16181D.toInt(), ThemeMath.look(0xFFF5F5F5.toInt(), 0xFFD32F2F.toInt()).text)
        assertEquals(0xFFFFFFFF.toInt(), ThemeMath.look(0xFF0B1A4D.toInt(), 0xFF26C6DA.toInt()).text)
    }
}
