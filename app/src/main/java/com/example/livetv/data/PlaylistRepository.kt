package com.example.livetv.data

import com.example.livetv.epg.XmltvParser
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import com.example.livetv.playlist.M3UParser
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.zip.GZIPInputStream

/**
 * Loads a guide from either source — an M3U playlist or an Xtream Codes account —
 * and merges in the XMLTV EPG. Both paths produce the same [Guide].
 */
class PlaylistRepository(
    private val client: OkHttpClient = OkHttpClient()
) {

    companion object {
        /** Where a redirect from an http address to an https one leads; null for every other reply. */
        fun secureRedirect(code: Int, from: okhttp3.HttpUrl, location: String?): okhttp3.HttpUrl? {
            if (code !in setOf(301, 302, 303, 307, 308) || from.isHttps || location == null) return null
            return from.resolve(location)?.takeIf { it.isHttps }
        }
    }

    data class Guide(
        val channels: List<Channel>,
        val epg: Map<String, List<Program>>
    ) {
        fun nowPlaying(channel: Channel, now: Long = System.currentTimeMillis()): Program? {
            val id = channel.tvgId ?: return null
            return epg[id]?.firstOrNull { it.isLiveAt(now) }
        }

        /** Worked out once: with thousands of channels it is too slow to repeat on every use. */
        val groups: List<String> by lazy { channels.mapNotNull { it.group }.distinct().sorted() }

        /** Group names in the order chosen in Settings > Appearance > Groups sorting. */
        fun groupsFor(context: android.content.Context): List<String> =
            if (com.example.livetv.settings.SettingsStore(context).getString("app_groups_sorting", "name") == "playlist")
                channels.mapNotNull { it.group }.distinct()
            else groups
    }

    /** M3U source. */
    suspend fun loadM3u(playlistUrl: String, epgUrl: String?): Guide = withContext(Dispatchers.IO) {
        val channels = M3UParser.parse(fetchText(playlistUrl))
        Guide(channels, fetchEpg(epgUrl, channels))
    }

    /** Xtream Codes source: fetch live channels + the account's XMLTV EPG. */
    suspend fun loadXtream(host: String, user: String, pass: String, onInfo: ((org.json.JSONObject) -> Unit)? = null): Guide =
        withContext(Dispatchers.IO) {
            val xtream = XtreamClient(host, user, pass, client)
            onInfo?.invoke(xtream.authenticate())
            val channels = xtream.liveChannels()
            Guide(channels, fetchEpg(xtream.epgUrl(), channels))
        }

    /**
     * Downloads the XMLTV guide and keeps up to two weeks of it (from a little before "an hour ago"),
     * for the channels in this playlist only. How far ahead it actually goes is up to the provider's file.
     */
    /** True when the last guide download failed (no answer, an error reply, or a file that would not read). */
    @Volatile var epgFailed = false

    fun fetchEpg(
        epgUrl: String?, channels: List<Channel>,
        alsoWant: ((Map<String, List<String>>) -> Set<String>)? = null
    ): Map<String, List<Program>> {
        if (epgUrl.isNullOrBlank()) return emptyMap()
        val now = System.currentTimeMillis()
        val wanted = channels.mapNotNull { it.tvgId }.toSet()
        // Two weeks of XMLTV is a big file: allow a long read.
        val epgClient = client.newBuilder().readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(20, java.util.concurrent.TimeUnit.MINUTES).followSslRedirects(false).build()
        return try {
            openGuide(epgClient, epgUrl).use { resp ->
                if (!resp.isSuccessful) {
                    // Never the address: it carries the login. A redirect is described by its two schemes only.
                    val to = resp.header("Location")?.let { resp.request.url.resolve(it) }
                    logFailure("HTTP ${resp.code}" + if (to != null) " redirect ${resp.request.url.scheme} to ${to.scheme}" else "")
                    epgFailed = true; return emptyMap()
                }
                val body = resp.body ?: return emptyMap()
                // Many EPG endpoints serve .xml.gz — transparently un-gzip those.
                val stream = if (epgUrl.endsWith(".gz", true))
                    GZIPInputStream(body.byteStream())
                else body.byteStream()
                com.example.livetv.playback.BoundedBody.capped(stream, com.example.livetv.playback.BoundedBody.EPG_MAX).use {
                    XmltvParser().parse(
                        it, wantedChannels = wanted,
                        fromMillis = now - com.example.livetv.epg.EpgWindow.PAST_MS - 2 * 60L * 60L * 1000L,
                        toMillis = now + com.example.livetv.epg.EpgWindow.FUTURE_MS,
                        alsoWant = alsoWant
                    )
                }
            }
        } catch (e: Exception) {
            logFailure(e.javaClass.simpleName + if (e.message == "The reply is too large") " (too large)" else "")
            epgFailed = true
            emptyMap()
        } catch (e: OutOfMemoryError) {
            logFailure("out of memory")
            epgFailed = true                     // a guide file too big to hold: the saved guide is kept
            emptyMap()
        }
    }

    private fun logFailure(why: String) { android.util.Log.w("SlothEPG", "guide download failed: $why") }

    /**
     * Opens a guide address. The client refuses redirects that change between http and https; the step up to https
     * is safe and some providers use it, so that one is followed here. The step down to http stays refused.
     */
    private fun openGuide(client: OkHttpClient, url: String): okhttp3.Response {
        var resp = client.newCall(Request.Builder().url(url).build()).execute()
        repeat(5) {
            val next = secureRedirect(resp.code, resp.request.url, resp.header("Location")) ?: return resp
            resp.close()
            resp = client.newCall(Request.Builder().url(next).build()).execute()
        }
        return resp
    }

    private val listClient by lazy { client.newBuilder().callTimeout(15, java.util.concurrent.TimeUnit.MINUTES).build() }

    private fun fetchText(url: String): String {
        listClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            require(resp.isSuccessful) { "Playlist request failed: HTTP ${resp.code}" }
            return try {
                com.example.livetv.playback.BoundedBody.text(resp.body, com.example.livetv.playback.BoundedBody.LIST_MAX)
            } catch (e: OutOfMemoryError) {
                throw java.io.IOException("The reply is too large")
            }
        }
    }
}
