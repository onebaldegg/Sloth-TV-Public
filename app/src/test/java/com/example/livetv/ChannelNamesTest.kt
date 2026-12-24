package com.example.livetv

import com.example.livetv.data.ChannelNames
import com.example.livetv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelNamesTest {
    private fun channel(url: String, name: String) =
        Channel(tvgId = null, name = name, logoUrl = null, group = null, streamUrl = url)

    private val all = listOf(channel("a", "Open Reel"), channel("b", "News"), channel("c", "News"))

    @Test fun findsTheCurrentName() {
        val names = ChannelNames(all) { if (it.streamUrl == "a") "Indie Reel" else it.name }
        assertEquals("Indie Reel", names.current("a", "Open Reel"))
        assertEquals("Indie Reel", names.current("a", "An earlier name"))
        assertEquals("Indie Reel", names.current(null, "Open Reel"))       // older recordings have no address
        assertEquals("News", names.current(null, "News"))
    }

    @Test fun keepsTheSavedNameWhenItCannotTell() {
        assertEquals("Gone", ChannelNames(all) { it.name }.current("z", "Gone"))
        val split = ChannelNames(all) { if (it.streamUrl == "b") "News 2" else it.name }
        assertEquals("News", split.current(null, "News"))
    }
}
