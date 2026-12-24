package com.example.livetv.data

import com.example.livetv.model.Channel

/**
 * Finds a guide source's channel for a playlist channel by station call sign or by name, for when their ids
 * differ. A wrong guide is worse than an empty one, so: same name once tags such as HD are set aside, same
 * country, and a West Coast feed only ever takes West Coast listings (East Coast ones are hours off).
 */
class EpgNameMatch(
    /** The source's channel ids with their display names. */
    source: Map<String, List<String>>,
    /** Country to assume for ids that do not say, or null to leave those out. */
    defaultCountry: String?
) {

    private val calls = HashMap<String, String>()   // call sign -> source id
    private val names = HashMap<String, String>()   // "US|west|name key" -> source id
    private val loose = HashMap<String, String>()   // the same without a closing "channel"

    init {
        for ((id, shown) in source) {
            val country = ID_COUNTRY.find(id)?.groupValues?.get(1)?.uppercase() ?: defaultCountry ?: continue
            for (name in shown + id.replace(ID_COUNTRY, "").replace('.', ' ')) {
                if (country == "US") STATION.find(name.trim())?.let { calls.putIfAbsent(it.groupValues[1], id) }
                val (side, rest) = side(name)
                val key = BackupStreams.key(rest)
                if (key.length < 3) continue
                names.putIfAbsent("$country|$side|$key", id)
                if (key.endsWith("channel") && key.length >= 10) loose.putIfAbsent("$country|$side|${key.removeSuffix("channel")}", id)
            }
        }
    }

    /** The source id whose listings fit [c], or null. */
    fun find(c: Channel): String? {
        if (FOREIGN.containsMatchIn(c.name) || FOREIGN.containsMatchIn(c.group.orEmpty())) return null
        // K and W call signs are US stations, whatever a prefix says ("CA | Palm Springs | ..." is California).
        callSign(c.name)?.let { call -> calls[call]?.let { return it } }
        val (country, name) = BackupStreams.countryAndName(c.name, c.group)
        val (side, rest) = side(name)
        val key = BackupStreams.key(rest)
        if (key.length < 3) return null
        val full = "$country|$side|$key"
        return names[full] ?: loose[full]
            ?: if (key.endsWith("channel") && key.length >= 10) names["$country|$side|${key.removeSuffix("channel")}"] else null
    }

    companion object {
        private val ID_COUNTRY = Regex("""\.([a-z]{2})(?:\d+|_locals\d+)?$""")
        private val STATION = Regex("""^([KW][A-Z]{2,3})(?:-(?:DT|TV|CD|LD|HD))?$""")      // not "-DT2" sub-channels
        private val IN_BRACKETS = Regex("""\(([KW][A-Z]{2,3})(?:-?(?:TV|DT))?\)""")
        private val NETWORK = Regex("""\b(ABC|CBS|NBC|FOX|PBS|CW)\b""")
        private val LAST_WORD = Regex("""\b([KW][A-Z]{3})(?:\s+(?:HD|FHD|SD))?\s*$""")

        // Countries and languages spelled out in names or groups: not for US (or short-code) listings.
        private val FOREIGN = Regex(
            """(?i)\b(greece|belgium|netherlands|brazil|argentina|mexico|spain|turkey|albania|peru|colombia|costa rica|dominican|french|france|germany|italy|portugal|poland|india|arabic|africa|latino|latin|espanol|español)\b"""
        )

        /** "KXTV" from "ABC (KXTV) Sacramento" or "Palm Springs | ABC KESQ". */
        fun callSign(name: String): String? = IN_BRACKETS.find(name)?.groupValues?.get(1)
            ?: LAST_WORD.find(name)?.groupValues?.get(1)?.takeIf { it != "WEST" && NETWORK.containsMatchIn(name) }

        /** ("west" or "", the name without its coast words). East is what a name means when it says nothing. */
        private fun side(name: String): Pair<String, String> {
            val west = Regex("""(?i)\(?\b(west|pacific)\b\)?""")
            val east = Regex("""(?i)\(?\b(east|eastern)\b\)?""")
            val isWest = west.containsMatchIn(name)
            return (if (isWest) "west" else "") to name.replace(west, " ").replace(east, " ")
        }
    }
}
