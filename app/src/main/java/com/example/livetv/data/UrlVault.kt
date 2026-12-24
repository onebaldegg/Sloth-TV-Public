package com.example.livetv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Stream addresses contain the provider login. Before any address is written to the device, [seal] swaps the login
 * for a placeholder (~sv0123456789ab~); [open] puts it back after reading. The placeholder-to-login table is kept
 * encrypted with a key held by the Android Keystore. Everything in memory stays a normal address.
 *
 * Both work on any text (a single address, or JSON holding many), are harmless to call twice, and return the input
 * unchanged if the encrypted store cannot be used, so data is never lost.
 */
object UrlVault {

    private var prefs: SharedPreferences? = null
    private val tokenToSecret = ConcurrentHashMap<String, String>()
    private val secretToToken = ConcurrentHashMap<String, String>()

    /** The login part of an address, in the three forms providers use. Group 1 is what gets replaced. */
    private val patterns = listOf(
        Regex("""https?://[^/\s"'?#]+/(?:live|movie|series|timeshift)/([^/\s"'?#~]+/[^/\s"'?#~]+)/"""),
        Regex("""[?&](username=[^&\s"'#~]*&password=[^&\s"'#~]*)"""),
        Regex("""https?://([^/\s"'?#@~]+:[^/\s"'?#@~]+)@""")
    )
    private val token = Regex("""~sv[0-9a-f]{12}~""")

    val ready: Boolean get() = prefs != null

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val app = context.applicationContext
        prefs = runCatching {
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                app, "url_vault", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ).also { p ->
                p.all.forEach { (t, s) -> if (s is String) { tokenToSecret[t] = s; secretToToken[s] = t } }
            }
        }.getOrNull()
    }

    /** Remember a login so that addresses in other layouts (host/user/pass/123) are covered too. */
    fun register(username: String, password: String) {
        if (username.length >= 3 && password.length >= 3) tokenFor("$username/$password")
    }

    @Synchronized
    private fun tokenFor(secret: String): String? {
        secretToToken[secret]?.let { return it }
        val p = prefs ?: return null
        val bytes = ByteArray(6).also { SecureRandom().nextBytes(it) }
        val t = "~sv" + bytes.joinToString("") { "%02x".format(it) } + "~"
        // Written to disk before the placeholder is used anywhere.
        if (!p.edit().putString(t, secret).commit()) return null
        tokenToSecret[t] = secret
        secretToToken[secret] = t
        return t
    }

    /** Every login currently known, with its placeholder (used once to convert old data). */
    fun known(): List<Pair<String, String>> = secretToToken.entries.map { it.key to it.value }

    /** Learns any login visible in [text] without changing it. */
    fun learn(text: String) {
        for (re in patterns) for (m in re.findAll(text.replace("\\/", "/"))) tokenFor(m.groupValues[1])
    }

    fun seal(text: String): String {
        if (prefs == null || text.isEmpty()) return text
        // JSON writes "/" as "\/"; the two mean the same, so undo it before looking.
        var out = if (text.contains("\\/")) text.replace("\\/", "/") else text
        if (!out.contains('/') && !out.contains("password=")) return text
        for (re in patterns) {
            if (!re.containsMatchIn(out)) continue
            re.findAll(out).map { it.groupValues[1] }.toSet().forEach { tokenFor(it) }
        }
        for ((secret, t) in secretToToken) {
            if (!out.contains(secret)) continue
            out = if (secret.startsWith("username=")) out.replace(secret, t)
            else if (secret.contains('/')) out.replace("/$secret/", "/$t/")
            else out.replace("//$secret@", "//$t@")
        }
        return out
    }

    fun open(text: String): String {
        if (!text.contains("~sv")) return text
        return token.replace(text) { tokenToSecret[it.value] ?: it.value }
    }

    fun openOrNull(text: String?): String? = text?.let { open(it) }
}
