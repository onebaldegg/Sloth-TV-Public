package com.example.livetv.data

import com.example.livetv.model.Channel
import java.text.Normalizer
import java.util.Locale

/**
 * Finds other streams of the same channel, for when one stops working. "The same" means the same name once
 * tags such as HD or a category prefix are set aside, from the same country. Guide ids are not trusted:
 * providers reuse them on unrelated channels. Streams from another playlist come first. Picking the wrong
 * channel would be worse than none, so the match is strict.
 */
object BackupStreams {

    // Name or group prefixes ("UK | ...") that mean a different country's feed. US counts as no prefix.
    private val COUNTRIES = setOf(
        "al", "alb", "ar", "au", "aus", "at", "be", "br", "ca", "can", "car", "ch", "cl", "co", "cr", "cz", "de",
        "dk", "do", "dom", "es", "esp", "fi", "fr", "gr", "hu", "ie", "il", "in", "ind", "it", "ita", "lat",
        "mx", "mex", "nl", "no", "nz", "pe", "ph", "pk", "pl", "pr", "pt", "ro", "rs", "ru", "se", "tr", "uk",
        "ven", "za", "arg", "bra", "ger", "fra", "por", "swe", "nor", "den"
    )
    /** True for a prefix that names a country ("UK", "CA"). */
    fun isCountry(prefix: String) = prefix.lowercase(Locale.US) in COUNTRIES

    private val PREFIX = Regex("""^\s*([a-z0-9]{2,6})\s*[:|]\s*""")
    private val TAGS = Regex("""\b(hd|fhd|uhd|sd|4k|8k|hevc|h264|h265|raw|2160p|1080p|720p|576p|480p|60fps|50fps|backup|vip)\b|\(l\)""")

    /** Lower case, with look-alike letters (small raised "HD" and the like) turned into plain ones. */
    private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase(Locale.US)

    /** The name reduced to what identifies the channel. */
    fun key(name: String): String {
        var s = plain(name.take(300))
        var strips = 0
        while (strips++ < 8) {                                // a few prefixes at most; copying a huge name in a loop is slow
            val m = PREFIX.find(s) ?: break
            if (m.groupValues[1] in COUNTRIES) break          // a country stays part of the name
            if (m.groupValues[1].all { it.isDigit() }) break      // "00:", "01:" are different event feeds
            s = s.substring(m.range.last + 1)
        }
        s = s.replace(TAGS, " ")
        return s.filter { it.isLetterOrDigit() || it == '+' }
    }

    private fun isWest(name: String) = Regex("""\b(west|pacific)\b""").containsMatchIn(plain(name))

    private fun region(c: Channel): String? = listOf(c.name, c.group.orEmpty())
        .firstNotNullOfOrNull { PREFIX.find(plain(it))?.groupValues?.get(1)?.takeIf { p -> p in COUNTRIES } }

    /**
     * The country a name or group points to ("UK | ..."; the US when neither says), and the name without
     * that country prefix.
     */
    fun countryAndName(name: String, group: String?): Pair<String, String> {
        fun prefix(text: String) = PREFIX.find(plain(text))?.takeIf { it.groupValues[1] in COUNTRIES }
        val own = prefix(name)
        val code = (own ?: prefix(group.orEmpty()))?.groupValues?.get(1)
        // Other prefixes ("KIDS: ") are categories and fall away in key(); only the country's is cut here.
        val rest = if (own != null) name.substring(name.indexOfAny(charArrayOf(':', '|')) + 1) else name
        val country = when (code) { null -> "US"; "can", "car" -> "CA"; "aus" -> "AU"; "mex" -> "MX"; else -> code.uppercase(Locale.US) }
        return country to rest.trim()
    }

    /**
     * Other streams of [failed] among [all], best first. [shownName] is the name the user sees (they may have
     * renamed the channel).
     */
    fun candidates(all: List<Channel>, failed: Channel, shownName: (Channel) -> String): List<Channel> {
        val wanted = setOf(key(failed.name), key(shownName(failed))).filter { it.length >= 3 }.toSet()
        // A title we know nothing else about (the stream is no longer listed) can only be matched by name.
        val known = failed.group != null || failed.playlistId.isNotEmpty()
        val country = region(failed)
        // From the provider's names, not the shown ones: a West feed (3 hours behind) only backs up a West feed.
        val west = isWest(failed.name)

        val found = ArrayList<Pair<Int, Channel>>()
        for (c in all) {
            if (c.streamUrl == failed.streamUrl) continue
            if (key(c.name) !in wanted && key(shownName(c)) !in wanted) continue
            if (known && region(c) != country) continue
            if (known && isWest(c.name) != west) continue
            val otherPlaylist = failed.playlistId.isNotEmpty() && c.playlistId != failed.playlistId
            found += (if (otherPlaylist) 0 else 1) to c
        }
        return found.sortedBy { it.first }.map { it.second }.distinctBy { it.streamUrl }
    }
}
