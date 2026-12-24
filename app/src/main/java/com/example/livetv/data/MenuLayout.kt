package com.example.livetv.data

/** The three menus whose buttons can be arranged. */
enum class MenuArea(val label: String) { FIRST("first bottom menu"), SECOND("second bottom menu"), MAIN("main menu") }

/**
 * A button that can be arranged. [hideable] false: it can be moved but never hidden, so nobody gets stuck.
 * [changesMenu] false: it stays in its own menu.
 */
class MenuButton(
    val id: String, val label: String, val home: MenuArea,
    val hideable: Boolean = true, val changesMenu: Boolean = true,
    val otherNames: List<String> = emptyList()
)

/**
 * Where the buttons of the main menu and the two bottom menus go. The bottom menus can swap buttons; the main menu is
 * its own set (Log out is not part of it and never moves). Only order and visibility: what a button does is fixed.
 */
data class MenuLayout(
    val first: List<String>, val second: List<String>, val main: List<String>,
    val hiddenBottom: Set<String>, val hiddenMain: Set<String>
) {
    fun all(area: MenuArea): List<String> = when (area) {
        MenuArea.FIRST -> first
        MenuArea.SECOND -> second
        MenuArea.MAIN -> main
    }

    fun isHidden(area: MenuArea, id: String) = id in (if (area == MenuArea.MAIN) hiddenMain else hiddenBottom)

    fun visible(area: MenuArea): List<String> = all(area).filterNot { isHidden(area, it) }

    fun hidden(area: MenuArea): List<String> = all(area).filter { isHidden(area, it) }

    /** The bottom menu [id] is in now. */
    fun bottomAreaOf(id: String): MenuArea? =
        if (id in first) MenuArea.FIRST else if (id in second) MenuArea.SECOND else null

    private fun with(area: MenuArea, list: List<String>) = when (area) {
        MenuArea.FIRST -> copy(first = list)
        MenuArea.SECOND -> copy(second = list)
        MenuArea.MAIN -> copy(main = list)
    }

    /** Each bottom menu keeps at least one button, or there would be nothing to hold the highlight. */
    private fun usable() = visible(MenuArea.FIRST).isNotEmpty() && visible(MenuArea.SECOND).isNotEmpty()

    enum class Place { START, END, BEFORE, AFTER }

    /** Puts [id] into [target] (showing it, if it was hidden). Null if that is not allowed. */
    fun move(id: String, target: MenuArea, place: Place, other: String? = null): MenuLayout? {
        val button = button(id, target) ?: return null
        val from = if (target == MenuArea.MAIN) MenuArea.MAIN else bottomAreaOf(id) ?: return null
        if (from != target && !button.changesMenu) return null
        if ((place == Place.BEFORE || place == Place.AFTER) && (other == null || other == id || other !in all(target))) return null
        var next = with(from, all(from) - id)
        val list = next.all(target).toMutableList()
        val at = when (place) {
            Place.START -> 0
            Place.END -> list.size
            Place.BEFORE -> list.indexOf(other)
            Place.AFTER -> list.indexOf(other) + 1
        }
        list.add(at, id)
        next = next.with(target, list)
        next = if (target == MenuArea.MAIN) next.copy(hiddenMain = next.hiddenMain - id)
        else next.copy(hiddenBottom = next.hiddenBottom - id)
        return next.takeIf { it.usable() }
    }

    /**
     * To the other bottom menu, where a button is easy to reach: on the first menu that is just before the recent
     * channels (which can make the row long), otherwise at the end.
     */
    fun send(id: String, target: MenuArea): MenuLayout? =
        if (target == MenuArea.FIRST && id !in first && "recents" in first) move(id, target, Place.BEFORE, "recents")
        else move(id, target, Place.END)

    /** One step towards the start (-1) or the end (+1) among the buttons that show. Unchanged at either end. */
    fun shift(id: String, area: MenuArea, step: Int): MenuLayout {
        val shown = visible(area)
        val i = shown.indexOf(id)
        val neighbour = shown.getOrNull(i + step)
        if (i < 0 || neighbour == null) return this
        val list = all(area).toMutableList()
        list.remove(id)
        list.add(list.indexOf(neighbour) + (if (step > 0) 1 else 0), id)
        return with(area, list)
    }

    /** Null if the button may not be hidden. */
    fun setHidden(area: MenuArea, id: String, hide: Boolean): MenuLayout? {
        val button = button(id, area) ?: return null
        if (hide && !button.hideable) return null
        val next = if (area == MenuArea.MAIN) copy(hiddenMain = if (hide) hiddenMain + id else hiddenMain - id)
        else copy(hiddenBottom = if (hide) hiddenBottom + id else hiddenBottom - id)
        return next.takeIf { it.usable() }
    }

    fun encode(): String = "first=${first.joinToString(",")};second=${second.joinToString(",")};" +
        "main=${main.joinToString(",")};hidden=${hiddenBottom.joinToString(",")};hiddenMain=${hiddenMain.joinToString(",")}"

    companion object {
        val bottomButtons = listOf(
            MenuButton("sloth", "SLOTH", MenuArea.FIRST, hideable = false),
            MenuButton("mute", "Mute", MenuArea.FIRST, otherNames = listOf("unmute", "muted", "unmuted", "sound")),
            MenuButton("guide", "TV guide", MenuArea.FIRST, otherNames = listOf("guide")),
            MenuButton("recents", "Recent channels", MenuArea.FIRST, changesMenu = false,
                otherNames = listOf("recent", "recents", "last channels")),
            MenuButton("clear", "Clear", MenuArea.FIRST, changesMenu = false),
            MenuButton("settings", "Settings", MenuArea.SECOND, hideable = false),
            MenuButton("record", "Record", MenuArea.SECOND),
            MenuButton("favorite", "Favorite", MenuArea.SECOND, otherNames = listOf("favorites", "unfavorite", "star")),
            MenuButton("pip", "PiP", MenuArea.SECOND, otherNames = listOf("picture in picture")),
            MenuButton("multiview", "Multiview", MenuArea.SECOND, otherNames = listOf("multi view")),
            MenuButton("captions", "Closed captions", MenuArea.SECOND, otherNames = listOf("captions", "cc", "subtitles")),
            MenuButton("channel_options", "Channel options", MenuArea.SECOND),
            MenuButton("resolution", "Resolution", MenuArea.SECOND, otherNames = listOf("quality")),
            MenuButton("display", "Display mode", MenuArea.SECOND, otherNames = listOf("display", "aspect", "aspect ratio")),
            MenuButton("audio", "Audio", MenuArea.SECOND, otherNames = listOf("audio track"))
        )

        val mainButtons = listOf(
            MenuButton("sloth", "SLOTH", MenuArea.MAIN, hideable = false),
            MenuButton("tv", "TV guide", MenuArea.MAIN, hideable = false, otherNames = listOf("tv", "guide")),
            MenuButton("movies", "Movies", MenuArea.MAIN),
            MenuButton("shows", "TV Shows", MenuArea.MAIN, otherNames = listOf("shows", "series")),
            MenuButton("recordings", "Recordings", MenuArea.MAIN),
            MenuButton("settings", "Settings", MenuArea.MAIN, hideable = false)
        )

        fun buttons(area: MenuArea) = if (area == MenuArea.MAIN) mainButtons else bottomButtons

        fun button(id: String, area: MenuArea) = buttons(area).firstOrNull { it.id == id }

        /** The button a person means by [name] ("Favorites", "the CC icon"), in the main menu or the bottom menus. */
        fun find(name: String, inMain: Boolean): MenuButton? {
            fun plain(s: String) = s.lowercase().replace(Regex("\\b(the|button|icon|tile)\\b"), "").filter { it.isLetterOrDigit() }
            val wanted = plain(name)
            return (if (inMain) mainButtons else bottomButtons).firstOrNull { b ->
                (listOf(b.id, b.label) + b.otherNames).any { plain(it) == wanted }
            }
        }

        val default = MenuLayout(
            bottomButtons.filter { it.home == MenuArea.FIRST }.map { it.id },
            bottomButtons.filter { it.home == MenuArea.SECOND }.map { it.id },
            mainButtons.map { it.id }, emptySet(), emptySet()
        )

        /** Reads a saved layout. Anything odd in it is repaired: every button is somewhere, exactly once. */
        fun parse(text: String?): MenuLayout {
            if (text.isNullOrBlank()) return default
            val parts = text.split(';').associate { p ->
                p.substringBefore('=') to p.substringAfter('=', "").split(',').filter { it.isNotBlank() }
            }
            val bottomIds = bottomButtons.map { it.id }
            val seen = HashSet<String>()
            val first = parts["first"].orEmpty()
                .filter { it in bottomIds && seen.add(it) }.toMutableList()
            val second = parts["second"].orEmpty().filter { id ->
                id in bottomIds && button(id, MenuArea.SECOND)!!.changesMenu && seen.add(id)
            }.toMutableList()
            // a button new to this version, or lost from the file, goes back where it started
            for (b in bottomButtons) if (seen.add(b.id)) (if (b.home == MenuArea.FIRST) first else second).add(b.id)
            val mainIds = mainButtons.map { it.id }
            val main = parts["main"].orEmpty().filter { it in mainIds }.distinct().toMutableList()
            mainIds.filterNot { it in main }.forEach { main.add(it) }
            val layout = MenuLayout(first, second, main,
                parts["hidden"].orEmpty().filter { id -> bottomButtons.any { it.id == id && it.hideable } }.toSet(),
                parts["hiddenMain"].orEmpty().filter { id -> mainButtons.any { it.id == id && it.hideable } }.toSet())
            return if (layout.usable()) layout else default
        }
    }
}
