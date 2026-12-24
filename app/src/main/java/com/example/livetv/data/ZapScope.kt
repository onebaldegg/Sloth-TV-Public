package com.example.livetv.data

import android.content.Context
import com.example.livetv.settings.SettingsStore

/**
 * Which list Up/Down moves through while watching: the one selected in the groups column (Favorites, a group,
 * a playlist or everything) when the channel was picked. Remembered across restarts, like the last channel.
 */
object ZapScope {

    private const val KEY = "zap_list"

    // Selection keys contain control characters, which a preferences file cannot hold.
    private val SWAPS = listOf("\u0001" to "{1}", "\u0002" to "{2}")

    private const val GUIDE_KEY = "guide_last_group"

    private fun write(context: Context, key: String, selected: String) =
        SettingsStore(context).setString(key, SWAPS.fold(selected) { s, (raw, safe) -> s.replace(raw, safe) })

    private fun read(context: Context, key: String): String? =
        SettingsStore(context).getString(key, "").takeIf { it.isNotEmpty() }
            ?.let { stored -> SWAPS.fold(stored) { s, (raw, safe) -> s.replace(safe, raw) } }

    /** Call when a channel is picked, with the groups column's selection. The guide reopens on it too. */
    fun picked(context: Context, selected: String) {
        write(context, KEY, selected)
        opened(context, selected)
    }

    /** The remembered selection, or null if no channel has been picked from a list yet. */
    fun selected(context: Context): String? = read(context, KEY)

    /** Call when the guide shows a group: it reopens there next time. */
    fun opened(context: Context, selected: String) = write(context, GUIDE_KEY, selected)

    fun lastOpened(context: Context): String? = read(context, GUIDE_KEY)
}
