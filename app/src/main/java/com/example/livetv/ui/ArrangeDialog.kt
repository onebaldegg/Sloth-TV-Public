package com.example.livetv.ui

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.example.livetv.data.MenuArea
import com.example.livetv.data.MenuLayout
import com.example.livetv.data.MenuLayouts

/** Hold OK on a menu button: move it, send it to the other bottom menu, hide it, or bring a hidden one back. */
object ArrangeDialog {

    /**
     * [startMove] begins moving with the arrow keys; [changed] redraws the menu, with the highlight on the given
     * button if it is still there.
     */
    fun show(
        context: Context, area: MenuArea, id: String, startMove: () -> Unit, changed: (focus: String?) -> Unit,
        closed: () -> Unit = {}
    ) {
        val layout = MenuLayouts.load(context)
        val button = MenuLayout.button(id, area) ?: return
        val options = ArrayList<Pair<String, () -> Unit>>()
        fun apply(next: MenuLayout?, focus: String?) {
            if (next == null) Toast.makeText(context, "That menu needs at least one button", Toast.LENGTH_LONG).show()
            else { MenuLayouts.save(context, next); changed(focus) }
        }
        options += (if (area == MenuArea.MAIN) "Move up or down" else "Move left or right") to startMove
        if (area != MenuArea.MAIN && button.changesMenu) {
            val other = if (area == MenuArea.FIRST) MenuArea.SECOND else MenuArea.FIRST
            options += "Move to the ${other.label}" to {
                apply(layout.send(id, other), null)
            }
        }
        if (button.hideable) options += "Hide this button" to { apply(layout.setHidden(area, id, true), null) }
        val hidden = layout.hidden(area)
        if (hidden.isNotEmpty()) options += "Show a hidden button…" to {
            val names = hidden.map { MenuLayout.button(it, area)!!.label }
            AlertDialog.Builder(context).setTitle("Show which button?")
                .setItems(names.toTypedArray()) { _, i -> apply(layout.setHidden(area, hidden[i], false), hidden[i]) }
                .show()
        }
        AlertDialog.Builder(context).setTitle(button.label)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .setOnDismissListener { closed() }
            .show()
    }
}
