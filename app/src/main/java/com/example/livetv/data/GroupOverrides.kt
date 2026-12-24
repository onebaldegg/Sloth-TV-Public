package com.example.livetv.data

import android.content.Context
import com.example.livetv.model.Channel
import com.example.livetv.settings.SettingsStore
import org.json.JSONObject

/**
 * User-chosen names for channel groups, kept per playlist as (playlist, provider name) -> your name,
 * so they survive playlist updates and groups with the same name in two playlists stay independent.
 */
object GroupOverrides {

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("group_overrides", Context.MODE_PRIVATE)

    private fun map(ctx: Context): MutableMap<String, String> {
        val o = runCatching { JSONObject(prefs(ctx).getString("map2", "{}") ?: "{}") }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.getString(it) }.toMutableMap()
    }

    fun apply(ctx: Context, playlistId: String, channels: List<Channel>): List<Channel> {
        val m = map(ctx)
        if (m.isEmpty()) return channels
        return channels.map { c -> m["$playlistId::${c.group ?: ""}"]?.let { c.copy(group = it) } ?: c }
    }

    /** Rename the group currently shown as [current] (without any " · playlist" suffix) in one playlist. */
    fun rename(ctx: Context, playlistId: String, current: String, newName: String) {
        val m = map(ctx)
        val original = m.entries.firstOrNull { it.key.startsWith("$playlistId::") && it.value == current }
            ?.key?.removePrefix("$playlistId::") ?: current
        if (newName == original) m.remove("$playlistId::$original") else m["$playlistId::$original"] = newName
        prefs(ctx).edit().putString("map2", JSONObject(m as Map<*, *>).toString()).apply()
        val s = SettingsStore(ctx)
        s.setBool("grp_show::$newName", s.getBool("grp_show::$current", true))
    }
}
