package com.example.livetv.settings

import android.content.Context

/**
 * On-device storage for every settings value. Scaffolded settings read and write
 * here even before a feature consumes them, so the whole tree is functional as UI.
 */
class SettingsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("sloth_settings", Context.MODE_PRIVATE)

    fun getBool(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    fun setBool(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
    fun toggle(key: String, default: Boolean): Boolean {
        val next = !getBool(key, default)
        setBool(key, next)
        return next
    }

    fun getString(key: String, default: String): String = prefs.getString(key, default) ?: default
    fun setString(key: String, value: String) = prefs.edit().putString(key, value).apply()
}
