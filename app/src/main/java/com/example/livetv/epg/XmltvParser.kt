package com.example.livetv.epg

import android.util.Xml
import com.example.livetv.model.Program
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Parser for XMLTV EPG files (the open standard every IPTV guide uses).
 *
 * Reads <programme start="20260101120000 +0000" stop="..." channel="bbc1.uk">
 *          <title>...</title><desc>...</desc>
 *        </programme>
 *
 * Returns programs grouped by channel id so the UI can ask "what's on channel X now?".
 */
class XmltvParser {

    // XMLTV timestamps look like: 20260101123000 +0000  (the offset is optional)
    private val withZone = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    private val noZone = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)

    private fun parseTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim()
        return try {
            if (s.contains(' ')) withZone.parse(s)?.time ?: 0L
            else noZone.parse(s)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * @param wantedChannels only keep programmes for these EPG channel ids (a full XMLTV file lists many
     *   channels you don't have — dropping them keeps two weeks of guide data small enough for the Shield).
     * @param fromMillis / [toMillis] only keep programmes that overlap this window.
     */
    fun parse(
        input: InputStream,
        wantedChannels: Set<String>? = null,
        fromMillis: Long = Long.MIN_VALUE,
        toMillis: Long = Long.MAX_VALUE,
        /**
         * Called once, at the first programme, with the file's channels (id to display names). Returns further
         * ids to keep besides [wantedChannels]. XMLTV lists all channels before the programmes.
         */
        alsoWant: ((Map<String, List<String>>) -> Set<String>)? = null
    ): Map<String, List<Program>> {
        val listed = LinkedHashMap<String, MutableList<String>>()
        var keep = wantedChannels
        var asked = alsoWant == null
        val byChannel = HashMap<String, MutableList<Program>>()
        // Repeats and episodes reuse the same text over and over: keep one copy of each to save a lot of memory.
        val pool = HashMap<String, String>(1 shl 15)
        fun one(s: String) = pool.getOrPut(s) { s }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (!asked && event == XmlPullParser.START_TAG && parser.name == "channel") {
                val id = parser.getAttributeValue(null, "id").orEmpty()
                if (id.isNotEmpty()) listed.getOrPut(id) { mutableListOf() }
            }
            if (!asked && event == XmlPullParser.START_TAG && parser.name == "display-name") {
                val text = parser.nextText().trim().take(100)
                listed.entries.lastOrNull()?.value?.add(text)
            }
            if (event == XmlPullParser.START_TAG && parser.name == "programme") {
                if (!asked) {
                    asked = true
                    val more = alsoWant!!(listed)
                    keep = wantedChannels?.plus(more)
                }
                val channel = parser.getAttributeValue(null, "channel") ?: ""
                val start = parseTime(parser.getAttributeValue(null, "start"))
                val stop = parseTime(parser.getAttributeValue(null, "stop"))
                var title = ""
                var desc: String? = null

                // Walk the children of this <programme> until its end tag.
                var inner = parser.next()
                while (!(inner == XmlPullParser.END_TAG && parser.name == "programme")) {
                    if (inner == XmlPullParser.START_TAG) {
                        when (parser.name) {
                            "title" -> title = parser.nextText().trim().take(200)
                            "desc" -> desc = parser.nextText().trim()
                        }
                    }
                    inner = parser.next()
                }

                val wanted = keep == null || channel in keep!!
                if (channel.isNotEmpty() && wanted && stop > fromMillis && start < toMillis) {
                    byChannel.getOrPut(channel) { mutableListOf() }
                        .add(Program(one(channel), one(title), desc?.take(300)?.let { one(it) }, start, stop))
                }
            }
            event = parser.next()
        }

        // Sort each channel's programs by start time so "now/next" lookups are cheap.
        return byChannel.mapValues { (_, list) -> list.sortedBy { it.startMillis } }
    }
}
