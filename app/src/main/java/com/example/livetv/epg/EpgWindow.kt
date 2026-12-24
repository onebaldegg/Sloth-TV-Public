package com.example.livetv.epg

/** The slice of time the TV guide shows and keeps: 1 hour back from now, up to 2 weeks ahead. */
object EpgWindow {
    const val PAST_MS = 60L * 60L * 1000L
    const val FUTURE_DAYS = 14
    const val FUTURE_MS = FUTURE_DAYS * 24L * 60L * 60L * 1000L
}
