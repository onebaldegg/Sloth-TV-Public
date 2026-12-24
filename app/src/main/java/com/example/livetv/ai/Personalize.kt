package com.example.livetv.ai

import android.content.Context
import com.example.livetv.BootReceiver
import com.example.livetv.data.GroupOverrides
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.GuideLoader
import com.example.livetv.data.PlaylistStore
import com.example.livetv.settings.SettingNode
import com.example.livetv.settings.SettingsStore
import com.example.livetv.settings.SettingsTree
import com.example.livetv.ui.GroupMenu
import com.example.livetv.ui.Themes
import org.json.JSONArray
import org.json.JSONObject

/**
 * What SLOTH may change: every switch and choice in Settings, and showing, hiding or renaming channel groups. There is no
 * way from here to the app's code, playlists, logins, PIN or parental locks. A request only becomes a [Change]; it happens
 * when the user confirms it on screen.
 */
object Personalize {

    private class Item(
        val key: String, val label: String, val default: String,
        val options: List<Pair<String, String>>, val toggle: Boolean = false
    )

    /** Settings the user changes only with the PIN, which SLOTH never asks for. */
    private val locked = setOf("pc_lock_adult")

    private val onOff = listOf("on" to "On", "off" to "Off")

    private fun from(nodes: List<SettingNode>, path: String): List<Item> = nodes.flatMap { node ->
        when (node) {
            is SettingNode.Category -> from(node.children, if (path.isEmpty()) node.title else "$path > ${node.title}")
            is SettingNode.Toggle ->
                listOf(Item(node.key, "$path > ${node.title}", if (node.default) "on" else "off", onOff, toggle = true))
            is SettingNode.Choice -> listOf(Item(node.key, "$path > ${node.title}", node.default, node.options))
            else -> emptyList()
        }
    }

    /** Read from the Settings tree, so a setting added there is one SLOTH knows too. Two live outside the tree. */
    private val items: List<Item> by lazy {
        from(SettingsTree.build(), "").filterNot { it.key in locked } + listOf(
            Item("guide_sorting", "Channel order", "name",
                listOf("name" to "By name", "number" to "By number", "playlist" to "By order in playlist")),
            Item("cc_when_muted", "Captions while muted", "on", onOff, toggle = true)
        )
    }


    /**
     * One thing the user is being asked to approve. [apply] returns how to take it back, and throws with a plain message
     * when it cannot be done. [lockedUrl]: the channel it records, so a blocked one asks for the PIN first. [permanent]: it
     * cannot be taken back, so the confirmation starts on Cancel and no Undo is offered ([apply]'s result is ignored).
     */
    class Change(
        val description: String, val lockedUrl: String? = null, val permanent: Boolean = false,
        val apply: suspend (Context) -> (() -> Unit)
    )

    private fun current(context: Context, item: Item): String {
        val s = SettingsStore(context)
        return if (item.toggle) (if (s.getBool(item.key, item.default == "on")) "on" else "off")
        else s.getString(item.key, item.default)
    }

    private fun store(context: Context, item: Item, value: String) {
        val s = SettingsStore(context)
        if (item.toggle) s.setBool(item.key, value == "on") else s.setString(item.key, value)
    }

    private fun name(item: Item, value: String) = item.options.firstOrNull { it.first == value }?.second ?: value

    fun listSettings(context: Context): JSONObject = JSONObject().put("settings", JSONArray().also { all ->
        for (item in items) all.put(JSONObject().put("setting", item.key).put("what", item.label)
            .put("now", current(context, item)).put("choices", JSONArray(item.options.map { it.first })))
    })

    private fun fail(message: String) = JSONObject().put("error", message)
    private fun waiting() = JSONObject().put("status", "Shown to the user to confirm. Not changed yet.")

    fun requestSetting(context: Context, key: String, wanted: String, pending: MutableList<Change>): JSONObject {
        val item = items.firstOrNull { it.key == key } ?: return fail("That cannot be changed. Use list_app_settings.")
        val value = item.options.firstOrNull { it.first.equals(wanted, true) || it.second.equals(wanted, true) }?.first
            ?: return fail("Choices are: " + item.options.joinToString { it.first })
        val before = current(context, item)
        if (before == value) return JSONObject().put("status", "It is already set to that.")
        val needs = if (item.key == BootReceiver.KEY && value == "on" && !android.provider.Settings.canDrawOverlays(context))
            "  (also allow Sloth TV to display over other apps: Settings > General)" else ""
        pending += Change("${item.label}: ${name(item, before)}  →  ${name(item, value)}$needs") { c ->
            // A new sort order starts every list afresh (moved channels included), as in Settings.
            val restore = if (item.key == "guide_sorting") com.example.livetv.data.ViewOrder.clearChannels(c) else null
            val accentBefore = SettingsStore(c).getString("app_accent_color", "theme")
            store(c, item, value)
            if (item.key == "app_color_theme") SettingsStore(c).setString("app_accent_color", "theme")
            val undo: () -> Unit = {
                store(c, item, before); restore?.invoke()
                if (item.key == "app_color_theme") SettingsStore(c).setString("app_accent_color", accentBefore)
            }
            undo
        }
        return waiting()
    }

    /**
     * A theme made from any two colours. The colours come from the assistant, so they are checked and the text and
     * highlight colours are worked out by [com.example.livetv.ui.ThemeMath]: whatever is asked for stays readable.
     */
    fun requestCustomTheme(background: String, accent: String, name: String,
                           pending: MutableList<Change>): JSONObject {
        val bg = com.example.livetv.ui.ThemeMath.parseHex(background)
            ?: return fail("background must be a hex color such as #0B1A4D")
        val ac = com.example.livetv.ui.ThemeMath.parseHex(accent)
            ?: return fail("accent must be a hex color such as #26C6DA")
        val look = com.example.livetv.ui.ThemeMath.look(bg, ac)
        val label = name.trim().take(30).ifBlank { "Custom" }
        pending += Change("Color theme: $label (background ${com.example.livetv.ui.ThemeMath.hex(look.panel)}, " +
            "highlight ${com.example.livetv.ui.ThemeMath.hex(look.accent)})") { c ->
            val s = SettingsStore(c)
            val before = listOf("app_color_theme", Themes.CUSTOM_BG, Themes.CUSTOM_ACCENT, "app_accent_color")
                .associateWith { s.getString(it, "") }
            s.setString(Themes.CUSTOM_BG, com.example.livetv.ui.ThemeMath.hex(look.panel))
            s.setString(Themes.CUSTOM_ACCENT, com.example.livetv.ui.ThemeMath.hex(look.accent))
            s.setString("app_color_theme", Themes.CUSTOM)
            s.setString("app_accent_color", "theme")
            val undo: () -> Unit = { before.forEach { (k, v) -> s.setString(k, v) } }
            undo
        }
        return waiting()
    }

    /** Group names as the app shows them, matched loosely ("sports" finds "US | Sports" only if it is the only one). */
    private fun matchGroups(wanted: String): List<String> {
        val all = GuideHolder.guide?.groups.orEmpty()
        val exact = all.filter { it.equals(wanted, true) }
        return exact.ifEmpty { all.filter { it.contains(wanted, true) } }
    }

    /** The "All channels" entries are shown and hidden like groups: one per playlist and a shared one. */
    private fun requestAllVisibility(context: Context, said: String, visible: Boolean, pending: MutableList<Change>): JSONObject {
        val playlists = PlaylistStore.enabled(context)
        val named = playlists.filter { said.contains(it.name, true) }
        val shared = Regex("(?i)shared|all playlists|top").containsMatchIn(said)
        val every = Regex("(?i)every|each|both|everywhere").containsMatchIn(said)
        val ids = when {
            every -> listOf("" to "all playlists") + playlists.map { it.id to it.name }
            else -> named.map { it.id to it.name } + if (shared) listOf("" to "all playlists") else emptyList()
        }
        if (ids.isEmpty()) return fail("Ask which All channels list: the shared one, " +
            playlists.joinToString { it.name } + ", or every one. Then call again with those words in the group name.")
        val change = ids.filter { GroupMenu.allShown(context, it.first) != visible }
        if (change.isEmpty()) return JSONObject().put("status", "Already ${if (visible) "shown" else "hidden"}.")
        pending += Change((if (visible) "Show" else "Hide") + " All channels: " + change.joinToString { it.second }) { c ->
            val store = SettingsStore(c)
            change.forEach { store.setBool(GroupMenu.allSetting(it.first), visible) }
            val undo: () -> Unit = { change.forEach { store.setBool(GroupMenu.allSetting(it.first), !visible) } }
            undo
        }
        return waiting()
    }

    fun requestGroupVisibility(context: Context, group: String, visible: Boolean, pending: MutableList<Change>): JSONObject {
        if (group.contains("all channels", true)) return requestAllVisibility(context, group, visible, pending)
        val found = matchGroups(group)
        if (found.isEmpty()) return fail("No group has that name. Use list_groups.")
        if (found.size > 12) return fail("${found.size} groups match. Ask the user to be more specific.")
        val s = SettingsStore(context)
        val change = found.filter { s.getBool("grp_show::$it", true) != visible }
        if (change.isEmpty()) return JSONObject().put("status", "Already ${if (visible) "shown" else "hidden"}.")
        pending += Change((if (visible) "Show" else "Hide") + " group" + (if (change.size > 1) "s" else "") + ": " +
            change.joinToString()) { c ->
            val store = SettingsStore(c)
            change.forEach { store.setBool("grp_show::$it", visible) }
            val undo: () -> Unit = { change.forEach { store.setBool("grp_show::$it", !visible) } }
            undo
        }
        return waiting()
    }

    fun requestGroupRename(context: Context, group: String, newName: String, pending: MutableList<Change>): JSONObject {
        val found = matchGroups(group)
        if (found.size != 1) return fail(if (found.isEmpty()) "No group has that name."
            else "Several groups match: " + found.take(8).joinToString() + ". Ask which one.")
        val shown = found[0]
        val wanted = newName.trim().take(40)
        if (wanted.isEmpty()) return fail("A new name is needed.")
        val playlist = GuideHolder.guide?.channels?.firstOrNull { it.group == shown }?.playlistId.orEmpty()
        if (playlist.isEmpty()) return fail("The guide is still loading. Try again shortly.")
        val suffix = " · " + PlaylistStore.get(context, playlist)?.name.orEmpty()
        val base = shown.removeSuffix(suffix)
        if (base == wanted) return JSONObject().put("status", "It already has that name.")
        pending += Change("Rename group: $base  →  $wanted") { c ->
            GroupOverrides.rename(c, playlist, base, wanted)
            GuideLoader.reapplyDetached(c)
            val undo: () -> Unit = { GroupOverrides.rename(c, playlist, wanted, base); GuideLoader.reapplyDetached(c) }
            undo
        }
        return waiting()
    }
}
