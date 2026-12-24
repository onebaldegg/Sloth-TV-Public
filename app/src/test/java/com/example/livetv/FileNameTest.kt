package com.example.livetv

import com.example.livetv.recording.RecordingStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNameTest {
    @Test fun keepsTheProgramTitle() {
        assertEquals("Carl Higbie's Unfiltered", RecordingStorage.fileName("Carl Higbie's Unfiltered"))
        assertEquals("Live - NFL RedZone", RecordingStorage.fileName("Live: NFL RedZone"))
        assertEquals("Fútbol & Más (2)!", RecordingStorage.fileName("Fútbol & Más (2)!"))
        assertEquals("Who What Where", RecordingStorage.fileName("Who? \"What\" / Where*"))
        assertEquals("Recording", RecordingStorage.fileName("???"))
    }

    @Test fun aLongTitleInAnyScriptFitsADriveName() {
        val cjk = RecordingStorage.fileName("字".repeat(100))
        assertTrue(cjk.toByteArray(Charsets.UTF_8).size <= 150)
        val pair = String(Character.toChars(0x1F600))
        val emoji = RecordingStorage.fileName(pair.repeat(100))
        assertTrue(emoji.toByteArray(Charsets.UTF_8).size <= 150)
        assertEquals(emoji, String(emoji.toByteArray(Charsets.UTF_8), Charsets.UTF_8))        // no half of a pair left
        assertEquals("a".repeat(100), RecordingStorage.fileName("a".repeat(200)))
    }
}
