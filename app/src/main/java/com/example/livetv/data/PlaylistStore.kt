package com.example.livetv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.auth.CredentialStore
import com.example.livetv.settings.SettingsStore
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** One playlist the user has added. [expiry]: 0 = unknown, -1 = never expires, else epoch millis. */
data class Playlist(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val account: Account,
    val epgExtra: List<String>,
    val expiry: Long
) {
    val typeLabel get() = if (account.type == AccountType.XTREAM) "Xtream Codes" else "M3U"
}

/**
 * Up to [MAX] playlists, kept encrypted on the device. They stay saved when you log out, so signing in
 * again brings them all back. The first playlist is also mirrored into [CredentialStore] (the "signed in"
 * session) for the parts of the app that only need one account.
 */
object PlaylistStore {

    const val MAX = 5
    private var cached: SharedPreferences? = null

    private fun prefs(ctx: Context): SharedPreferences = cached ?: run {
        val app = ctx.applicationContext
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            app, "playlists_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).also { cached = it }
    }

    private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    private fun toJson(p: Playlist) = JSONObject().put("id", p.id).put("name", p.name).put("type", p.account.type.name)
        .put("host", p.account.host).put("user", p.account.username).put("pass", p.account.password)
        .put("url", p.account.playlistUrl).put("epg", p.account.epgUrl)
        .put("epgx", JSONArray(p.epgExtra)).put("exp", p.expiry)

    private fun fromJson(app: Context, e: JSONObject): Playlist {
        val id = e.getString("id")
        return Playlist(
            id, e.optString("name", "Playlist"), SettingsStore(app).getBool("pld_enabled::$id", true),
            Account(
                type = runCatching { AccountType.valueOf(e.optString("type")) }.getOrDefault(AccountType.M3U),
                host = e.optString("host"), username = e.optString("user"), password = e.optString("pass"),
                playlistUrl = e.optString("url"), epgUrl = e.optString("epg")
            ),
            strings(e.optJSONArray("epgx")), e.optLong("exp", 0)
        )
    }

    private fun rawList(ctx: Context): JSONArray {
        val app = ctx.applicationContext
        val r = runCatching { JSONObject(prefs(app).getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())
        r.optJSONArray("list")?.let { return it }
        // First run of this version (or an older backup): fold the saved login and any extra playlists in.
        val out = JSONArray()
        CredentialStore(app).load()?.let { a ->
            val m = r.optJSONObject("main") ?: JSONObject()
            out.put(toJson(Playlist("main", m.optString("name", "My playlist"), true, a,
                strings(m.optJSONArray("epgx")), m.optLong("exp", 0))))
        }
        r.optJSONArray("extra")?.let { for (i in 0 until it.length()) out.put(it.getJSONObject(i)) }
        if (out.length() > 0) writeList(app, out)
        return out
    }

    private fun writeList(ctx: Context, list: JSONArray) {
        prefs(ctx).edit().putString("data", JSONObject().put("list", list).toString()).apply()
    }

    fun all(ctx: Context): List<Playlist> {
        val app = ctx.applicationContext
        val a = rawList(app)
        return (0 until a.length()).map { fromJson(app, a.getJSONObject(it)) }
    }

    fun get(ctx: Context, id: String) = all(ctx).firstOrNull { it.id == id }
    fun enabled(ctx: Context) = all(ctx).filter { it.enabled }

    /** Adds a playlist; returns null when the limit is reached. */
    fun add(ctx: Context, name: String, account: Account): Playlist? {
        if (all(ctx).size >= MAX) return null
        val p = Playlist(UUID.randomUUID().toString().take(8), name, true, account, SuggestedEpgs.all.map { it.url }, 0)
        save(ctx, p)
        return p
    }

    /** Signing in with an account that is not saved yet adds it (when there is room). */
    fun addIfMissing(ctx: Context, name: String, account: Account) {
        if (all(ctx).none { it.account.key == account.key }) add(ctx, name, account)
    }

    fun save(ctx: Context, p: Playlist) {
        val app = ctx.applicationContext
        val a = rawList(app)
        val out = JSONArray()
        var done = false
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            if (e.getString("id") == p.id) { out.put(toJson(p)); done = true } else out.put(e)
        }
        if (!done) out.put(toJson(p))
        writeList(app, out)
        syncSession(app)
    }

    fun remove(ctx: Context, id: String) {
        val app = ctx.applicationContext
        val a = rawList(app)
        val out = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") != id) out.put(a.getJSONObject(i))
        writeList(app, out)
        syncSession(app)
    }

    /** Keeps the signed-in session pointing at the first saved playlist; none left = signed out. */
    fun syncSession(ctx: Context) {
        val app = ctx.applicationContext
        val cs = CredentialStore(app)
        if (!cs.isLoggedIn) return
        val first = all(app).firstOrNull()
        if (first == null) cs.logout() else if (cs.load() != first.account) cs.save(first.account)
    }

    fun setExpiry(ctx: Context, id: String, ms: Long) {
        get(ctx, id)?.let { if (it.expiry != ms) save(ctx, it.copy(expiry = ms)) }
    }

    /** Asks the Xtream server for the account's expiry date and remembers it. */
    suspend fun checkExpiry(ctx: Context, p: Playlist): Boolean = withContext(Dispatchers.IO) {
        if (p.account.type != AccountType.XTREAM) return@withContext false
        runCatching {
            val info = XtreamClient(p.account.host, p.account.username, p.account.password).authenticate()
            setExpiry(ctx, p.id, expiryFrom(info))
        }.isSuccess
    }

    /** user_info.exp_date is epoch seconds as text; null/empty/0 means the account doesn't expire. */
    fun expiryFrom(info: JSONObject): Long {
        val raw = info.optJSONObject("user_info")?.opt("exp_date")?.toString().orEmpty()
        val secs = raw.toLongOrNull() ?: return -1
        return if (secs <= 0) -1 else secs * 1000
    }

    fun expiryText(p: Playlist): String = when {
        p.account.type != AccountType.XTREAM -> "Not applicable"
        p.expiry < 0 -> "Never expires"
        p.expiry == 0L -> "Unknown"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.expiry)) +
            if (p.expiry < System.currentTimeMillis()) "  (expired)" else ""
    }

    // ---- backup support ----
    fun export(ctx: Context): String = JSONObject().put("list", rawList(ctx)).toString()
    fun import(ctx: Context, json: String) {
        val r = runCatching { JSONObject(json) }.getOrNull() ?: return
        r.optJSONArray("list")?.let { writeList(ctx.applicationContext, it) }
    }
}
