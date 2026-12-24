package com.example.livetv.data

import com.example.livetv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogoMatchTest {

    private val logos = LogoMatch().apply {
        byName["US|abc"] = "abc"
        byName["US|nicktoons"] = "nicktoons"
        byName["US|history"] = "history-us"
        byName["UK|history"] = "history-uk"
        byName["US|disneychannel"] = "disney"
        byCall["KABC"] = "kabc"
        byId["reelz.us"] = "reelz"
    }

    private fun logo(name: String, group: String = "US | Entertainment", id: String? = null) =
        logos.find(Channel(tvgId = id, name = name, logoUrl = null, group = group, streamUrl = name))

    @Test fun localStationsUseTheirCallSignThenTheNetwork() {
        assertEquals("kabc", logo("ABC (KABC) Los Angeles CA"))
        assertEquals("abc", logo("ABC (WZZZ) Somewhere TX"))
    }

    @Test fun namesIgnoreTagsPrefixesAndCoast() {
        assertEquals("nicktoons", logo("KIDS: NICKTOONS HD"))
        assertEquals("disney", logo("KIDS: DISNEY CHANNEL WEST"))
        assertEquals("reelz", logo("Something else", id = "Reelz.us"))
    }

    @Test fun countriesAreKeptApartAndUnknownNamesGetNothing() {
        assertEquals("history-uk", logo("UK: History"))
        assertEquals("history-uk", logo("History", group = "UK | Factual"))
        assertEquals("history-us", logo("History"))
        assertNull(logo("24/7 24 (L)"))
        assertNull(logo("CA: History"))
    }

    @Test fun stationLogosReplaceStandInsButOtherLogosStay() {
        val table = LogoMatch().apply {
            val (call, network) = LogoMatch.stationFile("countries/united-states/us-local/abc-10-kxtv-us.png")!!
            byStation["$call|$network"] = "kxtv"
            byName["US|alpha"] = "alpha-lib"
        }
        fun ch(name: String, logo: String?) = Channel(null, name, logo, "US | Local", name)
        val shared = listOf("Alpha", "Bravo", "Charlie", "Delta", "Echo").map { ch(it, "news.png") }
        val out = table.apply(shared + ch("ABC (KXTV) Sacramento CA", "news.png") + ch("Foxtrot", "foxtrot.png"))
        assertEquals("alpha-lib", out[0].logoUrl)
        assertEquals("news.png", out[1].logoUrl)
        assertEquals("kxtv", out[5].logoUrl)
        assertEquals("foxtrot.png", out[6].logoUrl)
    }

    @Test fun callSignsComeFromFeedNames() {
        assertEquals("KABC", LogoMatch.callSign("KABCTV"))
        assertEquals("KARE", LogoMatch.callSign("KARE"))
        assertNull(LogoMatch.callSign("East"))
        assertNull(LogoMatch.callSign("K42JSD"))
    }
}
