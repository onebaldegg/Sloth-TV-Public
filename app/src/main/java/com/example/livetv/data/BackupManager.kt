package com.example.livetv.data

import android.content.Context
import android.net.Uri
import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.auth.CredentialStore
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.FavoriteEntity
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sloth TV backup file: one plain-text JSON document (.slothbackup) holding
 *   - settings  : every value in the Settings screens (theme, transparency, recording times, ...)
 *   - channels  : your edited channel names and numbers
 *   - positions : channels and groups you moved
 *   - nameChoices : name clean-up suggestions you turned down
 *   - favorites : starred channels
 *   - recents   : the recent-channels list
 *   - groupNames, lastChannel : the group names you chose, and where you left off
 *   - account, playlistList   : the login and every saved playlist (host, user, password, addresses)
 *   - ai        : the assistant's service, keys and models
 * The file is always encrypted: AES-256-GCM, key derived from the passphrase with PBKDF2-HMAC-SHA256
 * (200,000 rounds, random salt). Without the passphrase the file cannot be read or restored. It is saved where the
 * user chooses on the device (Download/Sloth or a USB drive); nothing is sent anywhere.
 * Reminders, schedules and recordings are tied to this device's alarms and storage, so they are not included.
 */
object BackupManager {

    const val EXTENSION = "slothbackup"
    private const val FORMAT = 1
    private val PREF_FILES = mapOf(
        "settings" to "sloth_settings",
        "channels" to "channel_overrides",
        "recents" to "recent_channels",
        "groupNames" to "group_overrides",
        "lastChannel" to "last_channel",
        "channelOptions" to "channel_prefs",
        "positions" to "view_order",
        "nameChoices" to "name_cleanup"
    )

    private val MAGIC = "SLOTHENC1\n".toByteArray()
    private const val ITER = 200_000

    class NeedsPassphrase : Exception("This backup is encrypted. Enter its passphrase.")

    private fun key(pass: String, salt: ByteArray): SecretKeySpec {
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pass.toCharArray(), salt, ITER, 256)).encoded
        return SecretKeySpec(k, "AES")
    }

    private fun encrypt(plain: ByteArray, pass: String): ByteArray {
        val r = SecureRandom()
        val salt = ByteArray(16).also { r.nextBytes(it) }
        val iv = ByteArray(12).also { r.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv)) }
        return MAGIC + salt + iv + c.doFinal(plain)
    }

    private fun decrypt(data: ByteArray, pass: String): ByteArray {
        val salt = data.copyOfRange(MAGIC.size, MAGIC.size + 16)
        val iv = data.copyOfRange(MAGIC.size + 16, MAGIC.size + 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv)) }
        return try { c.doFinal(data, MAGIC.size + 28, data.size - MAGIC.size - 28) }
        catch (e: javax.crypto.AEADBadTagException) { throw IllegalArgumentException("Wrong passphrase") }
    }

    fun suggestedName(): String =
        "SlothTV-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + "." + EXTENSION

    suspend fun write(context: Context, uri: Uri, includeLogin: Boolean = true, passphrase: String?): Result<String> = runCatching {
        val app = context.applicationContext
        val root = JSONObject()
            .put("app", "SlothTV").put("format", FORMAT).put("created", System.currentTimeMillis())
        for ((section, file) in PREF_FILES) {
            val o = JSONObject()
            app.getSharedPreferences(file, Context.MODE_PRIVATE).all.forEach { (rawKey, v) ->
                val k = UrlVault.open(rawKey)
                when (v) {
                    is Boolean -> o.put(k, JSONObject().put("t", "b").put("v", v))
                    is Int -> o.put(k, JSONObject().put("t", "i").put("v", v))
                    is Long -> o.put(k, JSONObject().put("t", "l").put("v", v))
                    is Float -> o.put(k, JSONObject().put("t", "f").put("v", v.toDouble()))
                    is String -> o.put(k, JSONObject().put("t", "s").put("v", UrlVault.open(v)))
                }
            }
            root.put(section, o)
        }
        root.put("favorites", JSONArray(AppDatabase.get(app).favoriteDao().allUrls()))
        runCatching { com.example.livetv.ai.AiSettings.export(app) }.getOrNull()?.takeIf { it.length() > 0 }?.let { root.put("ai", it) }
        if (includeLogin) root.put("playlistList", PlaylistStore.export(app))
        if (includeLogin) CredentialStore(app).load()?.let { a ->
            root.put("account", JSONObject().put("type", a.type.name).put("host", a.host)
                .put("username", a.username).put("password", a.password)
                .put("playlistUrl", a.playlistUrl).put("epgUrl", a.epgUrl))
        }
        val plain = root.toString(2).toByteArray()
        require(!passphrase.isNullOrEmpty()) { "A backup needs a passphrase" }
        val bytes = encrypt(plain, passphrase)
        app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
        "Backed up your login and playlists" + (if (root.has("ai")) ", AI key" else "") +
            ", settings, ${root.getJSONArray("favorites").length()} favorites, channel edits and positions (encrypted)"
    }

    /** Reads and applies a backup. Returns a summary; the app should restart afterwards. */
    private const val MAX_FILE = 10 * 1024 * 1024        // a real backup is a few hundred kilobytes

    suspend fun restore(context: Context, uri: Uri, passphrase: String?): Result<String> = runCatching {
        val app = context.applicationContext
        val raw = app.contentResolver.openInputStream(uri)!!.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                require(out.size() <= MAX_FILE) { "This file is too large to be a Sloth TV backup" }
            }
            out.toByteArray()
        }
        val encrypted = raw.size > MAGIC.size + 28 && raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)
        // Only encrypted backups: anyone could write a plain file that replaces the PIN, blocks and logins.
        require(encrypted) { "This file is not an encrypted Sloth TV backup, so it was not restored" }
        if (passphrase.isNullOrEmpty()) throw NeedsPassphrase()
        val text = String(decrypt(raw, passphrase))
        val root = JSONObject(text)
        require(root.optString("app") == "SlothTV") { "This is not a Sloth TV backup file" }
        require(root.optInt("format", 0) in 1..FORMAT) { "This backup is from a newer version of Sloth TV" }
        // Check all of it first: a file that fails halfway must not leave a mixture of old and new settings.
        for ((section, _) in PREF_FILES) root.optJSONObject(section)?.let { o ->
            o.keys().forEach { name ->
                val x = o.getJSONObject(name)
                when (x.getString("t")) {
                    "b" -> x.getBoolean("v")
                    "i" -> x.getInt("v")
                    "l" -> x.getLong("v")
                    "f" -> x.getDouble("v")
                    else -> x.getString("v")
                }
            }
        }
        root.optJSONObject("settings")?.optJSONObject("pc_pin_hash")?.let { x ->
            require(x.getString("t") == "s" && x.getString("v").matches(Regex("""|[0-9a-f]{64}|v2:[0-9a-f]+:[0-9a-f]+"""))) {
                "This backup has a PIN in a form Sloth TV does not know"
            }
        }
        root.optJSONObject("account")?.let { AccountType.valueOf(it.getString("type")) }
        root.optJSONArray("favorites")?.let { a -> for (i in 0 until a.length()) a.getString(i) }
        root.optString("playlistList").takeIf { it.isNotBlank() }?.let { text ->
            JSONObject(text).optJSONArray("list")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i) }
        }
        root.optJSONObject("ai")?.let { o -> o.keys().forEach { k -> o.getString(k) } }
        // A PIN set on this device stays: a restore (an older backup, one made before a PIN) must not remove or replace it.
        val devicePin = com.example.livetv.settings.SettingsStore(app).getString("pc_pin_hash", "")
        for ((section, file) in PREF_FILES) {
            val o = root.optJSONObject(section) ?: continue
            val e = app.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear()
            o.keys().forEach { name ->
                val x = o.getJSONObject(name)
                val k = UrlVault.seal(name)
                when (x.getString("t")) {
                    "b" -> e.putBoolean(k, x.getBoolean("v"))
                    "i" -> e.putInt(k, x.getInt("v"))
                    "l" -> e.putLong(k, x.getLong("v"))
                    "f" -> e.putFloat(k, x.getDouble("v").toFloat())
                    else -> e.putString(k, UrlVault.seal(x.getString("v")))
                }
            }
            e.commit()
        }
        if (devicePin.isNotEmpty()) com.example.livetv.settings.SettingsStore(app).setString("pc_pin_hash", devicePin)
        val dao = AppDatabase.get(app).favoriteDao()
        dao.allUrls().forEach { dao.remove(it) }
        root.optJSONArray("favorites")?.let { a -> for (i in 0 until a.length()) dao.add(FavoriteEntity(a.getString(i))) }
        var login = false
        root.optJSONObject("account")?.let { a ->
            CredentialStore(app).save(Account(
                type = AccountType.valueOf(a.getString("type")), host = a.optString("host"),
                username = a.optString("username"), password = a.optString("password"),
                playlistUrl = a.optString("playlistUrl"), epgUrl = a.optString("epgUrl")))
            login = true
        }
        root.optString("playlistList").takeIf { it.isNotBlank() }?.let { PlaylistStore.import(app, it) }
        root.optJSONObject("ai")?.let { com.example.livetv.ai.AiSettings.import(app, it) }
        GuideHolder.guide = null; GuideHolder.loadedAt = 0L      // reload with the restored account
        "Restored settings, channel edits, positions and favorites" + if (login) " and your login" else ""
    }
}
