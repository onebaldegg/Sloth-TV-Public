package com.example.livetv.data

/**
 * Public guide (XMLTV) files that fill in channels a playlist's own guide lacks. A new playlist starts with them;
 * they can be removed in Settings > Playlists > EPG sources, and "Add suggested sources" puts them back. They are
 * downloaded from the sites named here (which see the TV's address, nothing else). Only files that need no login
 * belong in this list.
 */
object SuggestedEpgs {
    class Source(val name: String, val url: String)

    val all = listOf(
        Source("US channels (EPG Share)", "https://epgshare01.online/epgshare01/epg_ripper_US2.xml.gz"),
        Source("US local stations (EPG Share)", "https://epgshare01.online/epgshare01/epg_ripper_US_LOCALS1.xml.gz")
    )

    const val MAX_EXTRA = 5

    /** Suggested sources this playlist does not have yet. */
    fun missingFor(extra: List<String>) = all.filter { it.url !in extra }
}
