package com.example.livetv.data

import com.example.livetv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupStreamsTest {

    private fun ch(name: String, url: String, playlist: String = "a", group: String? = "US | Entertainment", id: String? = null) =
        Channel(tvgId = id, name = name, logoUrl = null, group = group, streamUrl = url, playlistId = playlist)

    private fun backups(failed: Channel, vararg others: Channel) =
        BackupStreams.candidates(listOf(failed) + others, failed) { it.name }.map { it.streamUrl }

    @Test fun otherPlaylistComesFirstAndTagsAreIgnored() {
        val failed = ch("Reelz", "1")
        assertEquals(listOf("3", "2"), backups(failed, ch("MOV: REELZ", "2"), ch("REELZ ᴴᴰ", "3", playlist = "b")))
        assertEquals(listOf("4"), backups(failed, ch("US: Reelz FHD", "4")))
    }

    @Test fun differentChannelsDoNotMatch() {
        assertEquals(emptyList<String>(), backups(ch("ESPN", "1"), ch("ESPN 2", "2"), ch("ESPN+", "3"), ch("ESPN News", "4")))
        assertEquals(emptyList<String>(), backups(ch("Disney Channel East", "1"), ch("Disney Channel West", "2")))
        assertEquals(emptyList<String>(), backups(ch("ABC (KABC) Los Angeles CA", "1"), ch("ABC (KXTV) Sacramento CA", "2")))
    }

    @Test fun aRenamedWestFeedOnlyTakesWestBackups() {
        val failed = ch("MOV: HBO WEST", "1")
        val shown = mapOf("1" to "HBO", "2" to "HBO")
        val others = listOf(ch("MOV: HBO", "2"), ch("HBO West HD", "3", playlist = "b"), ch("HBO", "4", playlist = "b"))
        assertEquals(listOf("3"), BackupStreams.candidates(listOf(failed) + others, failed) { shown[it.streamUrl] ?: it.name }.map { it.streamUrl })
    }

    @Test fun anotherCountrysFeedIsNotABackup() {
        val failed = ch("History", "1")
        assertEquals(emptyList<String>(), backups(failed, ch("UK: History", "2"), ch("History", "3", group = "UK | Factual")))
        assertEquals(listOf("5"), backups(ch("UK: History", "4"), ch("History HD", "5", group = "UK | Factual").copy(name = "UK | History HD")))
    }

    @Test fun aSharedGuideIdOrEventNumberIsNotTheSameChannel() {
        val racing = ch("00: RACING", "1", id = "shared.us")
        assertEquals(emptyList<String>(), backups(racing, ch("24/7 24 (L)", "2", id = "shared.us"), ch("01: RACING", "3")))
        assertEquals(listOf("4"), backups(racing, ch("00: RACING HD", "4", playlist = "b")))
    }
}
