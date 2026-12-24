package com.example.livetv.data

import android.content.Context
import com.example.livetv.settings.SettingsStore

/**
 * The order playlists are listed in (Settings and the groups column), from Settings > Playlists > Playlists
 * sorting: by name, or the user's own (Manual). Only the listing changes; the saved playlists are not rearranged,
 * because the first one is also the signed-in account.
 */
object PlaylistOrder {

    private const val ORDER = "pl_order"

    fun isManual(context: Context) = SettingsStore(context).getString("pl_sorting", "manual") != "name"

    fun arrange(context: Context, list: List<Playlist>): List<Playlist> {
        if (!isManual(context)) return list.sortedBy { it.name.lowercase() }
        val saved = saved(context).split(',')
        return list.sortedBy { saved.indexOf(it.id).let { at -> if (at < 0) Int.MAX_VALUE else at } }     // new ones last
    }

    fun saved(context: Context): String = SettingsStore(context).getString(ORDER, "")

    fun save(context: Context, ids: String) = SettingsStore(context).setString(ORDER, ids)
}
