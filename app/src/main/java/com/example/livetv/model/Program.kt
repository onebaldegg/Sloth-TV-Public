package com.example.livetv.model

/**
 * One EPG entry: a program airing on a channel between [startMillis] and [stopMillis].
 * Parsed from an XMLTV <programme> element.
 */
data class Program(
    val channelId: String,     // matches Channel.tvgId
    val title: String,
    val description: String?,
    val startMillis: Long,
    val stopMillis: Long
) {
    fun isLiveAt(now: Long): Boolean = now in startMillis until stopMillis

    /** 0f..1f progress through the program, for a "now playing" progress bar. */
    fun progressAt(now: Long): Float {
        val span = (stopMillis - startMillis).coerceAtLeast(1)
        return ((now - startMillis).toFloat() / span).coerceIn(0f, 1f)
    }
}

/** The small raised "Live" that some guides add to a title (the user does not want it shown in the TV guide). */
private val LIVE_TAG = Regex("\\s*\u1D38[\u2071\u1DA6]\u1D5B\u1D49")

fun withoutLiveTag(title: String): String = title.replace(LIVE_TAG, "")
