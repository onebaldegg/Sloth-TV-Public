package com.example.livetv.playback

import java.util.Locale

/** Reading a live HLS playlist, and writing the longer one that live rewind plays from. */
object HlsList {

    /** [sequence] is the provider's number for the piece; [uri] is as written in the playlist. */
    class Piece(val sequence: Long, val seconds: Double, val uri: String, val discontinuity: Boolean)

    /** [supported] is false for encrypted and byte-range streams, which are played the ordinary way. */
    class Live(val target: Int, val pieces: List<Piece>, val ended: Boolean, val supported: Boolean)

    /**
     * Captions or subtitles sent as their own playlist, which only ordinary playback shows. Captions carried inside
     * the picture have no address of their own and are not meant.
     */
    fun separateCaptions(text: String): Boolean =
        text.lineSequence().any { it.trim().startsWith("#EXT-X-MEDIA:") && "TYPE=SUBTITLES" in it && "URI=" in it }

    /** The variant with the highest bit rate, if [text] is a master playlist. */
    fun bestVariant(text: String): String? {
        val lines = text.lines().map { it.trim() }
        var best: String? = null
        var most = -1L
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val bits = Regex("[:,]BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val next = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            // sound kept in a separate playlist cannot be saved alongside
            if (lines.any { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it && "URI=" in it }) return null
            if (bits > most) { most = bits; best = next }
        }
        return best
    }

    fun parse(text: String): Live {
        var target = 6
        var sequence = 0L
        var seconds = 0.0
        var jump = false
        var supported = text.trimStart().startsWith("#EXTM3U")
        var ended = false
        val pieces = ArrayList<Piece>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = (line.substringAfter(':').trim().toIntOrNull() ?: target).coerceIn(1, 120)
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXTINF:") -> seconds = (line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0)
                    .takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(600.0) ?: 0.0     // a hostile list cannot defeat the time limit
                line == "#EXT-X-DISCONTINUITY" -> jump = true
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#EXT-X-KEY:") && "METHOD=NONE" !in line -> supported = false
                line.startsWith("#EXT-X-MAP") || line.startsWith("#EXT-X-BYTERANGE") || line.startsWith("#EXT-X-STREAM-INF") ->
                    supported = false
                line.startsWith("#") -> Unit
                else -> {
                    pieces += Piece(sequence++, seconds, line, jump)
                    jump = false
                }
            }
        }
        return Live(target, pieces, ended, supported && pieces.isNotEmpty())
    }

    /** One saved piece, numbered [number] by us. */
    class Saved(val number: Long, val seconds: Double, val discontinuity: Boolean)

    /**
     * [jumpsBefore]: discontinuities that have already dropped off the front. [holdBack]: how many seconds behind the
     * newest video the player should play.
     */
    fun write(target: Int, saved: List<Saved>, jumpsBefore: Int, holdBack: Double, address: (Long) -> String): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n")
        append("#EXT-X-TARGETDURATION:").append(maxOf(target, saved.maxOfOrNull { Math.ceil(it.seconds).toInt() } ?: 0)).append('\n')
        append("#EXT-X-MEDIA-SEQUENCE:").append(saved.firstOrNull()?.number ?: 0).append('\n')
        append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(jumpsBefore).append('\n')
        append("#EXT-X-SERVER-CONTROL:HOLD-BACK=").append(String.format(Locale.US, "%.3f", holdBack)).append('\n')
        for (p in saved) {
            if (p.discontinuity) append("#EXT-X-DISCONTINUITY\n")
            append("#EXTINF:").append(String.format(Locale.US, "%.3f", p.seconds)).append(",\n")
            append(address(p.number)).append('\n')
        }
    }
}
