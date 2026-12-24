package com.example.livetv.playback

import android.content.Context

/**
 * Remembers the last channel the user watched, so the app opens straight into it
 * next time (like a TV turning back on to its last channel). Plain on-device
 * SharedPreferences — this isn't secret, just a convenience, and it survives
 * restarts and reboots.
 */
class LastChannelStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("last_channel", Context.MODE_PRIVATE)

    data class Last(val url: String, val title: String?, val userAgent: String?)

    fun save(url: String, title: String?, userAgent: String?) {
        prefs.edit()
            .putString(KEY_URL, com.example.livetv.data.UrlVault.seal(url))
            .putString(KEY_TITLE, title)
            .putString(KEY_UA, userAgent)
            .apply()
    }

    fun load(): Last? {
        val url = com.example.livetv.data.UrlVault.openOrNull(prefs.getString(KEY_URL, null)) ?: return null
        return Last(url, prefs.getString(KEY_TITLE, null), prefs.getString(KEY_UA, null))
    }

    fun clear() = prefs.edit().clear().apply()

    companion object {
        private const val KEY_URL = "url"
        private const val KEY_TITLE = "title"
        private const val KEY_UA = "ua"
    }
}
