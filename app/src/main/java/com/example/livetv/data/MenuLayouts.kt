package com.example.livetv.data

import android.content.Context
import com.example.livetv.settings.SettingsStore

/** The saved [MenuLayout]. Kept with the settings, so a data backup includes it. */
object MenuLayouts {
    private const val KEY = "layout_menus"

    fun load(context: Context): MenuLayout = MenuLayout.parse(SettingsStore(context).getString(KEY, ""))

    fun save(context: Context, layout: MenuLayout) =
        SettingsStore(context).setString(KEY, if (layout == MenuLayout.default) "" else layout.encode())

    fun reset(context: Context) = save(context, MenuLayout.default)
}
