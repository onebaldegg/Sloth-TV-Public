package com.example.livetv.data

/**
 * Shortens a provider's channel name to just the channel: "KIDS: CARTOON NETWORK EAST" -> "CARTOON NETWORK".
 * The category prefix goes, and so do picture tags and "EAST" / "WEST". "WEST" stays only where another favorite
 * would otherwise have the same name, to tell the two apart. Country prefixes ("UK:") and numbers ("00:") stay,
 * because they mark different feeds. The provider's name is kept underneath, so guide listings and backups
 * always know which coast a channel is.
 */
object NameTidy {

    /** Prefixes that are categories wherever they appear. */
    val KNOWN = setOf("SPORTS", "US", "USA", "KIDS", "LBW", "MOV", "NBA")

    private const val MANY = 8      // a prefix on this many of a playlist's channels is a category too

    private val PREFIX = Regex("""^\s*([A-Za-z0-9&+]{2,10})\s*[:|]\s*""")
    private val ENDING = Regex("""\s+(EAST|WEST|FHD|UHD|HD|SD)\s*$""", RegexOption.IGNORE_CASE)
    private val WEST = Regex("""\bwest\b""", RegexOption.IGNORE_CASE)

    private fun removable(prefix: String) = prefix.any { it.isLetter() } &&
        (prefix == "US" || prefix == "USA" || !BackupStreams.isCountry(prefix))

    /** The category prefixes of one playlist, judged from all its channel names. */
    fun categories(names: List<String>): Set<String> {
        val seen = HashMap<String, Int>()
        for (name in names) PREFIX.find(name)?.let { seen.merge(it.groupValues[1].uppercase(), 1, Int::plus) }
        return KNOWN + seen.filter { it.value >= MANY && removable(it.key) }.keys
    }

    /** [extra]: more words to drop from the end of a name, when the user asks. */
    fun tidy(name: String, categories: Set<String> = KNOWN, extra: Set<String> = emptySet()): String {
        var s = name.trim()
        while (true) {
            val m = PREFIX.find(s) ?: break
            val rest = s.substring(m.range.last + 1).trim()
            if (m.groupValues[1].uppercase() !in categories || rest.isEmpty()) break
            s = rest
        }
        while (true) {
            var shorter = s.replace(ENDING, "").trim()
            for (word in extra) if (shorter.endsWith(" $word", ignoreCase = true)) shorter = shorter.dropLast(word.length).trim()
            if (shorter == s || shorter.isEmpty()) break
            s = shorter
        }
        return s.ifBlank { name }
    }

    /** One channel of a list: the name shown now, the provider's name, and its playlist's categories. */
    class Named(
        val shown: String, val provider: String, val categories: Set<String> = KNOWN, val extra: Set<String> = emptySet()
    )

    /**
     * Names for a whole list: tidied, with " WEST" on a West Coast feed whose short name a non-West channel in
     * the list also has.
     */
    fun tidyAll(channels: List<Named>): List<String> {
        val short = channels.map { tidy(it.shown, it.categories, it.extra) }
        val west = channels.map { WEST.containsMatchIn(it.provider) }
        val notWest = short.indices.filter { !west[it] }.map { short[it].uppercase() }.toHashSet()
        return short.mapIndexed { i, name -> if (west[i] && name.uppercase() in notWest) "$name WEST" else name }
    }
}
