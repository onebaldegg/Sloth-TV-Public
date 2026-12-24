package com.example.livetv.ai

import android.content.Context
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.GuideHolder
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import com.example.livetv.settings.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Searches the TV guide that is already loaded on the device. The assistant calls this instead of being
 * sent the guide (which has tens of thousands of programs), so requests stay small and results are real.
 */
object GuideSearch {

    data class Hit(
        val n: Int,
        val channel: Channel,
        val channelName: String,
        val number: Int,
        val program: Program,
        val channelOnly: Boolean = false,     // matched by channel name and has no guide data
        val favorite: Boolean = false
    )

    /** The same channel listed several times (HD, other source) showing the same thing counts once. */
    private fun sameShowing(h: Hit) = com.example.livetv.data.BackupStreams.key(h.channelName).ifEmpty { h.channelName } +
        "|" + h.program.startMillis + "|" + h.program.title.lowercase()

    private val STOP = setOf("a", "an", "the", "on", "in", "at", "of", "for", "to", "and", "or", "is", "any", "some",
        "show", "shows", "program", "programs", "tv", "channel", "channels", "watch", "find", "me", "what", "whats")

    private val dayFmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    fun whenText(p: Program): String =
        dayFmt.format(Date(p.startMillis)) + " - " + timeFmt.format(Date(p.stopMillis))

    fun search(
        ctx: Context,
        query: String?,
        group: String? = null,
        channel: String? = null,
        fromHours: Double? = null,
        toHours: Double? = null,
        airingNow: Boolean = false,
        limit: Int = 12,
        upcomingOnly: Boolean = false,
        favorites: Set<String> = emptySet()
    ): List<Hit> {
        val guide = GuideHolder.guide ?: return emptyList()
        val overrides = ChannelOverrides.get(ctx)
        val settings = SettingsStore(ctx)
        val now = System.currentTimeMillis()
        val h = 3_600_000L
        val winStart = now + ((fromHours ?: 0.0).coerceIn(-1.0, 336.0) * h).toLong()
        val winEnd = if (airingNow) now + 1 else now + ((toHours ?: 24.0).coerceIn(0.0, 336.0) * h).toLong()
        // "cooking|food|chef" means any of these; words within one alternative must all match.
        val alts = (query ?: "").lowercase().split('|').map { a -> a.split(Regex("[^a-z0-9]+")).filter { it.length > 1 && it !in STOP } }
            .filter { it.isNotEmpty() }
        val groupQ = group?.trim()?.lowercase().orEmpty()
        val channelQ = channel?.trim()?.lowercase().orEmpty()

        data class Scored(val hit: Hit, val score: Int)
        val out = ArrayList<Scored>()
        guide.channels.forEachIndexed { i, c ->
            val grp = c.group ?: "Uncategorized"
            val favorite = c.streamUrl in favorites
            // As in the guide, a favorite stays available when its group is hidden.
            if (!favorite && !settings.getBool("grp_show::$grp", true)) return@forEachIndexed
            if (groupQ.isNotEmpty() && !grp.lowercase().contains(groupQ)) return@forEachIndexed
            val name = overrides.name(c)
            if (channelQ.isNotEmpty() && !name.lowercase().contains(channelQ)) return@forEachIndexed
            val id = c.tvgId ?: return@forEachIndexed
            val programs = guide.epg[id] ?: return@forEachIndexed
            val number = overrides.number(c, i + 1)
            for (p in programs) {
                if (p.stopMillis <= winStart || p.startMillis >= winEnd) continue
                if (airingNow && !p.isLiveAt(now)) continue
                if (upcomingOnly && p.startMillis <= now) continue
                var score = 0
                if (alts.isNotEmpty()) {
                    val title = p.title.lowercase()
                    val desc = p.description?.lowercase().orEmpty()
                    val extra = (name + " " + grp).lowercase()
                    var best = -1
                    for (tokens in alts) {
                        var sc = 0
                        var all = true
                        for (t in tokens) {
                            sc += when {
                                title.contains(t) -> 3
                                desc.contains(t) -> 1
                                extra.contains(t) -> 1
                                else -> { all = false; 0 }
                            }
                        }
                        if (all && sc > best) best = sc
                    }
                    if (best < 0) continue
                    score = best
                }
                out += Scored(Hit(0, c, name, number, p, favorite = favorite), score)
            }
        }
        // Best match first; among equals the user's favorites, then the soonest.
        return out.sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.hit.favorite }
                .thenBy { it.hit.program.startMillis })
            .map { it.hit }.distinctBy(::sameShowing)
            .take(limit.coerceIn(1, 30))
            .mapIndexed { i, h -> h.copy(n = i + 1) }
    }

    /** Channels whose name matches every word, including those with no guide data. */
    fun findChannels(ctx: Context, query: String?, limit: Int = 12, favorites: Set<String> = emptySet()): List<Hit> {
        val guide = GuideHolder.guide ?: return emptyList()
        val tokens = (query ?: "").lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in STOP }
        if (tokens.isEmpty()) return emptyList()
        val overrides = ChannelOverrides.get(ctx)
        val settings = SettingsStore(ctx)
        val now = System.currentTimeMillis()
        val out = ArrayList<Hit>()
        guide.channels.forEachIndexed { i, c ->
            val favorite = c.streamUrl in favorites
            if (!favorite && !settings.getBool("grp_show::" + (c.group ?: "Uncategorized"), true)) return@forEachIndexed
            val name = overrides.name(c)
            val low = name.lowercase()
            if (!tokens.all { low.contains(it) }) return@forEachIndexed
            val current = guide.nowPlaying(c, now)
            out += Hit(out.size + 1, c, name, overrides.number(c, i + 1),
                current ?: Program("", "Live channel", null, now, now + 3_600_000L), channelOnly = current == null,
                favorite = favorite)
        }
        return out.sortedByDescending { it.favorite }.distinctBy(::sameShowing)
            .take(limit.coerceIn(1, 30)).mapIndexed { i, h -> h.copy(n = i + 1) }
    }

    fun groups(ctx: Context): List<String> {
        val settings = SettingsStore(ctx)
        return GuideHolder.guide?.channels.orEmpty().mapNotNull { it.group }.distinct()
            .filter { settings.getBool("grp_show::$it", true) }.sorted()
    }

    /** The compact form handed back to the assistant. */
    fun toJson(hits: List<Hit>, showNumbers: Boolean): JSONObject {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        for (h in hits) arr.put(JSONObject()
            .put("n", h.n).put("channel", h.channelName).apply { if (showNumbers) put("number", h.number) }
            .put("favorite", h.favorite)
            .put("title", h.program.title).put("when", whenText(h.program))
            .put("airing_now", h.program.isLiveAt(now))
            .put("group", h.channel.group ?: "")
            .put("description", (h.program.description ?: "").take(320)))
        return JSONObject().put("count", hits.size).put("results", arr)
    }
}
