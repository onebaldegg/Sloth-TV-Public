package com.example.livetv.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.example.livetv.R
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.PlaylistStore
import com.example.livetv.model.Channel
import com.example.livetv.settings.SettingsStore

/**
 * The groups column (TV guide and channel list): "All playlists" on top, then every switched-on playlist
 * with its own Favorites, All channels and groups (Catch-up among them, where the provider offers it). OK on a
 * heading folds or unfolds that section.
 *
 * A selection key is "playlist id | group"; an empty playlist id means all playlists.
 */
object GroupMenu {

    private const val SEP = "\u0002"
    private const val HEADER = "\u0003"
    private const val ALL = "\u0001all"
    private const val FAVORITES = "\u0001favorites"
    /** The made-up group of channels with catch-up: listed, moved and hidden like a provider's group. */
    private const val CATCHUP = "\u0001catchup"
    const val CATCHUP_SETTING = "grp_show_catchup"

    private fun visible(s: SettingsStore, group: String) =
        s.getBool(if (group == CATCHUP) CATCHUP_SETTING else "grp_show::$group", true)

    private fun label(group: String) = if (group == CATCHUP) "Catch-up" else group

    val DEFAULT = key("", ALL)

    /** The setting that shows a playlist's "All channels" entry ("" = the shared one under All playlists). */
    fun allSetting(playlistId: String) = "grp_all::" + playlistId.ifEmpty { "*" }

    fun allShown(context: Context, playlistId: String) = SettingsStore(context).getBool(allSetting(playlistId), true)

    /** Where a screen starts when it has no group yet, or its group is gone or hidden: the first list with channels. */
    fun fallback(context: Context, guide: PlaylistRepository.Guide, favorites: Set<String>): String {
        if (allShown(context, "")) return DEFAULT
        val s = SettingsStore(context)
        val hidden = guide.groups.filter { !s.getBool("grp_show::$it", true) }.toSet()
        return entries(context, guide).firstOrNull { e ->
            !e.header && guide.channels.any { shows(e.key, it, favorites, hidden) }
        }?.key ?: DEFAULT
    }

    private fun key(playlistId: String, group: String) = playlistId + SEP + group

    data class Entry(val label: String, val key: String, val header: Boolean = false, val open: Boolean = true)

    private fun matches(selected: String, channel: Channel, favorites: Set<String>): Boolean {
        val playlist = selected.substringBefore(SEP)
        if (playlist.isNotEmpty() && channel.playlistId != playlist) return false
        return when (val group = selected.substringAfter(SEP)) {
            ALL -> true
            FAVORITES -> channel.streamUrl in favorites
            CATCHUP -> com.example.livetv.data.Catchup.has(channel.streamUrl)
            else -> channel.group == group
        }
    }

    /**
     * What the guide and channel list show under [selected]. Hiding a group takes its channels out of every
     * view except Favorites (a channel the user starred stays there) and Catch-up (which would otherwise be empty
     * for anyone who has hidden the groups those channels come from).
     */
    fun shows(selected: String, channel: Channel, favorites: Set<String>, hidden: Set<String>): Boolean =
        matches(selected, channel, favorites) &&
            (selected.substringAfter(SEP).let { it == FAVORITES || it == CATCHUP } || (channel.group ?: "Uncategorized") !in hidden)

    /** True when the selection is a Favorites view (of one playlist or all). */
    fun isFavorites(selected: String) = selected.substringAfter(SEP) == FAVORITES

    private fun groupView(playlistId: String) = "groups$SEP$playlistId"

    const val FAVORITES_VIEW = "favorites"
    const val ALL_VIEW = "all"

    /** The selection key for a playlist's ("" = all playlists) Favorites, all channels, or a group. */
    fun viewKey(playlistId: String, view: String) = key(playlistId, when (view) {
        FAVORITES_VIEW -> FAVORITES
        ALL_VIEW -> ALL
        else -> view
    })

    /** The name of a selection for the screen: "Favorites", "Home favorites", a group's name... */
    fun title(context: Context, selected: String): String {
        val playlist = selected.substringBefore(SEP).takeIf { it.isNotEmpty() }?.let { PlaylistStore.get(context, it)?.name }
        return when (val group = selected.substringAfter(SEP)) {
            ALL -> if (playlist == null) "all channels" else "$playlist channels"
            FAVORITES -> if (playlist == null) "Favorites (all playlists)" else "$playlist Favorites"
            else -> label(group)
        }
    }

    /** Returns how to put a playlist's group order back as it is now. */
    fun snapshotGroups(context: Context, playlistId: String): () -> Unit {
        val order = com.example.livetv.data.ViewOrder
        val view = groupView(playlistId)
        val saved = order.snapshot(context, view)
        return { order.restore(context, view, saved) }
    }

    /** A playlist's group names: usual order, then the user's own order if they moved any. */
    private fun orderedGroups(
        context: Context, guide: PlaylistRepository.Guide, playlistId: String, inOrder: Boolean,
        channels: List<Channel> = guide.channels.filter { it.playlistId == playlistId }
    ): List<String> {
        var groups = channels.mapNotNull { it.group }.distinct()
        if (!inOrder) groups = groups.sorted()
        // first among them until the user moves it
        if (channels.any { com.example.livetv.data.Catchup.has(it.streamUrl) }) groups = listOf(CATCHUP) + groups
        val ordered = com.example.livetv.data.ViewOrder.apply(context, groupView(playlistId), groups) { it }
        // Until the user has moved it, Catch-up stays at the top, whatever order the other groups are in.
        return if (CATCHUP in ordered && !com.example.livetv.data.ViewOrder.isPlaced(context, groupView(playlistId), CATCHUP))
            listOf(CATCHUP) + (ordered - CATCHUP) else ordered
    }

    /** A playlist's group names as the column lists them (hidden ones left out). */
    fun shownGroups(context: Context, guide: PlaylistRepository.Guide, playlistId: String): List<String> {
        val s = SettingsStore(context)
        return orderedGroups(context, guide, playlistId, s.getString("app_groups_sorting", "name") == "playlist")
            .filter { visible(s, it) }
    }

    /** Moves [group] among the shown groups of its playlist; [to] is its new place, from 0. */
    fun moveGroup(context: Context, guide: PlaylistRepository.Guide, playlistId: String, group: String, to: Int) {
        val s = SettingsStore(context)
        val all = orderedGroups(context, guide, playlistId, s.getString("app_groups_sorting", "name") == "playlist")
        val shown = shownGroups(context, guide, playlistId).toMutableList()
        val from = shown.indexOf(group)
        if (from < 0) return
        shown.add(to.coerceIn(0, shown.size - 1), shown.removeAt(from))
        com.example.livetv.data.ViewOrder.save(context, groupView(playlistId), shown + all.filter { it !in shown })
    }

    /** The playlist and group a group row stands for. */
    fun playlistOf(selectionKey: String) = selectionKey.substringBefore(SEP)
    fun groupOf(selectionKey: String) = selectionKey.substringAfter(SEP)

    private fun closedKey(playlistId: String) = "grpmenu_closed::$playlistId"

    private fun entries(context: Context, guide: PlaylistRepository.Guide): List<Entry> {
        val s = SettingsStore(context)
        val out = ArrayList<Entry>()
        fun section(id: String, title: String, groups: List<Pair<String, String>>) {
            val open = !s.getBool(closedKey(id), false)
            out += Entry(title, HEADER + id, header = true, open = open)
            if (!open) return
            out += Entry("Favorites", key(id, FAVORITES))
            if (allShown(context, id)) out += Entry("All channels", key(id, ALL))
            groups.forEach { (label, group) -> out += Entry(label, key(id, group)) }
        }

        fun shown(group: String) = visible(s, group)
        val inOrder = s.getString("app_groups_sorting", "name") == "playlist"
        val byPlaylist = guide.channels.groupBy { it.playlistId }
        val playlists = com.example.livetv.data.PlaylistOrder.arrange(context, PlaylistStore.enabled(context))
            .filter { !byPlaylist[it.id].isNullOrEmpty() }

        // A channel list saved before the guide has loaded does not say which playlist it came from.
        section("", "All playlists",
            if (playlists.isEmpty()) guide.groupsFor(context).filter(::shown).map { it to it } else emptyList())
        for (p in playlists) {
            val groups = orderedGroups(context, guide, p.id, inOrder, byPlaylist.getValue(p.id))
            // Same-named groups in two playlists carry " · playlist"; under that playlist's heading it is not needed.
            section(p.id, p.name, groups.filter(::shown).map { label(it).removeSuffix(" · ${p.name}") to it })
        }
        return out
    }

    /** Fills [container]. The caller keeps the current selection and hands it over through [selected]. */
    fun render(
        container: LinearLayout,
        guide: PlaylistRepository.Guide,
        palette: Palette,
        textSize: Float,
        selected: () -> String,
        /** Holding OK on a group (its row key and label); null where groups cannot be moved. */
        onHold: ((String, String) -> Unit)? = null,
        onSelect: (String) -> Unit
    ) {
        val context = container.context
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        container.removeAllViews()
        for (e in entries(context, guide)) {
            container.addView(Button(context).apply {
                text = e.label
                tag = e.key
                isAllCaps = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                this.textSize = if (e.header) textSize + 1 else textSize
                if (e.header) setTypeface(typeface, android.graphics.Typeface.BOLD)
                minHeight = 0; minimumHeight = 0
                stateListAnimator = null
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(if (e.header) 10 else 22), dp(9), dp(10), dp(9))
                background = palette.rowBackground(dp(8).toFloat())
                setTextColor(palette.titleColors())
                if (e.header) {
                    setCompoundDrawablesRelativeWithIntrinsicBounds(
                        0, 0, if (e.open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, 0)
                    compoundDrawableTintList = palette.titleColors()
                    contentDescription = e.label + if (e.open) ", open" else ", closed"
                }
                isSelected = e.key == selected()
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) }
                // Handled here: the scrolling column ignores a jump to an item that is far off screen.
                setOnKeyListener { v, code, event ->
                    val step = when (code) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
                    if (step != 0 && event.action == KeyEvent.ACTION_DOWN) {
                        val next = (container.indexOfChild(v) + step).mod(container.childCount)
                        container.getChildAt(next).requestFocus()
                    }
                    step != 0
                }
                val group = e.key.substringAfter(SEP, "")
                if (!e.header && group != ALL && group != FAVORITES && e.key.substringBefore(SEP).isNotEmpty()) {
                    if (onHold != null) setTag(com.example.livetv.R.id.tag_long_press, Runnable { onHold(e.key, e.label) })
                }
                setOnClickListener {
                    if (e.header) {
                        val id = e.key.removePrefix(HEADER)
                        SettingsStore(context).toggle(closedKey(id), false)
                        render(container, guide, palette, textSize, selected, onHold, onSelect)
                        container.findViewWithTag<View>(e.key)?.requestFocus()
                    } else {
                        onSelect(e.key)
                        mark(container, e.key)
                    }
                }
            })
        }
    }

    fun mark(container: LinearLayout, selected: String) {
        for (i in 0 until container.childCount) container.getChildAt(i).let { it.isSelected = it.tag == selected }
    }

    /** The highlighted entry's row, or the first row when its section is folded away. */
    fun focusTarget(container: LinearLayout): View? =
        (0 until container.childCount).map { container.getChildAt(it) }.firstOrNull { it.isSelected }
            ?: container.getChildAt(0)

    /** False when [selected] points at a group or playlist that no longer exists (or is now hidden). */
    fun exists(context: Context, guide: PlaylistRepository.Guide, selected: String): Boolean {
        val playlist = selected.substringBefore(SEP)
        val group = selected.substringAfter(SEP)
        if (playlist.isNotEmpty() && guide.channels.none { it.playlistId == playlist }) return false
        if (group == ALL) return allShown(context, playlist)
        if (group == FAVORITES) return true
        if (!visible(SettingsStore(context), group)) return false
        return if (group == CATCHUP) guide.channels.any { matches(selected, it, emptySet()) }
        else guide.channels.any { it.group == group }
    }
}
