package com.example.livetv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameTidyTest {

    @Test fun prefixesPictureTagsAndEastGo() {
        assertEquals("CARTOON NETWORK", NameTidy.tidy("KIDS: CARTOON NETWORK EAST"))
        assertEquals("ESPN NEWS", NameTidy.tidy("SPORTS: ESPN NEWS"))
        assertEquals("Adult Swim", NameTidy.tidy("US: Adult Swim HD"))
        assertEquals("E! ENTERTAINMENT", NameTidy.tidy("US: E! ENTERTAINMENT EAST"))
        assertEquals("NBA TV", NameTidy.tidy("NBA: NBA TV"))
        assertEquals("HBO Comedy", NameTidy.tidy("LBW: HBO Comedy"))
        assertEquals("ESPN", NameTidy.tidy("US | ESPN"))
    }

    @Test fun westStaysOnlyToTellTwinsApart() {
        fun n(shown: String, provider: String = shown) = NameTidy.Named(shown, provider)
        val out = NameTidy.tidyAll(listOf(
            n("HBO", "MOV: HBO"), n("HBO", "MOV: HBO WEST"),          // already renamed: the provider name says West
            n("FOOD NETWORK WEST"),
            n("US: Showtime"), n("SHOWTIME WEST", "MOV: SHOWTIME WEST"),
            n("MLB NETWORK"), n("SPORTS: MLB NETWORK")))
        assertEquals(listOf("HBO", "HBO WEST", "FOOD NETWORK", "Showtime", "SHOWTIME WEST", "MLB NETWORK", "MLB NETWORK"), out)
    }

    @Test fun aPlaylistsOwnPrefixesAreFoundButCountriesAndNumbersStay() {
        val names = (1..10).map { "ENT: Channel $it" } + (1..10).map { "UK: Channel $it" } +
            (1..10).map { "00: Race $it" } + listOf("CSI: Miami")
        val found = NameTidy.categories(names)
        assertTrue("ENT" in found)
        assertFalse("UK" in found)
        assertFalse("00" in found)
        assertFalse("CSI" in found)
        assertEquals("A&E", NameTidy.tidy("ENT: A&E HD", found))
        assertEquals("UK: History", NameTidy.tidy("UK: History", found))
        assertEquals("CSI: Miami", NameTidy.tidy("CSI: Miami", found))
    }

    @Test fun otherNamesStay() {
        assertEquals("ABC (KABC) Los Angeles CA", NameTidy.tidy("ABC (KABC) Los Angeles CA"))
        assertEquals("MLB NETWORK", NameTidy.tidy("MLB NETWORK"))
        assertEquals("EAST", NameTidy.tidy("US: EAST"))
    }
}
