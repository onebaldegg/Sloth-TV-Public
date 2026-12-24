package com.example.livetv.auth

/** Which kind of source the user signed in with. */
enum class AccountType { XTREAM, M3U }

/**
 * The saved login. For XTREAM we keep host/username/password; for M3U we keep the
 * playlist URL and optional EPG URL. This object is what gets written — encrypted —
 * to on-device storage and reloaded on every launch.
 */
data class Account(
    val type: AccountType,
    val host: String = "",
    val username: String = "",
    val password: String = "",
    val playlistUrl: String = "",
    val epgUrl: String = ""
) {
    /**
     * A stable key used to namespace cached channels for this account. A playlist address often carries the login,
     * so only a fingerprint of it is used (the key is stored in the channel cache).
     */
    val key: String
        get() = when (type) {
            AccountType.XTREAM -> "xtream:$host:$username"
            AccountType.M3U -> "m3u:" + fingerprint(playlistUrl)
        }

    companion object {
        fun fingerprint(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }
}
