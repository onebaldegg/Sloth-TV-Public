package com.example.livetv.recording

import android.content.Context
import android.net.Uri
import com.example.livetv.data.GuideCache
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.PlaylistStore
import org.json.JSONObject

/**
 * What a recording was (description, channel, logo, air time) and where you stopped watching it. Kept beside the
 * app's own data (not in the recording database), keyed by the file path.
 */
object RecordingMeta {

    data class Meta(
        val description: String?,
        val channel: String?,
        val logoUrl: String?,
        val programStart: Long,
        val programStop: Long,
        val streamUrl: String? = null    // not known for recordings made before it was saved
    )

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("recording_meta", Context.MODE_PRIVATE)

    /** The key for a played item: the file path for a recording, otherwise the address itself. */
    fun key(url: String): String = if (url.startsWith("file:")) Uri.parse(url).path ?: url else url

    private fun read(ctx: Context, key: String): JSONObject =
        runCatching { JSONObject(prefs(ctx).getString(com.example.livetv.data.UrlVault.seal(key), "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun write(ctx: Context, key: String, o: JSONObject) = prefs(ctx).edit().putString(com.example.livetv.data.UrlVault.seal(key), o.toString()).apply()

    fun load(ctx: Context, key: String): Meta? {
        val o = read(ctx, key)
        if (!o.has("channel") && !o.has("description")) return null
        return Meta(
            o.optString("description").ifBlank { null }, o.optString("channel").ifBlank { null },
            o.optString("logo").ifBlank { null }, o.optLong("pStart"), o.optLong("pStop"),
            com.example.livetv.data.UrlVault.openOrNull(o.optString("url").ifBlank { null })
        )
    }

    fun delete(ctx: Context, key: String) = prefs(ctx).edit().remove(com.example.livetv.data.UrlVault.seal(key)).apply()

    // ---- resume position ----

    /** Where to continue from (ms), or 0. */
    fun resume(ctx: Context, key: String): Long = read(ctx, key).optLong("resume", 0L)
    fun duration(ctx: Context, key: String): Long = read(ctx, key).optLong("duration", 0L)

    fun saveResume(ctx: Context, key: String, positionMs: Long, durationMs: Long) {
        val o = read(ctx, key)
        // Near the very start there is nothing to resume; near the end it has been watched.
        val finished = durationMs > 0 && positionMs > durationMs - 30_000
        o.put("resume", if (positionMs < 5_000 || finished) 0L else positionMs)
        if (durationMs > 0) o.put("duration", durationMs)
        write(ctx, key, o)
    }

    // ---- captured when recording starts ----

    /**
     * Looks up the channel and the program on air right now in the guide (or its saved copy) and remembers them with
     * the recording. Call off the main thread.
     */
    fun capture(ctx: Context, filePath: String, streamUrl: String, title: String, channelName: String) {
        val now = System.currentTimeMillis()
        val guides: List<PlaylistRepository.Guide> = GuideHolder.guide?.let { listOf(it) }
            ?: PlaylistStore.enabled(ctx).mapNotNull { GuideCache.load(ctx, it.id)?.guide }
        var logo: String? = null
        var description: String? = null
        var start = 0L
        var stop = 0L
        for (g in guides) {
            val c = g.channels.firstOrNull { it.streamUrl == streamUrl } ?: continue
            logo = c.logoUrl
            val programs = c.tvgId?.let { g.epg[it] }.orEmpty()
            // The program on air now; for a recording that starts a little early, the one with the same title.
            val p = programs.firstOrNull { it.title == title && it.stopMillis > now && it.startMillis < now + 10 * 60_000L }
                ?: programs.firstOrNull { it.isLiveAt(now) }
            if (p != null) { description = p.description; start = p.startMillis; stop = p.stopMillis }
            break
        }
        val o = read(ctx, filePath)
        o.put("channel", channelName).put("description", description ?: "").put("logo", logo ?: "")
            .put("pStart", start).put("pStop", stop)
            .put("url", com.example.livetv.data.UrlVault.seal(streamUrl))      // addresses carry the login
        write(ctx, filePath, o)
    }
}
