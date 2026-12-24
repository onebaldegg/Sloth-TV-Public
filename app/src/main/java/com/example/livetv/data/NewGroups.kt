package com.example.livetv.data

import android.content.Context
import com.example.livetv.settings.SettingsStore
import org.json.JSONArray

/**
 * Remembers which groups each playlist has had, by the provider's own names (renaming one does not make it new),
 * so groups added by a later playlist update can be left hidden when the user asks for that.
 */
object NewGroups {

    /** The playlist's "Show newly added groups" setting. */
    fun setting(playlistId: String) = "grp_new_show::$playlistId"

    /** [added] appear for the first time in [current]; [known] is what to remember afterwards. */
    class Change(val added: Set<String>, val known: Set<String>)

    /** With nothing remembered yet, every group counts as already there. Groups that drop out stay remembered. */
    fun compare(known: Set<String>?, current: Set<String>): Change =
        if (known == null) Change(emptySet(), current) else Change(current - known, known + current)

    /** Records the playlist's groups and returns those to hide. */
    fun toHide(context: Context, playlistId: String, current: Set<String>): Set<String> {
        if (current.isEmpty()) return emptySet()
        val store = SettingsStore(context)
        val key = "grp_known::$playlistId"
        val saved = store.getString(key, "")
        val known = if (saved.isEmpty()) null
            else JSONArray(saved).let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } }
        val change = compare(known, current)
        if (change.known != known) store.setString(key, JSONArray(change.known.toList()).toString())
        return if (store.getBool(setting(playlistId), true)) emptySet() else change.added
    }
}
