package com.example.livetv.data

import com.example.livetv.auth.Account
import com.example.livetv.xtream.XtreamClient

/**
 * Which saved login a stream address belongs to. Two providers can give the same username and password, so the
 * server is what tells them apart; the username and password decide only when no server matches.
 */
object AccountMatch {

    fun of(url: String, accounts: List<Account>): Account? {
        if (!url.startsWith("http", true)) return null
        val signed = accounts.filter { url.contains("/${it.username}/${it.password}/") }
        // Nothing or one login fits: the server cannot change the answer. Asked for thousands of channels at once,
        // working out the server of every address is the slow part.
        if (signed.size <= 1) return signed.firstOrNull()
        val asked = server(url.substringBefore("://") + "://" + url.substringAfter("://").substringBefore('/'))
        return signed.firstOrNull { server(it.host).equals(asked, true) } ?: signed.firstOrNull()
    }

    private fun server(host: String) = runCatching { XtreamClient.normalizeHost(host) }.getOrDefault(host.trimEnd('/'))
}
