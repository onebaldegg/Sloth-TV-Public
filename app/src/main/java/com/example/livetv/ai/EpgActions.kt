package com.example.livetv.ai

import android.content.Context
import com.example.livetv.data.GuideLoader
import com.example.livetv.data.PlaylistStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * SLOTH adding a public guide (EPG) file to a playlist. The address comes from the AI, so it is checked here and
 * shown on screen; nothing is added until the user confirms.
 */
object EpgActions {
    private const val MAX_EXTRA = 5

    private fun fail(message: String) = JSONObject().put("error", message)

    fun request(context: Context, url: String, playlistName: String, pending: MutableList<Personalize.Change>): JSONObject {
        val address = url.trim()
        val parsed = address.toHttpUrlOrNull() ?: return fail("That is not a web address.")
        if (parsed.scheme != "https") return fail("Only https addresses can be added.")
        val host = parsed.host
        if (host.length > 60 || host.contains(':')) return fail("That address has a host name that is too long to show, or is not a plain host name.")
        if (host == "localhost" || host.endsWith(".local") || host.all { it.isDigit() || it == '.' || it == ':' })
            return fail("Only public web addresses can be added, not a device or a number address.")
        val path = parsed.encodedPath.lowercase()
        if (!(path.endsWith(".xml") || path.endsWith(".xml.gz"))) return fail("The address must end in .xml or .xml.gz.")
        if (parsed.query != null || parsed.username.isNotEmpty() || parsed.password.isNotEmpty())
            return fail("Addresses with a login or parameters are not added by SLOTH. The user can add one in Settings.")

        val lists = PlaylistStore.all(context)
        val target = when {
            lists.isEmpty() -> return fail("There is no playlist yet.")
            lists.size == 1 -> lists[0]
            playlistName.isBlank() -> return fail("Several playlists: " + lists.joinToString { it.name } + ". Ask which one.")
            else -> lists.filter { it.name.equals(playlistName.trim(), true) }.ifEmpty {
                lists.filter { it.name.contains(playlistName.trim(), true) }
            }.singleOrNull() ?: return fail("Several or no playlists match that name: " + lists.joinToString { it.name } + ". Ask which one.")
        }
        if (address in target.epgExtra) return JSONObject().put("status", "That playlist already has it.")
        if (target.epgExtra.size >= MAX_EXTRA) return fail("That playlist already has $MAX_EXTRA additional EPG sources. One would have to be removed first.")
        // The host comes first and whole, so the end of a long address never hides where it points to.
        val shown = host + (if (parsed.port == okhttp3.HttpUrl.defaultPort(parsed.scheme)) "" else ":" + parsed.port) + parsed.encodedPath.take(40)
        pending += Personalize.Change("Add EPG source $shown to ${target.name.take(30)}") { c ->
            val now = PlaylistStore.get(c, target.id)
            if (now != null && address !in now.epgExtra && now.epgExtra.size < MAX_EXTRA) {
                PlaylistStore.save(c, now.copy(epgExtra = now.epgExtra + address))
                GuideLoader.invalidate(target.id)
            }
            val undo: () -> Unit = {
                PlaylistStore.get(c, target.id)?.let { p ->
                    PlaylistStore.save(c, p.copy(epgExtra = p.epgExtra - address))
                    GuideLoader.invalidate(target.id)
                }
            }
            undo
        }
        return JSONObject().put("status", "Shown to the user to confirm. Not changed yet. The guide fills in after the next playlist update.")
    }
}
