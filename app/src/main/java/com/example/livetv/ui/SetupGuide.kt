package com.example.livetv.ui

import android.content.Context
import com.example.livetv.settings.SettingsStore

/**
 * Remembers that the setup page is owed after a first sign-in. The page itself is part of
 * [SettingsActivity], so it looks and works like every other menu.
 */
object SetupGuide {
    private const val PENDING = "setup_pending"

    fun offerNext(context: Context) = SettingsStore(context).setBool(PENDING, true)

    /** True once after [offerNext]. */
    fun takePending(context: Context): Boolean {
        val store = SettingsStore(context)
        if (!store.getBool(PENDING, false)) return false
        store.setBool(PENDING, false)
        return true
    }
}
