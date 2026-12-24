package com.example.livetv.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import com.example.livetv.model.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Better channel logos from two public collections: iptv-org's channel database and tv-logo/tv-logos (US local
 * stations). Their lists are downloaded (about once a month) and matched on the device, so nothing about your
 * channels is sent anywhere.
 */
object LogoLibrary {

    private const val CHANNELS = "https://iptv-org.github.io/api/channels.json"
    private const val LOGOS = "https://iptv-org.github.io/api/logos.json"
    private const val STATIONS = "https://api.github.com/repos/tv-logo/tv-logos/git/trees/main?recursive=1"
    private const val STATION_ROOT = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/"
    private const val STATION_FOLDER = "countries/united-states/us-local/"
    private const val FILE = "channel_logos_2.tsv"
    private const val FRESH_MS = 30L * 24 * 3600 * 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var table: LogoMatch? = null
    @Volatile private var downloading = false

    /** Channels with local station logos, and missing or stand-in logos replaced where the library has one. */
    fun fill(context: Context, channels: List<Channel>): List<Channel> {
        val app = context.applicationContext
        val file = File(app.filesDir, FILE)
        val match = table ?: read(file).also { if (!it.isEmpty) table = it }
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > FRESH_MS) download(app, file)
        if (match.isEmpty) return channels
        val out = match.apply(channels)
        Log.i("SlothLogos", "${out.indices.count { out[it] !== channels[it] }} channel logos taken from the library, " +
            "${out.count { it.logoUrl.isNullOrBlank() }} still without one")
        return out
    }

    private fun read(file: File): LogoMatch {
        val match = LogoMatch()
        if (!file.exists()) return match
        runCatching {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size == 3) when (parts[0]) {
                    "i" -> match.byId[parts[1]] = parts[2]
                    "n" -> match.byName[parts[1]] = parts[2]
                    "c" -> match.byCall[parts[1]] = parts[2]
                    "s" -> match.byStation[parts[1]] = parts[2]
                }
            }
        }
        return match
    }

    private fun download(app: Context, file: File) {
        if (downloading) return
        downloading = true
        scope.launch {
            try {
                val match = fetch()
                if (match.isEmpty) return@launch
                val part = File(file.path + ".part")
                part.bufferedWriter().use { w ->
                    fun clean(k: String, v: String) = v.startsWith("https://") &&
                        k.none { it == '\t' || it == '\n' || it == '\r' } && v.none { it == '\t' || it == '\n' || it == '\r' }
                    for ((k, v) in match.byId) if (clean(k, v)) w.write("i\t$k\t$v\n")
                    for ((k, v) in match.byName) if (clean(k, v)) w.write("n\t$k\t$v\n")
                    for ((k, v) in match.byCall) if (clean(k, v)) w.write("c\t$k\t$v\n")
                    for ((k, v) in match.byStation) if (clean(k, v)) w.write("s\t$k\t$v\n")
                }
                if (part.renameTo(file)) {
                    table = match
                    Log.i("SlothLogos", "logo list downloaded: ${match.byName.size} names, ${match.byStation.size} station entries")
                    GuideLoader.reapplyDetached(app)
                }
            } catch (e: Exception) {
                Log.w("SlothLogos", "logo list not downloaded: ${e.javaClass.simpleName}")
            } finally {
                downloading = false
            }
        }
    }

    // ---- reading the two public files (several MB each, so they are streamed) ----

    private class Logo(val url: String, val score: Int)

    private fun fetch(): LogoMatch {
        val client = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()
        fun <T> open(url: String, use: (JsonReader) -> T): T =
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                require(response.isSuccessful) { "HTTP ${response.code}" }
                JsonReader(InputStreamReader(com.example.livetv.playback.BoundedBody.capped(response.body!!.byteStream(), 60L * 1024 * 1024), Charsets.UTF_8)).use(use)
            }

        val general = HashMap<String, Logo>()       // channel id -> best logo for the channel as a whole
        val calls = HashMap<String, Logo>()
        open(LOGOS) { r ->
            each(r) { fields ->
                val url = fields["url"] ?: return@each
                val id = fields["channel"] ?: return@each
                // The app cannot draw SVG; only ordinary https pictures are used.
                if (fields["format"] !in setOf("PNG", "JPEG", "WebP") || !url.startsWith("https://") ||
                    url.any { it == '\t' || it == '\n' }) return@each
                val feed = fields["feed"]
                var score = if (fields["in_use"] == "true") 4 else 0
                if (fields["format"] == "PNG") score += 1
                fun keep(map: HashMap<String, Logo>, key: String, s: Int) {
                    if (s > (map[key]?.score ?: -1)) map[key] = Logo(url, s)
                }
                if (feed == null) keep(general, id, score + 2)
                else if (feed in setOf("HD", "SD", "East", "UHD")) keep(general, id, score)
                else if (id.endsWith(".us")) LogoMatch.callSign(feed)?.let { keep(calls, it, score) }
            }
        }

        val match = LogoMatch()
        open(CHANNELS) { r ->
            each(r) { fields ->
                val id = fields["id"] ?: return@each
                val logo = general[id]?.url ?: return@each
                match.byId[id.lowercase()] = logo
                val country = fields["country"] ?: return@each
                val closed = fields["closed"] != null
                val names = listOfNotNull(fields["name"]) + fields["alt_names"].orEmpty().split('\n')
                names.forEachIndexed { i, name ->
                    val key = BackupStreams.key(name)
                    if (key.length >= 2) {
                        // A channel's own name wins over another's alternative name, and open ones over closed.
                        if (i == 0 && !closed) match.byName["$country|$key"] = logo
                        else match.byName.getOrPut("$country|$key") { logo }
                    }
                }
            }
        }
        for ((call, logo) in calls) match.byCall[call] = logo.url

        // US local stations, filed by call sign. Not essential: without it the rest still works.
        runCatching {
            open(STATIONS) { r ->
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "tree") { r.skipValue(); continue }
                    each(r) { fields ->
                        val path = fields["path"] ?: return@each
                        if (!path.startsWith(STATION_FOLDER)) return@each
                        val (call, network) = LogoMatch.stationFile(path) ?: return@each
                        match.byStation.getOrPut(call) { STATION_ROOT + path }
                        match.byStation.getOrPut("$call|$network") { STATION_ROOT + path }
                    }
                }
                r.endObject()
            }
        }.onFailure { Log.w("SlothLogos", "station logos not listed: ${it.javaClass.simpleName}") }
        return match
    }

    /** Calls [item] with the text fields of each object in a top-level array; lists are joined by new lines. */
    private fun each(r: JsonReader, item: (Map<String, String>) -> Unit) {
        r.beginArray()
        while (r.hasNext()) {
            val fields = HashMap<String, String>()
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                when (r.peek()) {
                    JsonToken.STRING, JsonToken.NUMBER -> fields[name] = r.nextString()
                    JsonToken.BOOLEAN -> fields[name] = r.nextBoolean().toString()
                    JsonToken.BEGIN_ARRAY -> {
                        val values = ArrayList<String>()
                        r.beginArray()
                        while (r.hasNext()) if (r.peek() == JsonToken.STRING) values += r.nextString() else r.skipValue()
                        r.endArray()
                        fields[name] = values.joinToString("\n")
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            item(fields)
        }
        r.endArray()
    }
}
