package com.example.livetv.data

import android.content.Context
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import com.example.livetv.settings.SettingsStore
import java.security.MessageDigest

/** Per-channel choices from the Channel options panel, keyed by stream address. */
object ChannelPrefs {

    private const val MARK = "⁣off"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("channel_prefs", Context.MODE_PRIVATE)
    private fun key(kind: String, url: String) = "$kind::" + UrlVault.seal(url)

    // ---- hide
    fun hide(ctx: Context, url: String, name: String) = prefs(ctx).edit().putString(key("hidden", url), name).apply()
    fun unhide(ctx: Context, url: String) = prefs(ctx).edit().remove(key("hidden", url)).apply()
    /** address to name */
    fun hidden(ctx: Context): List<Pair<String, String>> = prefs(ctx).all.entries
        .filter { it.key.startsWith("hidden::") }.map { UrlVault.open(it.key.removePrefix("hidden::")) to it.value.toString() }
        .sortedBy { it.second.lowercase() }

    // ---- block (watching needs the PIN)
    fun isBlocked(ctx: Context, url: String) = prefs(ctx).getBoolean(key("blocked", url), false)
    fun setBlocked(ctx: Context, url: String, on: Boolean) =
        prefs(ctx).edit().apply { if (on) putBoolean(key("blocked", url), true) else remove(key("blocked", url)) }.apply()

    // ---- adult groups (Settings > Parental controls)
    private val adult = Regex("""adult(?!\s*swim)|xxx|porn|18\+|x-rated""", RegexOption.IGNORE_CASE)

    private fun digest(url: String) = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        .take(10).joinToString("") { "%02x".format(it) }

    private fun adultPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("adult_channels", Context.MODE_PRIVATE)

    private fun isAdultGroup(group: String?) = group != null && adult.containsMatchIn(group)

    /**
     * Noted each time the guide is built, so the lock also works before the guide has loaded. [provided] are one
     * playlist's channels as the provider sent them and [shown] the same ones after the user's group renames: a
     * channel is locked if either name marks it, so renaming cannot unlock it. Each playlist keeps its own list,
     * so switching a playlist off does not forget its channels.
     */
    fun rememberAdult(ctx: Context, playlistId: String, provided: List<Channel>, shown: List<Channel>) {
        val set = (provided + shown).filter { isAdultGroup(it.group) }.map { digest(it.streamUrl) }.toSet()
        adultPrefs(ctx).edit().putStringSet("list:$playlistId", set).apply()
    }

    /** A Movies or TV Shows category named like an adult group needs the PIN while the adult lock is on. */
    fun lockedCategory(ctx: Context, name: String) = SettingsStore(ctx).getBool("pc_lock_adult", false) && isAdultGroup(name)

    /** Watching or recording needs the PIN: a channel you blocked, or an adult group while that lock is on. */
    fun needsPin(ctx: Context, url: String): Boolean {
        if (isBlocked(ctx, url)) return true
        if (!SettingsStore(ctx).getBool("pc_lock_adult", false)) return false
        val mark = digest(url)
        return adultPrefs(ctx).all.values.any { (it as? Set<*>)?.contains(mark) == true }
    }

    fun hasPin(ctx: Context) = SettingsStore(ctx).getString("pc_pin_hash", "").isNotEmpty()
    fun setPin(ctx: Context, pin: String) = SettingsStore(ctx).setString("pc_pin_hash", PinHash.make(pin))
    fun checkPin(ctx: Context, pin: String): Boolean {
        val stored = SettingsStore(ctx).getString("pc_pin_hash", "")
        val ok = PinHash.verify(pin, stored)
        if (ok && PinHash.isLegacy(stored)) setPin(ctx, pin)          // an older, plain hash: keep it in the new form
        return ok
    }

    // ---- decoders
    fun softwareAudio(ctx: Context, url: String) = prefs(ctx).getBoolean(key("adec", url), false)
    fun softwareVideo(ctx: Context, url: String) = prefs(ctx).getBoolean(key("vdec", url), false)
    fun setSoftwareAudio(ctx: Context, url: String, on: Boolean) =
        prefs(ctx).edit().apply { if (on) putBoolean(key("adec", url), true) else remove(key("adec", url)) }.apply()
    fun setSoftwareVideo(ctx: Context, url: String, on: Boolean) =
        prefs(ctx).edit().apply { if (on) putBoolean(key("vdec", url), true) else remove(key("vdec", url)) }.apply()

    // ---- display mode
    fun displayMode(ctx: Context, url: String): String =
        prefs(ctx).getString(key("disp", url), null) ?: SettingsStore(ctx).getString("disp_all", "normal")
    fun setDisplayMode(ctx: Context, url: String, mode: String) = prefs(ctx).edit().putString(key("disp", url), mode).apply()
    fun setDisplayModeForAll(ctx: Context, mode: String) {
        SettingsStore(ctx).setString("disp_all", mode)
        val e = prefs(ctx).edit()
        prefs(ctx).all.keys.filter { it.startsWith("disp::") }.forEach { e.remove(it) }
        e.apply()
    }

    // ---- guide time offset, minutes
    fun epgOffset(ctx: Context, url: String) = prefs(ctx).getInt(key("off", url), 0)
    fun setEpgOffset(ctx: Context, url: String, minutes: Int) =
        prefs(ctx).edit().apply { if (minutes == 0) remove(key("off", url)) else putInt(key("off", url), minutes) }.apply()

    fun offsetText(minutes: Int): String {
        val a = Math.abs(minutes)
        return (if (minutes < 0) "-" else if (minutes > 0) "+" else "") + "%d:%02d".format(a / 60, a % 60)
    }

    /**
     * Applied whenever the guide is put together: hidden channels are dropped, and a channel with a time offset
     * gets its own shifted copy of the listings.
     */
    fun apply(ctx: Context, channels: List<Channel>, epg: HashMap<String, List<Program>>): List<Channel> {
        val all = prefs(ctx).all
        if (all.isEmpty()) return channels
        val out = ArrayList<Channel>(channels.size)
        for (c in channels) {
            val stored = UrlVault.seal(c.streamUrl)
            if (all.containsKey("hidden::$stored")) continue
            val off = all["off::$stored"] as? Int ?: 0
            val id = c.tvgId?.substringBefore(MARK)
            val programs = id?.let { epg[it] }
            if (off == 0 || id == null || programs == null) { out += c; continue }
            val key = id + MARK + off + ":" + c.streamUrl.hashCode()
            val ms = off * 60_000L
            epg[key] = programs.map { Program(key, it.title, it.description, it.startMillis + ms, it.stopMillis + ms) }
            out += c.copy(tvgId = key)
        }
        return out
    }
}
