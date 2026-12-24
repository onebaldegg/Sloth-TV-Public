package com.example.livetv.data

import android.content.Context
import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Catch-up: channels whose provider keeps past programs, so they can be watched later or from the start.
 * Which channels those are (and for how many days) is asked once or twice a day and remembered.
 */
object Catchup {

    private const val EVERY_MS = 12L * 60 * 60 * 1000
    private fun prefs(context: Context) = context.getSharedPreferences("catchup", Context.MODE_PRIVATE)
    private fun login(a: Account) = "${a.host}|${a.username}".hashCode().toString()

    /** The channel's account and number, from its stream address; null if it is not one of the saved logins'. */
    private fun find(context: Context, url: String): Pair<Account, String>? {
        val accounts = runCatching { PlaylistStore.all(context) }.getOrDefault(emptyList())
            .map { it.account }.filter { it.type == AccountType.XTREAM }
        val a = AccountMatch.of(url, accounts) ?: return null
        val id = url.substringAfterLast('/').substringBefore('.')
        return if (id.isNotEmpty() && id.all { it.isDigit() }) a to id else null
    }

    private var app: Context? = null
    @Volatile private var table: ((String) -> Int)? = null

    fun init(context: Context) { app = context.applicationContext }

    /** True when the channel has catch-up. Cheap enough to ask for every channel (used by the Catch-up group). */
    fun has(url: String): Boolean {
        val days = table ?: app?.let { lookup(it).also { built -> table = built } } ?: return false
        return days(url) > 0
    }

    /** The playlists or what their providers keep changed. */
    fun forget() { table = null }

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        for (p in runCatching { PlaylistStore.all(context) }.getOrDefault(emptyList())) {
            val a = p.account
            if (a.type != AccountType.XTREAM) continue
            val key = login(a)
            if (System.currentTimeMillis() - prefs(context).getLong("at:$key", 0) < EVERY_MS) continue
            runCatching {
                val client = XtreamClient(a.host, a.username, a.password)
                val zone = client.authenticate().optJSONObject("server_info")?.optString("timezone").orEmpty()
                val days = client.archiveDays()
                prefs(context).edit().putLong("at:$key", System.currentTimeMillis()).putString("tz:$key", zone)
                    .putString("days:$key", days.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
                forget()
                android.util.Log.i("SlothArchive", "${p.name}: ${days.size} channels with catch-up")
            }
        }
    }

    /** How many days of past programs the channel has (0: no catch-up). */
    fun days(context: Context, url: String): Int {
        val (account, id) = find(context, url) ?: return 0
        val list = prefs(context).getString("days:${login(account)}", "").orEmpty()
        return list.split(',').firstOrNull { it.substringBefore('=') == id }?.substringAfter('=')?.toIntOrNull() ?: 0
    }

    /**
     * [days] for many channels at once (the guide asks for every row). Build it once and reuse it: reading the saved
     * playlists and the list of channels is not free.
     */
    fun lookup(context: Context): (String) -> Int {
        val accounts = runCatching { PlaylistStore.all(context) }.getOrDefault(emptyList())
            .map { it.account }.filter { it.type == AccountType.XTREAM }
        val kept = accounts.associate { a ->
            login(a) to prefs(context).getString("days:${login(a)}", "").orEmpty().split(',')
                .mapNotNull { e -> e.substringAfter('=').toIntOrNull()?.let { e.substringBefore('=') to it } }.toMap()
        }
        return { url ->
            AccountMatch.of(url, accounts)?.let { kept[login(it)]?.get(url.substringAfterLast('/').substringBefore('.')) } ?: 0
        }
    }

    class Past(val title: String, val start: Long, val stop: Long)

    /** Programs already aired (or under way) that can still be watched, newest first. */
    suspend fun programs(context: Context, url: String): List<Past> = withContext(Dispatchers.IO) {
        val (a, id) = find(context, url) ?: return@withContext emptyList()
        val now = System.currentTimeMillis()
        val oldest = now - days(context, url) * 24L * 60 * 60 * 1000
        XtreamClient(a.host, a.username, a.password).pastListings(id)
            .filter { it.start in oldest..now && it.stop > it.start }
            .sortedByDescending { it.start }
    }

    /**
     * The address that plays from [start] to [stop]. It asks for one continuous file (.ts): that answers in about a
     * second and can be skipped through, where the list-of-pieces form (.m3u8) can take half a minute or more.
     */
    fun address(context: Context, url: String, start: Long, stop: Long): String? {
        val (a, id) = find(context, url) ?: return null
        val zone = prefs(context).getString("tz:${login(a)}", "").orEmpty()
        val format = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US)       // in the server's own time
        if (zone.isNotEmpty()) format.timeZone = TimeZone.getTimeZone(zone)
        val minutes = ((stop - start) / 60_000L).coerceAtLeast(1)
        return "${a.host}/timeshift/${a.username}/${a.password}/$minutes/${format.format(Date(start))}/$id.ts"
    }
}
