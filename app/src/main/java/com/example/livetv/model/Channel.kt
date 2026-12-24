package com.example.livetv.model

/**
 * A single playable channel, as described by one #EXTINF entry in an M3U playlist.
 *
 * tvgId is the link between the playlist and the EPG: the same id appears as
 * channel@id in the XMLTV file, which is how we attach a program guide.
 */
data class Channel(
    val tvgId: String?,        // tvg-id="..."  -> matches XMLTV <channel id="...">
    val name: String,          // display name (from tvg-name or the #EXTINF title)
    val logoUrl: String?,      // tvg-logo="..."
    val group: String?,        // group-title="..."  -> used to build the category rows
    val streamUrl: String,     // the URL on the line after #EXTINF
    val userAgent: String? = null,   // optional per-channel override (#EXTVLCOPT / #KODIPROP)
    val referer: String? = null,
    var isFavorite: Boolean = false,
    val playlistId: String = ""     // which of the user's playlists this channel came from
)
