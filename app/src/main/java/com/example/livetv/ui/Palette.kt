package com.example.livetv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import androidx.core.graphics.ColorUtils
import com.example.livetv.settings.SettingsStore

/**
 * One colour theme. Every themed screen builds its colours/drawables from this, so
 * switching the theme in Settings → Appearance restyles the whole app.
 * [focusBg]/[focusText] are chosen as a contrasting pair: whatever sits inside the
 * highlight box is always readable.
 */
data class Palette(
    val key: String,
    val label: String,
    val accent: Int,
    val panel: Int,       // base panel colour (opaque RGB)
    val text: Int,
    val textDim: Int,
    val focusBg: Int,
    val focusText: Int,
    val focusDim: Int
) {
    /** Panel tints: menu column darkest, groups = base, channel list a touch lighter. */
    fun navPanel(alpha: Int) = withAlpha(ColorUtils.blendARGB(panel, Color.BLACK, 0.35f), alpha)
    fun groupsPanel(alpha: Int) = withAlpha(panel, alpha)
    fun contentPanel(alpha: Int) = withAlpha(ColorUtils.blendARGB(panel, Color.WHITE, 0.06f), alpha)

    private fun withAlpha(rgb: Int, alpha: Int) = (rgb and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** Row background: focus = solid [focusBg] box; selected = faint accent wash; else clear. */
    fun rowBackground(radiusPx: Float): Drawable = StateListDrawable().apply {
        fun box(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = radiusPx }
        addState(intArrayOf(android.R.attr.state_focused), box(focusBg))
        addState(intArrayOf(android.R.attr.state_selected), box((accent and 0x00FFFFFF) or 0x40000000))
        addState(intArrayOf(), box(Color.TRANSPARENT))
    }

    /** A visible card at rest (so tiles read as buttons over video); the contrasting box when focused. */
    fun cardBackground(radiusPx: Float): Drawable = StateListDrawable().apply {
        fun box(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = radiusPx }
        val wash = if (text == 0xFF16181D.toInt()) 0x22000000 else 0x33FFFFFF
        addState(intArrayOf(android.R.attr.state_focused), box(focusBg))
        addState(intArrayOf(), box(wash))
    }

    /** Main text: dark when its row is highlighted, accent when selected, normal otherwise. */
    fun titleColors() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()),
        intArrayOf(focusText, accent, text)
    )

    fun dimColors() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(focusDim, textDim)
    )
}

object Themes {
    const val CUSTOM = "custom"
    const val CUSTOM_BG = "app_custom_bg"
    const val CUSTOM_ACCENT = "app_custom_accent"

    private fun c(v: Long) = v.toInt()

    val all = listOf(
        Palette("black_red", "Black · Red", c(0xFFE53935), c(0xFF0C0C0F), c(0xFFFFFFFF), c(0xFFBDBDBD),
            c(0xFFFFFFFF), c(0xFF111218), c(0xFF4A4D57)),
        Palette("black_blue", "Black · Blue", c(0xFF2A6FF0), c(0xFF0C0C0F), c(0xFFFFFFFF), c(0xFFBDBDBD),
            c(0xFFFFFFFF), c(0xFF111218), c(0xFF4A4D57)),
        Palette("black_green", "Black · Green", c(0xFF2ECC71), c(0xFF0C0C0F), c(0xFFFFFFFF), c(0xFFBDBDBD),
            c(0xFFFFFFFF), c(0xFF111218), c(0xFF4A4D57)),
        Palette("black_orange", "Black · Orange", c(0xFFFF9800), c(0xFF0C0C0F), c(0xFFFFFFFF), c(0xFFBDBDBD),
            c(0xFFFFFFFF), c(0xFF111218), c(0xFF4A4D57)),
        Palette("midnight", "Midnight blue", c(0xFF26C6DA), c(0xFF0E1F5C), c(0xFFFFFFFF), c(0xFFB0BCD8),
            c(0xFFE6F0FF), c(0xFF0B1230), c(0xFF45557F)),
        Palette("slate", "Slate · Purple", c(0xFFB388FF), c(0xFF2A2440), c(0xFFFFFFFF), c(0xFFC0BFCC),
            c(0xFFEDE7FF), c(0xFF1B1B24), c(0xFF5A5570)),
        Palette("light", "Light", c(0xFFD32F2F), c(0xFFF2F2F5), c(0xFF16181D), c(0xFF5A5F6B),
            c(0xFF16181D), c(0xFFFFFFFF), c(0xFFC5C8CF))
    )

    fun byKey(key: String): Palette = all.firstOrNull { it.key == key } ?: all[0]

    /** Theme choices for Settings and SLOTH: the ready-made ones and the one SLOTH makes from any two colours. */
    val choices: List<Pair<String, String>> = all.map { it.key to it.label } + (CUSTOM to "Custom (made by SLOTH)")

    /** A theme from a background colour and an accent colour, with text and highlight chosen so it always reads. */
    fun custom(background: Int, accent: Int): Palette {
        val look = ThemeMath.look(background, accent)
        return Palette(CUSTOM, "Custom", look.accent, look.panel, look.text, look.textDim, look.focusBg, look.focusText, look.focusDim)
    }

    private val accents = listOf(
        Triple("red", "Red", c(0xFFE53935)), Triple("blue", "Blue", c(0xFF2A6FF0)), Triple("green", "Green", c(0xFF2ECC71)),
        Triple("orange", "Orange", c(0xFFFF9800)), Triple("purple", "Purple", c(0xFFB388FF)), Triple("pink", "Pink", c(0xFFFF4F9A)),
        Triple("teal", "Teal", c(0xFF26C6DA)), Triple("gold", "Gold", c(0xFFE6B422))
    )

    /** "Accent color": the theme's own, or one chosen to go with any theme. */
    val accentChoices: List<Pair<String, String>> = listOf("theme" to "Theme's own") + accents.map { it.first to it.second }

    fun current(ctx: Context): Palette {
        val s = SettingsStore(ctx)
        val key = s.getString("app_color_theme", "black_red")
        val theme = if (key == CUSTOM) custom(
            ThemeMath.parseHex(s.getString(CUSTOM_BG, "")) ?: all[0].panel,
            ThemeMath.parseHex(s.getString(CUSTOM_ACCENT, "")) ?: all[0].accent) else byKey(key)
        val chosen = s.getString("app_accent_color", "theme")
        return accents.firstOrNull { it.first == chosen }?.let { theme.copy(accent = it.third) } ?: theme
    }

    /** "User interface transparency, %": 0 = solid, 90 = nearly see-through → alpha 0..255. */
    fun panelAlpha(ctx: Context): Int {
        val pct = SettingsStore(ctx).getString("app_ui_transparency", "30").toIntOrNull()?.coerceIn(0, 100) ?: 30
        return 255 * (100 - pct) / 100
    }
}
