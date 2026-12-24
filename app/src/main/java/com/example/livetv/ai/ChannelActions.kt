package com.example.livetv.ai

import android.content.Context
import com.example.livetv.data.ChannelOrder
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.ChannelPrefs
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.GuideLoader
import com.example.livetv.data.PlaylistStore
import com.example.livetv.data.ViewOrder
import com.example.livetv.data.ZapScope
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.FavoriteEntity
import com.example.livetv.model.Channel
import com.example.livetv.settings.SettingsStore
import com.example.livetv.ui.GroupMenu
import com.example.livetv.ui.NameCleanup
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * What SLOTH may do to channels: rename, hide, bring back, favorite, move, sort, move groups and clean up
 * favorite names. Like every SLOTH change, each one is only a request until the user chooses Apply, and can
 * be undone. Blocks, PINs, playlists and logins are out of reach.
 */
class ChannelActions(
    private val context: Context,
    private val favorites: Set<String>,
    private val pending: MutableList<Personalize.Change>
) {
    private val overrides = ChannelOverrides.get(context)

    private fun fail(message: String) = JSONObject().put("error", message)
    private fun waiting() = JSONObject().put("status", "Shown to the user to confirm. Not changed yet.")
    private fun ask(description: String, apply: suspend (Context) -> (() -> Unit)): JSONObject {
        pending += Personalize.Change(description, apply = apply)
        return waiting()
    }

    private fun channels(): List<Channel> = GuideHolder.guide?.channels.orEmpty()

    private fun playlistName(id: String) = PlaylistStore.get(context, id)?.name.orEmpty()

    private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() || it == '+' }

    /** The one channel the user means, or an error that lets the assistant ask which. */
    fun channel(name: String, playlist: String?): Pair<Channel?, JSONObject?> {
        val wanted = plain(name)
        if (wanted.isEmpty()) return null to fail("A channel name is needed.")
        var pool = channels()
        if (!playlist.isNullOrBlank()) pool = pool.filter { playlistName(it.playlistId).contains(playlist, true) }
        var found = pool.filter { plain(overrides.name(it)) == wanted || plain(it.name) == wanted }
        if (found.isEmpty()) found = pool.filter { plain(com.example.livetv.data.NameTidy.tidy(it.name)) == wanted }
        if (found.isEmpty()) found = pool.filter { plain(overrides.name(it)).contains(wanted) }
        found = found.distinctBy { it.streamUrl }
        // Favorites are what people usually mean.
        found.filter { it.streamUrl in favorites }.takeIf { it.isNotEmpty() }?.let { found = it }
        return when (found.size) {
            1 -> found[0] to null
            0 -> null to fail("No channel has that name.")
            else -> null to fail("Several channels match; ask which: " + found.take(8).joinToString("; ") {
                "${overrides.name(it)} (playlist ${playlistName(it.playlistId)}, group ${it.group})"
            })
        }
    }

    fun rename(name: String, newName: String, playlist: String?): JSONObject {
        val (c, error) = channel(name, playlist)
        if (c == null) return error!!
        val old = overrides.name(c)
        val wanted = newName.trim().take(60)
        val back = wanted.isEmpty() || wanted == c.name
        if ((back && old == c.name) || wanted == old) return JSONObject().put("status", "It already has that name.")
        val edited = overrides.nameIsEdited(c)
        return ask("Rename channel: $old  →  ${if (back) c.name else wanted}") { ctx ->
            ChannelOverrides.get(ctx).setName(c.streamUrl, if (back) null else wanted)
            SettingsStore(ctx).setBool("names_editor", true)
            val undo: () -> Unit = { ChannelOverrides.get(ctx).setName(c.streamUrl, old.takeIf { edited }) }
            undo
        }
    }

    fun hide(name: String, playlist: String?): JSONObject {
        val (c, error) = channel(name, playlist)
        if (c == null) return error!!
        val shown = overrides.name(c)
        return ask("Hide channel: $shown (${playlistName(c.playlistId)})") { ctx ->
            ChannelPrefs.hide(ctx, c.streamUrl, shown)
            GuideLoader.reapplyDetached(ctx)
            val undo: () -> Unit = { ChannelPrefs.unhide(ctx, c.streamUrl); GuideLoader.reapplyDetached(ctx) }
            undo
        }
    }

    fun unhide(name: String): JSONObject {
        val hidden = ChannelPrefs.hidden(context)
        if (hidden.isEmpty()) return fail("No channels are hidden.")
        val found = hidden.filter { plain(it.second).contains(plain(name)) }
        if (found.size != 1) return fail("Hidden channels: " + hidden.take(20).joinToString("; ") { it.second })
        val (url, shown) = found[0]
        return ask("Show channel again: $shown") { ctx ->
            ChannelPrefs.unhide(ctx, url)
            GuideLoader.reapplyDetached(ctx)
            val undo: () -> Unit = { ChannelPrefs.hide(ctx, url, shown); GuideLoader.reapplyDetached(ctx) }
            undo
        }
    }

    fun setFavorite(name: String, starred: Boolean, playlist: String?): JSONObject {
        val (c, error) = channel(name, playlist)
        if (c == null) return error!!
        val shown = overrides.name(c)
        if ((c.streamUrl in favorites) == starred) return JSONObject().put("status", "It is already that way.")
        return ask((if (starred) "Add to favorites: " else "Remove from favorites: ") + "$shown (${playlistName(c.playlistId)})") { ctx ->
            fun set(on: Boolean) = runBlocking {
                val dao = AppDatabase.get(ctx).favoriteDao()
                if (on) dao.add(FavoriteEntity(c.streamUrl))
                else { dao.remove(c.streamUrl); ViewOrder.forgetFavorite(ctx, c.streamUrl) }
            }
            set(starred)
            val undo: () -> Unit = { set(!starred) }
            undo
        }
    }

    // ---------------------------------------------------------------- order

    /** The groups-column selection a list name means, with its channels in the order shown now. */
    private class View(val key: String, val title: String, val channels: List<Channel>)

    private fun view(list: String?, playlist: String?): View? {
        val guide = GuideHolder.guide ?: return null
        val id = playlist?.takeIf { it.isNotBlank() }?.let { p ->
            PlaylistStore.enabled(context).firstOrNull { it.name.contains(p, true) }?.id ?: return null
        }.orEmpty()
        val wanted = list.orEmpty().trim()
        val last = ZapScope.lastOpened(context)
        val key = when {
            wanted.isEmpty() || wanted.contains("favorite", true) ->
                // Without a playlist, the favorites list the guide was last on, if it was on one.
                last?.takeIf { id.isEmpty() && GroupMenu.isFavorites(it) } ?: GroupMenu.viewKey(id, GroupMenu.FAVORITES_VIEW)
            wanted.equals("all", true) || wanted.equals("all channels", true) -> GroupMenu.viewKey(id, GroupMenu.ALL_VIEW)
            else -> {
                val groups = guide.channels.filter { id.isEmpty() || it.playlistId == id }.mapNotNull { it.group }.distinct()
                val group = groups.firstOrNull { it.equals(wanted, true) }
                    ?: groups.filter { it.contains(wanted, true) }.singleOrNull() ?: return null
                GroupMenu.viewKey(guide.channels.first { it.group == group }.playlistId, group)
            }
        }
        val hidden = guide.groups.filter { !SettingsStore(context).getBool("grp_show::$it", true) }.toSet()
        val usual = ChannelOrder.all(context, guide).map { it.channel }
            .filter { GroupMenu.shows(key, it, favorites, hidden) }
        return View(key, GroupMenu.title(context, key), ViewOrder.apply(context, key, usual) { it.streamUrl })
    }

    private fun saveOrder(view: View, description: String, urls: List<String>): JSONObject {
        val before = view.channels.map { it.streamUrl }
        val had = ViewOrder.has(context, view.key)
        return ask(description) { ctx ->
            ViewOrder.save(ctx, view.key, urls)
            val undo: () -> Unit = { if (had) ViewOrder.save(ctx, view.key, before) else ViewOrder.clear(ctx, view.key) }
            undo
        }
    }

    fun move(name: String, list: String?, playlist: String?, position: String, other: String?): JSONObject {
        val view = view(list, playlist) ?: return fail("That list was not found.")
        fun inView(n: String) = view.channels.filter { plain(overrides.name(it)) == plain(n) }
            .ifEmpty { view.channels.filter { plain(overrides.name(it)).contains(plain(n)) } }
        val matches = inView(name)
        if (matches.size != 1) return fail(if (matches.isEmpty()) "That channel is not in ${view.title}."
            else "Several match in ${view.title}: " + matches.take(8).joinToString("; ") { overrides.name(it) })
        val c = matches[0]
        val rest = view.channels.filter { it.streamUrl != c.streamUrl }.toMutableList()
        val at: Int
        val where: String
        when (position) {
            "top" -> { at = 0; where = "to the top" }
            "bottom" -> { at = rest.size; where = "to the bottom" }
            "before", "after" -> {
                val target = other?.let { n -> inView(n).firstOrNull { it.streamUrl != c.streamUrl } }
                    ?: return fail("Which channel should it go $position?")
                at = rest.indexOfFirst { it.streamUrl == target.streamUrl } + (if (position == "after") 1 else 0)
                where = "$position ${overrides.name(target)}"
            }
            else -> return fail("position is top, bottom, before or after")
        }
        rest.add(at, c)
        return saveOrder(view, "Move ${overrides.name(c)} $where in ${view.title}", rest.map { it.streamUrl })
    }

    fun moveGroup(group: String, position: String): JSONObject {
        val guide = GuideHolder.guide ?: return fail("The guide is still loading.")
        val names = guide.groups
        val found = names.filter { it.equals(group, true) }.ifEmpty { names.filter { it.contains(group, true) } }
        if (found.size != 1) return fail(if (found.isEmpty()) "No group has that name."
            else "Several groups match: " + found.take(8).joinToString())
        val name = found[0]
        val playlist = guide.channels.first { it.group == name }.playlistId
        if (position != "top" && position != "bottom") return fail("position is top or bottom")
        return ask("Move group $name to the $position of ${playlistName(playlist)}") { ctx ->
            val undo = GroupMenu.snapshotGroups(ctx, playlist)
            GroupMenu.moveGroup(ctx, guide, playlist, name, if (position == "top") 0 else Int.MAX_VALUE)
            undo
        }
    }

    // ---------------------------------------------------------------- clean up favorite names

    fun cleanUpNames(keep: JSONArray?, alsoRemove: JSONArray?): JSONObject {
        fun words(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it).trim().trimEnd(':', '|').trim() }
            .filter { it.isNotEmpty() }.toSet()
        val changes = NameCleanup.compute(context, favorites, includeDeclined = true, keep = words(keep), alsoRemove = words(alsoRemove))
        if (changes.isEmpty()) return JSONObject().put("status", "The favorite names are already tidy.")
        val before = changes.map { Triple(it.channel, overrides.name(it.channel), overrides.nameIsEdited(it.channel)) }
        return ask("Rename ${changes.size} favorites:\n" + NameCleanup.describe(changes, 12)) { ctx ->
            NameCleanup.apply(ctx, changes)
            val undo: () -> Unit = {
                before.forEach { (c, name, edited) -> ChannelOverrides.get(ctx).setName(c.streamUrl, name.takeIf { edited }) }
            }
            undo
        }
    }
}
