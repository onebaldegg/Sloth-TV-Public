package com.example.livetv

import com.example.livetv.playback.CaptionChoice
import com.example.livetv.playback.CaptionChoice.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionChoiceTest {
    private val guess = Track(guessed = true, separate = false, language = null)
    private val declared = Track(guessed = false, separate = false, language = "en")
    private fun subs(language: String?) = Track(guessed = false, separate = true, language = language)

    @Test fun separateSubtitlesBeatAGuessedTrack() {
        assertEquals(1, CaptionChoice.pick(listOf(guess, subs("en")), "en"))
        assertEquals(1, CaptionChoice.pick(listOf(guess, subs("eng")), "en"))
        assertEquals(1, CaptionChoice.pick(listOf(guess, subs(null)), "en"))
        assertEquals(2, CaptionChoice.pick(listOf(guess, subs("fr"), subs("en-US")), "en"))
    }

    @Test fun otherwiseTheFirstTrackAsBefore() {
        assertEquals(0, CaptionChoice.pick(listOf(guess), "en"))
        assertEquals(0, CaptionChoice.pick(listOf(guess, subs("fr")), "en"))      // foreign only: keep built-in
        assertEquals(0, CaptionChoice.pick(listOf(declared, subs("en")), "en"))   // the channel declared its CC
        assertEquals(0, CaptionChoice.pick(listOf(subs("fr"), subs("en")), "en"))
        assertEquals(-1, CaptionChoice.pick(emptyList(), "en"))
    }
}
