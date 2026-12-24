package com.example.livetv.data

import android.content.Context
import com.example.livetv.auth.AccountType
import com.example.livetv.data.local.AppDatabase
import java.io.File

/**
 * One-time conversion of data saved by earlier versions: replaces the login inside every stored address with a
 * [UrlVault] placeholder, then compacts the database so the old text does not linger in free space.
 */
object StorageUpgrade {

    private const val DONE = "storage_v2"
    private val PREF_FILES = listOf("last_channel", "recent_channels", "reminders", "channel_overrides", "channel_prefs", "recording_meta")
    private val TABLES = listOf("channels", "favorites", "scheduled_recordings", "series_rules")

    private const val KEYS_DONE = "storage_v3"

    /**
     * Channels saved by earlier versions are filed under "m3u:" and the whole playlist address, which can hold the
     * login. They are renamed to a fingerprint, and the database is compacted so the old text does not linger.
     */
    private fun fileUnderFingerprints(app: Context) {
        val flags = app.getSharedPreferences("storage_state", Context.MODE_PRIVATE)
        if (flags.getBoolean(KEYS_DONE, false)) return
        if (!app.getDatabasePath("livetv.db").exists()) { flags.edit().putBoolean(KEYS_DONE, true).commit(); return }
        var error: Throwable? = null
        val worker = Thread {
            runCatching {
                val db = AppDatabase.get(app).openHelper.writableDatabase
                val old = ArrayList<String>()
                db.query("SELECT DISTINCT accountKey FROM channels WHERE accountKey LIKE 'm3u:%'").use { c ->
                    while (c.moveToNext()) old += c.getString(0)
                }
                val fresh = Regex("^m3u:[0-9a-f]{24}$")
                db.beginTransaction()
                try {
                    for (key in old) if (!fresh.matches(key))
                        db.execSQL("UPDATE channels SET accountKey = ? WHERE accountKey = ?",
                            arrayOf("m3u:" + com.example.livetv.auth.Account.fingerprint(key.removePrefix("m3u:")), key))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.execSQL("VACUUM")
                db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            }.onFailure { error = it }
        }
        worker.start()
        worker.join()
        if (error == null) {
            flags.edit().putBoolean(KEYS_DONE, true).commit()
            File(app.getDatabasePath("livetv.db").path + "-journal").delete()
        }
    }

    fun run(context: Context) {
        val app = context.applicationContext
        runCatching { fileUnderFingerprints(app) }
        UrlVault.init(app)
        if (!UrlVault.ready) return
        runCatching {
            PlaylistStore.all(app).filter { it.account.type == AccountType.XTREAM }
                .forEach { UrlVault.register(it.account.username, it.account.password) }
        }
        val flags = app.getSharedPreferences("storage_state", Context.MODE_PRIVATE)
        if (flags.getBoolean(DONE, false)) return
        val ok = runCatching { prefs(app); database(app) }.isSuccess
        if (ok) {
            flags.edit().putBoolean(DONE, true).commit()
            // Saved guides are rewritten in the background; until then they still load as before.
            Thread { runCatching { GuideCache.resave(app) } }.start()
        }
    }

    private fun prefs(app: Context) {
        for (file in PREF_FILES) {
            val p = app.getSharedPreferences(file, Context.MODE_PRIVATE)
            val all = p.all
            if (all.isEmpty()) continue
            all.forEach { (k, v) -> UrlVault.learn(k); if (v is String) UrlVault.learn(v) }
            val e = p.edit()
            all.forEach { (k, v) ->
                val key = UrlVault.seal(k)
                val value: Any? = if (v is String) UrlVault.seal(v) else v
                if (key != k) e.remove(k)
                if (key != k || value != v) when (value) {
                    is String -> e.putString(key, value)
                    is Boolean -> e.putBoolean(key, value)
                    is Int -> e.putInt(key, value)
                    is Long -> e.putLong(key, value)
                    is Float -> e.putFloat(key, value)
                }
            }
            check(e.commit()) { "could not save $file" }
        }
    }

    private fun database(app: Context) {
        if (!app.getDatabasePath("livetv.db").exists()) return
        var error: Throwable? = null
        // Off the main thread, but waited for: nothing may read the tables half converted.
        val worker = Thread {
            runCatching {
                val db = AppDatabase.get(app).openHelper.writableDatabase
                for (table in TABLES) db.query("SELECT DISTINCT streamUrl FROM $table LIMIT 50").use { c ->
                    while (c.moveToNext()) UrlVault.learn(c.getString(0))
                }
                db.beginTransaction()
                try {
                    for ((secret, token) in UrlVault.known()) {
                        val (from, to) = when {
                            secret.startsWith("username=") -> secret to token
                            secret.contains('/') -> "/$secret/" to "/$token/"
                            else -> "//$secret@" to "//$token@"
                        }
                        for (table in TABLES)
                            db.execSQL("UPDATE $table SET streamUrl = REPLACE(streamUrl, ?, ?)", arrayOf(from, to))
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.execSQL("VACUUM")
                db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            }.onFailure { error = it }
        }
        worker.start()
        worker.join()
        error?.let { throw it }
        File(app.getDatabasePath("livetv.db").path + "-journal").delete()
    }
}
