package com.example.livetv.xtream

import com.example.livetv.model.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Client for the Xtream Codes API — the public, de-facto REST interface most IPTV
 * providers expose. You give it a server, username and password; it returns the
 * same [Channel] domain objects the M3U path produces, so the rest of the app
 * doesn't care which source was used.
 *
 * All endpoints live under player_api.php, e.g.:
 *   http://host:port/player_api.php?username=U&password=P&action=get_live_streams
 *
 * Live stream URL template:
 *   http://host:port/live/U/P/<stream_id>.m3u8
 * EPG (XMLTV) for the whole account:
 *   http://host:port/xmltv.php?username=U&password=P
 */
class XtreamClient(
    host: String,                      // e.g. "http://example.com:8080" (scheme optional)
    private val username: String,
    private val password: String,
    client: OkHttpClient = OkHttpClient()
) {
    private val host: String = normalizeHost(host)

    // Many panels reject OkHttp's default UA; big channel lists need longer timeouts.
    private val client: OkHttpClient = client.newBuilder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(15, java.util.concurrent.TimeUnit.MINUTES)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20").build())
        }
        .build()

    companion object {
        /** Accepts "host:port", "http://host:port/", or a pasted full player_api.php/get.php URL. */
        fun normalizeHost(raw: String): String {
            var h = raw.trim()
            if (!h.contains("://")) h = "http://$h"
            val u = h.toHttpUrl()
            val port = if (u.port == HttpUrl.defaultPort(u.scheme)) "" else ":${u.port}"
            return "${u.scheme}://${u.host}$port"
        }
    }

    private fun apiUrl(action: String, extra: Map<String, String> = emptyMap()): String {
        val b = "$host/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", username)
            .addQueryParameter("password", password)
            .addQueryParameter("action", action)
        extra.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build().toString()
    }

    private fun getJson(url: String): String {
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            require(resp.isSuccessful) { "Xtream request failed: HTTP ${resp.code}" }
            return try {
                com.example.livetv.playback.BoundedBody.text(resp.body, com.example.livetv.playback.BoundedBody.LIST_MAX)
            } catch (e: OutOfMemoryError) {
                throw java.io.IOException("The reply is too large")
            }
        }
    }

    /** Verifies credentials; returns the account/server info block. */
    suspend fun authenticate(): JSONObject = withContext(Dispatchers.IO) {
        // Calling player_api.php with no action returns user_info + server_info.
        val url = "$host/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", username)
            .addQueryParameter("password", password)
            .build().toString()
        val body = getJson(url)
        val obj = try { JSONObject(body) } catch (e: Exception) {
            throw IllegalStateException("The server did not return Xtream data. Check the address and port.")
        }
        val auth = obj.optJSONObject("user_info")?.optInt("auth", 0) ?: 0
        require(auth == 1) { "Xtream login rejected (auth=$auth)" }
        obj
    }

    /** Maps the live-TV category names so we can fill Channel.group. */
    private suspend fun liveCategories(): Map<String, String> = withContext(Dispatchers.IO) {
        val arr = JSONArray(getJson(apiUrl("get_live_categories")))
        buildMap {
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                put(c.optString("category_id"), c.optString("category_name").take(100))
            }
        }
    }

    /** Fetches all live streams and returns them as domain [Channel]s. */
    suspend fun liveChannels(): List<Channel> = withContext(Dispatchers.IO) {
        val categories = liveCategories()
        val seen = HashSet<String>()
        val out = ArrayList<Channel>()

        fun addAll(arr: JSONArray, fallbackCategory: String?) {
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                val streamId = s.optString("stream_id")
                if (!seen.add(streamId)) continue
                val catId = s.optString("category_id").ifBlank { fallbackCategory.orEmpty() }
                out.add(
                    Channel(
                        tvgId = s.optString("epg_channel_id").takeIf { it.isNotBlank() }?.take(200),
                        name = s.optString("name", "Channel $streamId").take(200),
                        logoUrl = s.optString("stream_icon").takeIf { it.isNotBlank() }?.take(2000),
                        group = categories[catId] ?: "Uncategorized",
                        streamUrl = "$host/live/$username/$password/$streamId.m3u8"
                    )
                )
            }
        }

        addAll(JSONArray(getJson(apiUrl("get_live_streams"))), null)

        // Some panels leave certain categories (e.g. adult/XXX) out of the all-streams
        // call. Ask for every category that came back empty individually.
        val covered = out.mapTo(HashSet()) { it.group }
        categories.filterValues { it !in covered }.keys.forEach { catId ->
            runCatching {
                addAll(JSONArray(getJson(apiUrl("get_live_streams", mapOf("category_id" to catId)))), catId)
            }
        }
        out
    }

    /** Channels the provider keeps past programs for: stream number to days kept. */
    suspend fun archiveDays(): Map<String, Int> = withContext(Dispatchers.IO) {
        val all = JSONArray(getJson(apiUrl("get_live_streams")))
        val out = HashMap<String, Int>()
        for (i in 0 until all.length()) {
            val s = all.getJSONObject(i)
            val days = s.optString("tv_archive_duration").toIntOrNull() ?: 0
            if (s.optString("tv_archive") == "1" && days > 0) {
                out[s.optString("stream_id")] = days
            }
        }
        out
    }

    /** A channel's listings including past ones (titles arrive Base64-coded). */
    suspend fun pastListings(streamId: String): List<com.example.livetv.data.Catchup.Past> = withContext(Dispatchers.IO) {
        val list = JSONObject(getJson(apiUrl("get_simple_data_table", mapOf("stream_id" to streamId))))
            .optJSONArray("epg_listings") ?: JSONArray()
        (0 until list.length()).mapNotNull { i ->
            val o = list.getJSONObject(i)
            val start = o.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val stop = o.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            val title = o.optString("title")
            val plain = runCatching { String(android.util.Base64.decode(title, android.util.Base64.DEFAULT)) }.getOrDefault(title)
            com.example.livetv.data.Catchup.Past(plain, start * 1000, stop * 1000)
        }
    }

    /** The XMLTV EPG URL for this account — feed it to the existing XmltvParser. */
    fun epgUrl(): String = "$host/xmltv.php".toHttpUrl().newBuilder()
        .addQueryParameter("username", username)
        .addQueryParameter("password", password)
        .build().toString()

    // ---------------------------------------------------------------- on demand (movies + series)

    data class Category(val id: String, val name: String)

    /** A movie or a series entry in a category list. */
    data class VodItem(
        val id: String,
        val name: String,
        val poster: String?,
        val extension: String,
        val rating: String?,
        val year: String?,
        val plot: String?
    )

    data class Episode(
        val id: String,
        val title: String,
        val season: Int,
        val number: Int,
        val extension: String,
        val plot: String?,
        val image: String?,
        val duration: String?
    )

    private fun categories(action: String): List<Category> {
        val arr = JSONArray(getJson(apiUrl(action)))
        return (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            Category(c.optString("category_id"), c.optString("category_name"))
        }
    }

    suspend fun movieCategories(): List<Category> = withContext(Dispatchers.IO) { categories("get_vod_categories") }
    suspend fun seriesCategories(): List<Category> = withContext(Dispatchers.IO) { categories("get_series_categories") }

    private fun s(o: JSONObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() && it != "null" } }?.take(2000)

    suspend fun movies(categoryId: String): List<VodItem> = withContext(Dispatchers.IO) {
        val arr = JSONArray(getJson(apiUrl("get_vod_streams", mapOf("category_id" to categoryId))))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            VodItem(
                id = o.optString("stream_id"),
                name = (s(o, "name", "title") ?: "Movie").take(200),
                poster = s(o, "stream_icon", "cover"),
                extension = s(o, "container_extension") ?: "mp4",
                rating = s(o, "rating", "rating_5based"),
                year = s(o, "year", "releaseDate"),
                plot = s(o, "plot")
            )
        }
    }

    suspend fun series(categoryId: String): List<VodItem> = withContext(Dispatchers.IO) {
        val arr = JSONArray(getJson(apiUrl("get_series", mapOf("category_id" to categoryId))))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            VodItem(
                id = o.optString("series_id"),
                name = (s(o, "name", "title") ?: "Series").take(200),
                poster = s(o, "cover", "stream_icon"),
                extension = "mp4",
                rating = s(o, "rating", "rating_5based"),
                year = s(o, "year", "releaseDate", "release_date"),
                plot = s(o, "plot")
            )
        }
    }

    /** All episodes of a series, in season/episode order. */
    suspend fun episodes(seriesId: String): List<Episode> = withContext(Dispatchers.IO) {
        val root = JSONObject(getJson(apiUrl("get_series_info", mapOf("series_id" to seriesId))))
        val eps = root.optJSONObject("episodes") ?: return@withContext emptyList()
        val out = ArrayList<Episode>()
        eps.keys().forEach { seasonKey ->
            val list = eps.optJSONArray(seasonKey) ?: return@forEach
            for (i in 0 until list.length()) {
                val e = list.getJSONObject(i)
                val info = e.optJSONObject("info")
                out += Episode(
                    id = e.optString("id"),
                    title = s(e, "title") ?: "Episode ${i + 1}",
                    season = e.optInt("season", seasonKey.toIntOrNull() ?: 1),
                    number = e.optInt("episode_num", i + 1),
                    extension = s(e, "container_extension") ?: "mp4",
                    plot = info?.let { s(it, "plot") },
                    image = info?.let { s(it, "movie_image", "cover_big") },
                    duration = info?.let { s(it, "duration") }
                )
            }
        }
        out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    fun movieUrl(item: VodItem) = "$host/movie/$username/$password/${item.id}.${item.extension}"
    fun episodeUrl(ep: Episode) = "$host/series/$username/$password/${ep.id}.${ep.extension}"
}
