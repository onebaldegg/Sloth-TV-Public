package com.example.livetv.search

import com.example.livetv.data.PlaylistRepository
import com.example.livetv.model.Channel

/**
 * Unified search across a loaded Guide: a query matches a channel if its name or
 * group contains the text, OR if the channel has an upcoming program (within the
 * look-ahead window) whose title contains the text. One box, live + guide results.
 *
 * This is the groundwork for the "unified instant search" upgrade — VOD/series
 * results slot in here once those catalogs are loaded (milestone M1 follow-up).
 */
class SearchIndex(private val guide: PlaylistRepository.Guide) {

    private val lookAheadMillis = 12 * 60 * 60 * 1000L // 12 hours

    fun search(query: String, now: Long = System.currentTimeMillis()): List<Channel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return guide.channels

        return guide.channels.filter { channel ->
            val nameHit = channel.name.lowercase().contains(q) ||
                channel.group?.lowercase()?.contains(q) == true
            nameHit || upcomingTitleHit(channel, q, now)
        }
    }

    private fun upcomingTitleHit(channel: Channel, q: String, now: Long): Boolean {
        val id = channel.tvgId ?: return false
        val programs = guide.epg[id] ?: return false
        val horizon = now + lookAheadMillis
        return programs.any { p ->
            p.stopMillis >= now && p.startMillis <= horizon && p.title.lowercase().contains(q)
        }
    }
}
