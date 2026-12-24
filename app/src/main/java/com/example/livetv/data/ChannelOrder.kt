package com.example.livetv.data

import android.content.Context
import com.example.livetv.model.Channel
import com.example.livetv.settings.SettingsStore

/**
 * The order channels appear in the TV guide, which is also the order the remote's Up/Down walks them.
 * Sorting thousands of names takes a moment, so the result is kept until something that affects it changes.
 */
object ChannelOrder {

    /** [position] is the channel's place in the provider's list (from 1); [number] is that unless you edited it. */
    class Entry(val number: Int, val position: Int, val channel: Channel)

    private var cachedGuide: PlaylistRepository.Guide? = null
    private var cachedKey: List<Any?> = emptyList()
    private var cached: List<Entry> = emptyList()

    /** Every channel, hidden groups included, in the chosen order. */
    fun all(context: Context, guide: PlaylistRepository.Guide): List<Entry> {
        val s = SettingsStore(context)
        val overrides = ChannelOverrides.get(context)
        val sorting = s.getString("guide_sorting", "name")
        val key = listOf(overrides, overrides.version, sorting, s.getBool("names_editor", true))
        if (guide === cachedGuide && key == cachedKey) return cached

        val entries = guide.channels.mapIndexed { i, c -> Entry(overrides.number(c, i + 1), i + 1, c) }
        cached = when (sorting) {
            "playlist" -> entries
            "number" -> entries.sortedWith(compareBy({ it.number }, { it.position }))
            else -> entries.sortedWith(compareBy<Entry, String>(NameOrder) { overrides.name(it.channel) }.thenBy { it.position })
        }
        cachedGuide = guide
        cachedKey = key
        return cached
    }
}
