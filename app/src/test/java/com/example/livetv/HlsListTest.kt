package com.example.livetv

import com.example.livetv.playback.HlsList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsListTest {

    private val live = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:41
        #EXTINF:10.0,
        a.ts?token=1
        #EXT-X-DISCONTINUITY
        #EXTINF:9.5,
        /hls/b.ts
    """.trimIndent()

    @Test fun readsPiecesAndNumbers() {
        val l = HlsList.parse(live)
        assertTrue(l.supported)
        assertFalse(l.ended)
        assertEquals(10, l.target)
        assertEquals(listOf(41L, 42L), l.pieces.map { it.sequence })
        assertEquals("a.ts?token=1", l.pieces[0].uri)
        assertTrue(l.pieces[1].discontinuity)
        assertEquals(9.5, l.pieces[1].seconds, 0.001)
    }

    @Test fun encryptedStreamsAreNotHandled() =
        assertFalse(HlsList.parse("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:6,\na.ts").supported)

    @Test fun noticesCaptionsOfTheirOwn() {
        val head = "#EXTM3U\n#EXT-X-MEDIA:TYPE="
        val tail = "\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8"
        assertTrue(HlsList.separateCaptions(head + "SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",URI=\"s.m3u8\"" + tail))
        // captions inside the picture survive rewind
        assertFalse(HlsList.separateCaptions(head + "CLOSED-CAPTIONS,GROUP-ID=\"c\",INSTREAM-ID=\"CC1\"" + tail))
        assertFalse(HlsList.separateCaptions("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8"))
    }

    @Test fun takesTheBestVariant() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=5000000\nhigh.m3u8"
        assertEquals("high.m3u8", HlsList.bestVariant(master))
        assertNull(HlsList.bestVariant(live))
    }

    @Test fun writesAPlaylistThatReadsBack() {
        val saved = listOf(HlsList.Saved(7, 10.0, false), HlsList.Saved(8, 10.4, true))
        val text = HlsList.write(10, saved, 2, 22.0) { "x://piece/$it.ts" }
        assertTrue("#EXT-X-DISCONTINUITY-SEQUENCE:2" in text)
        assertTrue("HOLD-BACK=22.000" in text)
        assertFalse("#EXT-X-ENDLIST" in text)
        val back = HlsList.parse(text)
        assertEquals(11, back.target)
        assertEquals(listOf(7L, 8L), back.pieces.map { it.sequence })
        assertEquals("x://piece/8.ts", back.pieces[1].uri)
    }
}
