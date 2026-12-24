package com.example.livetv.playlist

import com.example.livetv.model.Channel

/**
 * Parser for extended M3U playlists (the de-facto IPTV format).
 *
 * Example of what it reads:
 *   #EXTM3U
 *   #EXTINF:-1 tvg-id="bbc1.uk" tvg-name="BBC One" tvg-logo="http://.../bbc1.png" group-title="UK",BBC One
 *   #EXTVLCOPT:http-user-agent=MyAgent/1.0
 *   http://server/stream/bbc1.m3u8
 *
 * Nothing here is specific to any app — this is the published M3U/EXTINF convention.
 */
object M3UParser {

    // Names come from the provider: a limit keeps one absurdly long name from slowing everything that handles names.
    private const val MAX_NAME = 200
    private const val MAX_GROUP = 100
    private const val MAX_URL = 8000

    // Pulls key="value" pairs out of the #EXTINF line.
    private val attrRegex = Regex("""([a-zA-Z0-9-]+)="([^"]*)"""")

    fun parse(text: String): List<Channel> {
        val channels = mutableListOf<Channel>()
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

        var pendingName: String? = null
        var pendingAttrs: Map<String, String> = emptyMap()
        var pendingUserAgent: String? = null
        var pendingReferer: String? = null

        for (line in lines) {
            when {
                line.startsWith("#EXTM3U") -> {
                    // header; ignore
                }

                line.startsWith("#EXTINF") -> {
                    pendingAttrs = attrRegex.findAll(line)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    // The display title is everything after the last comma.
                    pendingName = line.substringAfterLast(',', "").trim().take(MAX_NAME)
                    pendingUserAgent = null
                    pendingReferer = null
                }

                // Optional stream options used by VLC/Kodi-style playlists.
                line.startsWith("#EXTVLCOPT", ignoreCase = true) ||
                line.startsWith("#KODIPROP", ignoreCase = true) -> {
                    val value = line.substringAfter(':', "").substringAfter('=', "").trim()
                    val lower = line.lowercase()
                    when {
                        lower.contains("user-agent") || lower.contains("user_agent") ->
                            pendingUserAgent = value
                        lower.contains("referer") || lower.contains("referrer") ->
                            pendingReferer = value
                    }
                }

                line.startsWith("#") -> {
                    // some other directive we don't need yet
                }

                else -> {
                    // A non-comment line is the stream URL that closes the current entry.
                    val name = (pendingAttrs["tvg-name"]?.takeIf { it.isNotBlank() }
                        ?: pendingName?.takeIf { it.isNotBlank() }
                        ?: "Channel ${channels.size + 1}").take(MAX_NAME)

                    channels += Channel(
                        tvgId = pendingAttrs["tvg-id"]?.takeIf { it.isNotBlank() }?.take(200),
                        name = name,
                        logoUrl = pendingAttrs["tvg-logo"]?.takeIf { it.isNotBlank() }?.take(2000),
                        group = pendingAttrs["group-title"]?.takeIf { it.isNotBlank() }?.take(MAX_GROUP),
                        streamUrl = line.take(MAX_URL),
                        userAgent = pendingUserAgent?.take(300),
                        referer = pendingReferer?.take(2000)
                    )
                    // reset for the next entry
                    pendingName = null
                    pendingAttrs = emptyMap()
                    pendingUserAgent = null
                    pendingReferer = null
                }
            }
        }
        return channels
    }
}
