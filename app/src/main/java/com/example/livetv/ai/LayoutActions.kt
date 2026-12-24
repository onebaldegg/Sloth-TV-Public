package com.example.livetv.ai

import android.content.Context
import com.example.livetv.data.MenuArea
import com.example.livetv.data.MenuButton
import com.example.livetv.data.MenuLayout
import com.example.livetv.data.MenuLayouts
import org.json.JSONArray
import org.json.JSONObject

/**
 * SLOTH arranging menu buttons: order, which bottom menu, shown or hidden. Nothing else about a button can be changed,
 * and as everywhere a request only becomes a [Personalize.Change] that waits for the user's yes.
 */
class LayoutActions(private val context: Context, private val pending: MutableList<Personalize.Change>) {

    private fun fail(message: String) = JSONObject().put("error", message)
    private fun waiting() = JSONObject().put("status", "Shown to the user to confirm. Not changed yet.")

    fun list(): JSONObject {
        val layout = MenuLayouts.load(context)
        return JSONObject().also { out ->
            for (area in MenuArea.values()) out.put(area.name.lowercase() + "_menu", JSONObject()
                .put("shown_in_order", JSONArray(layout.visible(area).map { MenuLayout.button(it, area)!!.label }))
                .put("hidden", JSONArray(layout.hidden(area).map { MenuLayout.button(it, area)!!.label })))
        }.put("rules", "Bottom menu buttons can move between the first and second bottom menus, except Recent channels " +
            "and Clear. Main menu buttons stay in the main menu. SLOTH, Settings and the main menu's TV guide cannot " +
            "be hidden. Log out never moves.")
    }

    private fun area(said: String): MenuArea? = when (said.trim().lowercase()) {
        "first" -> MenuArea.FIRST
        "second" -> MenuArea.SECOND
        "main" -> MenuArea.MAIN
        else -> null
    }

    /** The button meant, and the menu it is in now. [menu] is where the user wants it, or blank. */
    private fun locate(name: String, menu: String): Pair<MenuButton, MenuArea>? {
        val said = area(menu)
        val bottom = MenuLayout.find(name, inMain = false)
        val main = MenuLayout.find(name, inMain = true)
        val useMain = when {
            said == MenuArea.MAIN -> true
            said != null -> false
            bottom != null && main != null -> return null          // SLOTH, Settings, TV guide: in both
            else -> main != null
        }
        val button = (if (useMain) main else bottom) ?: return null
        val now = if (useMain) MenuArea.MAIN else MenuLayouts.load(context).bottomAreaOf(button.id) ?: return null
        return button to now
    }

    private fun unknown(name: String, menu: String) = fail(
        if (menu.isBlank() && MenuLayout.find(name, true) != null && MenuLayout.find(name, false) != null)
            "That button is both in the main menu and a bottom menu. Ask which, then set menu."
        else "No such button there. Use list_menu_buttons."
    )

    /** Applies [change] to the layout as it is when the user approves, so several approved changes add up. */
    private fun ask(description: String, change: (MenuLayout) -> MenuLayout?): JSONObject {
        val layout = MenuLayouts.load(context)
        val after = change(layout) ?: return fail("That is not allowed: see the rules in list_menu_buttons.")
        if (after == layout) return JSONObject().put("status", "It is already like that.")
        pending += Personalize.Change(description) { c ->
            val before = MenuLayouts.load(c)
            change(before)?.let { MenuLayouts.save(c, it) }
            val undo: () -> Unit = { MenuLayouts.save(c, before) }
            undo
        }
        return waiting()
    }

    fun move(name: String, menu: String, position: String, other: String): JSONObject {
        val (button, now) = locate(name, menu) ?: return unknown(name, menu)
        val target = area(menu) ?: now
        if (position.isBlank() && target != now) {
            return ask("Move the ${button.label} button to the ${target.label}") { it.send(button.id, target) }
        }
        val place = when (position.trim().lowercase()) {
            "first", "start", "left", "top" -> MenuLayout.Place.START
            "before" -> MenuLayout.Place.BEFORE
            "after" -> MenuLayout.Place.AFTER
            "", "last", "end", "right", "bottom" -> MenuLayout.Place.END
            else -> return fail("position is first, last, before or after.")
        }
        val beside = if (place == MenuLayout.Place.BEFORE || place == MenuLayout.Place.AFTER)
            MenuLayout.find(other, target == MenuArea.MAIN) ?: return fail("Say which button it goes next to (other).")
        else null
        val where = when (place) {
            MenuLayout.Place.START -> "first in the ${target.label}"
            MenuLayout.Place.END -> "last in the ${target.label}"
            MenuLayout.Place.BEFORE -> "before ${beside!!.label} in the ${target.label}"
            MenuLayout.Place.AFTER -> "after ${beside!!.label} in the ${target.label}"
        }
        return ask("Move the ${button.label} button: $where") { it.move(button.id, target, place, beside?.id) }
    }

    fun setVisible(name: String, menu: String, visible: Boolean): JSONObject {
        val (button, now) = locate(name, menu) ?: return unknown(name, menu)
        if (!visible && !button.hideable) return fail("${button.label} can be moved but not hidden.")
        return ask((if (visible) "Show" else "Hide") + " the ${button.label} button in the ${now.label}") {
            it.setHidden(now, button.id, !visible)
        }
    }

    fun reset(): JSONObject = ask("Put all menu buttons back where they started") { MenuLayout.default }
}
