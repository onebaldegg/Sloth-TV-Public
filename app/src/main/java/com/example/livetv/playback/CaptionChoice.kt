package com.example.livetv.playback

/** Which caption track to switch on by itself (muted, or captions left on). */
object CaptionChoice {

    /**
     * [guessed]: a built-in CC track the stream never declared. The player offers one just in case, and it is often
     * empty. [separate]: subtitles the channel sends on their own.
     */
    class Track(val guessed: Boolean, val separate: Boolean, val language: String?)

    /**
     * The first track, unless that is only a guess and there are separate subtitles in the TV's language (or in no
     * stated language). Returns -1 when there are no tracks.
     */
    fun pick(tracks: List<Track>, language: String): Int {
        if (tracks.isEmpty()) return -1
        if (!tracks[0].guessed) return 0
        val wanted = base(language)
        val own = tracks.indexOfFirst { it.separate && base(it.language) == wanted }
        val unstated = tracks.indexOfFirst { it.separate && base(it.language) == null }
        return if (own >= 0) own else if (unstated >= 0) unstated else 0
    }

    private val threeLetters = mapOf("eng" to "en", "spa" to "es", "fra" to "fr", "fre" to "fr", "deu" to "de",
        "ger" to "de", "ita" to "it", "por" to "pt", "nld" to "nl", "dut" to "nl")

    private fun base(language: String?): String? {
        val code = language?.lowercase()?.substringBefore('-')?.takeIf { it.isNotBlank() && it != "und" } ?: return null
        return threeLetters[code] ?: code
    }
}
