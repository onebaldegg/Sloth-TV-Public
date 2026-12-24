package com.example.livetv.data

import com.example.livetv.model.Channel

/**
 * Picks a logo for a channel that came without one, from a table built out of a public logo list. A wrong logo
 * is worse than none, so every step is an exact match: guide id, station call sign, or name within a country.
 */
class LogoMatch {

    val byId = HashMap<String, String>()        // lower-case channel id -> logo address
    val byName = HashMap<String, String>()      // "US|name key" -> logo address
    val byCall = HashMap<String, String>()      // US station call sign -> logo address
    val byStation = HashMap<String, String>()   // "CALL" and "CALL|network" -> the station's own logo

    val isEmpty get() = byId.isEmpty() && byName.isEmpty() && byCall.isEmpty() && byStation.isEmpty()

    /** The station's own logo, for a US local named with its call sign. */
    fun station(c: Channel): String? {
        val (country, name) = BackupStreams.countryAndName(c.name, c.group)
        if (country != "US") return null
        val call = CALL_IN_NAME.find(name)?.groupValues?.get(1) ?: return null
        val network = name.substringBefore('(').trim().substringAfterLast(' ').lowercase()
        return byStation["$call|$network"] ?: byStation[call]
    }

    /**
     * All channels with the best logo: local stations get their own, and channels with no logo, or a stand-in
     * picture shared by many different channels, get one from the table if there is one.
     */
    fun apply(channels: List<Channel>): List<Channel> {
        val users = HashMap<String, HashSet<String>>()
        for (c in channels) c.logoUrl?.takeIf { it.isNotBlank() }?.let { url ->
            val names = users.getOrPut(url) { HashSet() }
            if (names.size < SHARED) names += BackupStreams.key(c.name)
        }
        return channels.map { c ->
            val own = c.logoUrl?.takeIf { it.isNotBlank() }
            val logo = station(c) ?: if (own == null || users[own]!!.size >= SHARED) find(c) else null
            if (logo == null || logo == c.logoUrl) c else c.copy(logoUrl = logo)
        }
    }

    fun find(c: Channel): String? {
        c.tvgId?.substringBefore('@')?.trim()?.lowercase()?.let { id -> byId[id]?.let { return it } }

        val (country, name) = BackupStreams.countryAndName(c.name, c.group)
        val call = CALL_IN_NAME.find(c.name)?.groupValues?.get(1)
        if (country == "US" && call != null) byCall[call]?.let { return it }

        fun named(text: String): String? {
            val key = BackupStreams.key(text)
            return if (key.length < 2) null else byName["$country|$key"]
        }
        named(name)?.let { return it }
        named(name.replace(Regex("""(?i)\b(east|west)\b"""), " "))?.let { return it }
        // A local station without its own logo gets its network's: "NBC (WXYZ) Somewhere" -> NBC.
        if (call != null) named(name.substringBefore('('))?.let { return it }
        return null
    }

    companion object {
        private const val SHARED = 5        // this many different channels with one picture: it is a stand-in
        private val STATION_FILE = Regex("""(?:^|/)([a-z]+)[a-z0-9-]*-([kw][a-z]{2,3})-us\.png$""")

        /** (call sign, network) from a station logo's file name, e.g. "us-local/abc-10-kxtv-us.png". */
        fun stationFile(path: String): Pair<String, String>? =
            STATION_FILE.find(path)?.let { it.groupValues[2].uppercase() to it.groupValues[1] }

        private val CALL_IN_NAME = Regex("""\(([KW][A-Z]{2,3})(?:-?(?:TV|DT\d?))?\)""")
        private val CALL_FEED = Regex("""^([KW][A-Z]{2,3}?)(?:TV|DT\d?|LD\d?|CD|LP)?$""")

        /** The call sign a logo feed such as "KABCTV" stands for, or null for other feeds. */
        fun callSign(feed: String): String? = CALL_FEED.find(feed)?.groupValues?.get(1)
    }
}
