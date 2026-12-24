package com.example.livetv.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Recently watched channels (newest first) for the OK quick bar's History and recent tiles. */
class RecentChannelsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("recent_channels", Context.MODE_PRIVATE)

    data class Recent(val url: String, val title: String, val userAgent: String?, val watchedAt: Long)

    fun all(): List<Recent> {
        val arr = runCatching { JSONArray(com.example.livetv.data.UrlVault.open(prefs.getString(KEY, "[]") ?: "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Recent(o.getString("url"), o.optString("title"), o.optString("ua").ifBlank { null }, o.optLong("at"))
        }.filter { !it.url.startsWith("file:") }      // recordings are not channels
    }

    fun add(url: String, title: String?, userAgent: String?) {
        val list = all().filter { it.url != url }.toMutableList()
        list.add(0, Recent(url, title ?: url, userAgent, System.currentTimeMillis()))
        save(list.take(MAX))
    }

    fun clear() = prefs.edit().remove(KEY).apply()

    /** Drops the channels whose address [gone] says belongs to a deleted playlist. */
    fun removeWhere(gone: (String) -> Boolean) {
        val all = all()
        val kept = all.filter { !gone(it.url) }
        if (kept.size != all.size) save(kept)
    }

    private fun save(list: List<Recent>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("url", it.url).put("title", it.title).put("ua", it.userAgent ?: "").put("at", it.watchedAt))
        }
        prefs.edit().putString(KEY, com.example.livetv.data.UrlVault.seal(arr.toString())).apply()
    }

    private companion object {
        const val KEY = "list"
        const val MAX = 12
    }
}
