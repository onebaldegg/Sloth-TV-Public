package com.example.livetv.recording

import android.content.Context
import com.example.livetv.auth.AccountType
import com.example.livetv.data.PlaylistStore
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * How many streams each subscription allows at once, and how many of them recordings are using. Recordings come
 * first: watching never takes a connection a recording needs. Playlists whose provider does not say (plain M3U
 * links) are not limited.
 */
object Connections {

    const val UNLIMITED = Int.MAX_VALUE
    private fun prefs(context: Context) = context.getSharedPreferences("connection_limits", Context.MODE_PRIVATE)

    /**
     * Returns a function that says which subscription a stream belongs to (null: a file, or not known). Build it
     * once and reuse it: reading the saved playlists is not free.
     */
    fun logins(context: Context): (String) -> String? {
        val accounts = runCatching { PlaylistStore.all(context) }.getOrDefault(emptyList())
            .map { it.account }.filter { it.type == AccountType.XTREAM }
        return { url -> com.example.livetv.data.AccountMatch.of(url, accounts)?.let { id(it.host, it.username) } }
    }

    private fun id(host: String, user: String) = "max:" + "$host|$user".hashCode()

    fun limit(context: Context, login: String?): Int =
        login?.let { prefs(context).getInt(it, UNLIMITED) } ?: UNLIMITED

    @Volatile private var lastAsked = 0L
    private const val ASK_EVERY_MS = 30 * 60_000L

    /**
     * Asks each provider how many connections its subscription allows. Without [force] it asks at most every half
     * hour: a provider that gives no number, or does not answer, would otherwise be asked again for every recording
     * that is scheduled (a series can have dozens).
     */
    suspend fun refresh(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && now - lastAsked < ASK_EVERY_MS) return@withContext
        lastAsked = now
        var asked = 0
        var answered = 0
        for (p in runCatching { PlaylistStore.all(context) }.getOrDefault(emptyList())) {
            val a = p.account
            if (a.type != AccountType.XTREAM) continue
            asked++
            val max = runCatching {
                XtreamClient(a.host, a.username, a.password).authenticate()
                    .optJSONObject("user_info")?.optString("max_connections")?.toIntOrNull()
            }.getOrNull() ?: continue
            answered++
            if (max > 0) {
                prefs(context).edit().putInt(id(a.host, a.username), max).apply()
                android.util.Log.i("SlothConn", "${p.name}: the subscription allows $max connection(s)")
            }
        }
        // Nobody answered (offline?): ask again in five minutes, not after the whole wait.
        if (asked > 0 && answered == 0) lastAsked = now - ASK_EVERY_MS + 5 * 60_000L
    }

    /** Connections of [url]'s subscription that recordings are using now ([except]: one recording left out). */
    fun usedByRecordings(context: Context, url: String, except: String? = null): Int {
        val login = logins(context)
        val key = login(url) ?: return 0
        return RecordingService.sources(except).count { login(it) == key }
    }

    /**
     * True when recordings leave no connection for watching [url] ([watching]: other screens of the same
     * subscription already showing). Never true when nothing is being recorded.
     */
    fun takenByRecordings(context: Context, url: String, watching: Int = 0): Boolean {
        val recording = usedByRecordings(context, url)
        return recording > 0 && recording + watching >= limit(context, logins(context)(url))
    }

    fun busyMessage(context: Context, url: String): String {
        val max = limit(context, logins(context)(url))
        val all = if (max == 1) "your only connection" else "all $max connections"
        return "Recording is using $all on this playlist.\nThe recording keeps going. Watch another playlist,\n" +
            "or stop the recording to watch this channel."
    }
}
