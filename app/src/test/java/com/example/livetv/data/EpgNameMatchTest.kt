package com.example.livetv.data

import com.example.livetv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpgNameMatchTest {

    private val source = EpgNameMatch(mapOf(
        "KXTV-DT.us_locals1" to listOf("KXTV-DT"),
        "KXTV-DT2.us_locals1" to listOf("KXTV-DT2"),
        "KESQ-DT.us_locals1" to listOf("KESQ-DT"),
        "ReelzChannel.HD.us2" to listOf("ReelzChannel HD"),
        "Disney.Channel.HD.us2" to listOf("Disney Channel HD"),
        "Disney.Channel.(Pacific).us2" to listOf("Disney Channel (Pacific)"),
        "ESPN.HD.us2" to listOf("ESPN HD"),
        "History.uk" to listOf("History"),
        "465038" to listOf("Nicktoons")
    ), "US")

    private fun find(name: String, group: String = "US | Entertainment") =
        source.find(Channel(null, name, null, group, name))

    @Test fun localsGoByCallSign() {
        assertEquals("KXTV-DT.us_locals1", find("ABC (KXTV) Sacramento CA"))
        assertEquals("KESQ-DT.us_locals1", find("CA | Palm Springs | ABC KESQ", group = "Local"))
        assertNull(find("ABC (KZZZ) Nowhere"))
    }

    @Test fun namesIgnoreTagsAndTheWordChannel() {
        assertEquals("ReelzChannel.HD.us2", find("Reelz"))
        assertEquals("ReelzChannel.HD.us2", find("MOV: REELZ"))
        assertEquals("465038", find("KIDS: NICKTOONS"))
        assertEquals("ESPN.HD.us2", find("ESPN FHD"))
        assertNull(find("ESPN 2"))
        assertNull(find("24/7 24 (L)"))
    }

    @Test fun coastsAndCountriesAreNotMixed() {
        assertEquals("Disney.Channel.HD.us2", find("KIDS: DISNEY CHANNEL EAST"))
        assertEquals("Disney.Channel.(Pacific).us2", find("KIDS: DISNEY CHANNEL WEST"))
        assertNull(find("ESPN West"))
        assertNull(find("UK: ESPN"))
        assertNull(find("ESPN", group = "Greece | Sports"))
        assertEquals("History.uk", find("UK: History"))
        assertNull(find("History"))
    }
}
