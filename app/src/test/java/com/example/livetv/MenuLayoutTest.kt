package com.example.livetv

import com.example.livetv.data.MenuArea.FIRST
import com.example.livetv.data.MenuArea.MAIN
import com.example.livetv.data.MenuArea.SECOND
import com.example.livetv.data.MenuLayout
import com.example.livetv.data.MenuLayout.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MenuLayoutTest {
    private val start = MenuLayout.default

    @Test fun theStartingLayoutIsTheOneTheAppAlwaysHad() {
        assertEquals(listOf("sloth", "mute", "guide", "recents", "clear"), start.first)
        assertEquals(listOf("settings", "record", "favorite", "pip", "multiview", "captions", "channel_options",
            "resolution", "display", "audio"), start.second)
        assertEquals(listOf("sloth", "tv", "movies", "shows", "recordings", "settings"), start.main)
    }

    @Test fun movesAButtonBetweenTheBottomMenus() {
        val moved = start.move("favorite", FIRST, Place.AFTER, "guide")!!
        assertEquals(listOf("sloth", "mute", "guide", "favorite", "recents", "clear"), moved.first)
        assertEquals(false, "favorite" in moved.second)
        assertEquals("favorite", start.move("favorite", SECOND, Place.START)!!.second.first())
        assertEquals("recordings", start.move("recordings", MAIN, Place.START)!!.main.first())
    }

    @Test fun aButtonSentToTheFirstMenuSitsBeforeTheRecentChannels() {
        assertEquals(listOf("sloth", "mute", "guide", "favorite", "recents", "clear"), start.send("favorite", FIRST)!!.first)
        assertEquals("mute", start.send("mute", SECOND)!!.second.last())
    }

    @Test fun refusesWhatWouldBreakAMenu() {
        assertNull(start.move("recents", SECOND, Place.END))            // stays on the first menu
        assertNull(start.move("movies", FIRST, Place.END))              // main menu buttons stay there
        assertNull(start.move("favorite", FIRST, Place.BEFORE, "audio")) // the other button is not in that menu
        assertNull(start.setHidden(SECOND, "settings", true))
        assertNull(start.setHidden(FIRST, "sloth", true))
        assertNull(start.setHidden(MAIN, "tv", true))
        var layout = start
        for (id in start.second.dropLast(1)) layout = layout.move(id, FIRST, Place.END)!!
        assertNull(layout.move("audio", FIRST, Place.END))               // the second menu keeps one button
        assertNull(layout.setHidden(SECOND, "audio", true))
    }

    @Test fun hidesShowsAndShifts() {
        val hidden = start.setHidden(SECOND, "pip", true)!!
        assertEquals(false, "pip" in hidden.visible(SECOND))
        assertEquals(listOf("pip"), hidden.hidden(SECOND))
        // one step goes past a hidden button, not into it
        assertEquals(listOf("settings", "record", "multiview", "favorite"),
            hidden.shift("favorite", SECOND, +1).visible(SECOND).take(4))
        assertEquals(start, start.shift("settings", SECOND, -1))
        assertNotNull(hidden.move("pip", FIRST, Place.END)!!.visible(FIRST).firstOrNull { it == "pip" })  // moving shows it
    }

    @Test fun savesAndRepairs() {
        val mine = start.move("favorite", FIRST, Place.START)!!.setHidden(MAIN, "movies", true)!!
        assertEquals(mine, MenuLayout.parse(mine.encode()))
        assertEquals(start, MenuLayout.parse(""))
        assertEquals(start, MenuLayout.parse("nonsense"))
        val odd = MenuLayout.parse("first=favorite,favorite,bogus;second=favorite,recents,record;main=settings;hidden=sloth")
        assertEquals(1, (odd.first + odd.second).count { it == "favorite" })
        assertEquals(true, "recents" in odd.first)
        assertEquals(start.main.toSet(), odd.main.toSet())
        assertEquals(emptySet<String>(), odd.hiddenBottom)
    }

    @Test fun understandsTheNamesPeopleUse() {
        assertEquals("favorite", MenuLayout.find("the Favorites button", false)?.id)
        assertEquals("captions", MenuLayout.find("CC", false)?.id)
        assertEquals("tv", MenuLayout.find("TV guide", true)?.id)
        assertEquals("guide", MenuLayout.find("TV guide", false)?.id)
        assertNull(MenuLayout.find("log out", true))
    }
}
