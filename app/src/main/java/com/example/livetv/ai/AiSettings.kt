package com.example.livetv.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject

/** The assistant's provider, keys and models, kept encrypted on the device. They go into the (encrypted) backup file. */
object AiSettings {

    private var cached: SharedPreferences? = null

    private fun prefs(ctx: Context): SharedPreferences = cached ?: run {
        val app = ctx.applicationContext
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            app, "ai_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).also { cached = it }
    }

    fun provider(ctx: Context): String = prefs(ctx).getString("provider", "gemini").orEmpty().ifBlank { "gemini" }
    fun setProvider(ctx: Context, id: String) = prefs(ctx).edit().putString("provider", id).apply()

    fun key(ctx: Context, p: String = provider(ctx)): String = prefs(ctx).getString("${p}_key", "").orEmpty()
    fun setKey(ctx: Context, v: String, p: String = provider(ctx)) = prefs(ctx).edit().putString("${p}_key", v.trim()).apply()

    fun model(ctx: Context, p: String = provider(ctx)): String = prefs(ctx).getString("${p}_model", "").orEmpty()
    fun setModel(ctx: Context, v: String, p: String = provider(ctx)) = prefs(ctx).edit().putString("${p}_model", v).apply()

    /** Ollama server address, for example http://192.168.1.50:11434 */
    fun url(ctx: Context): String = prefs(ctx).getString("ollama_url", "").orEmpty()
    fun setUrl(ctx: Context, v: String) {
        var u = v.trim().trimEnd('/')
        if (u.isNotEmpty() && !u.contains("://")) u = "http://$u"
        prefs(ctx).edit().putString("ollama_url", u).apply()
    }

    // ---- backup support
    fun export(ctx: Context): JSONObject = JSONObject().also { o ->
        prefs(ctx).all.forEach { (k, v) -> if (v is String && v.isNotEmpty()) o.put(k, v) }
    }

    fun import(ctx: Context, o: JSONObject) {
        val e = prefs(ctx).edit().clear()
        o.keys().forEach { k -> e.putString(k, o.getString(k)) }
        e.commit()
    }

    fun maskedKey(ctx: Context, p: String = provider(ctx)): String {
        val k = key(ctx, p)
        return if (k.isBlank()) "" else "Saved (ends in " + k.takeLast(4) + ")"
    }
}
