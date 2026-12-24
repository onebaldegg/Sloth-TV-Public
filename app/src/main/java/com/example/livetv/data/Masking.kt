package com.example.livetv.data

/**
 * Settings shows playlist and guide addresses and sign-in names with the secret parts hidden: an address usually carries
 * the login (as ?username=...&password=... or /live/USER/PASS/...). The whole address is still shown, after the PIN,
 * on the screen where it is edited.
 */
object Masking {

    private const val DOTS = "\u2022\u2022\u2022\u2022"
    private val SECRET_PARAMS = setOf(
        "username", "user", "password", "pass", "pwd", "passwd", "login", "uname", "u", "p", "token", "access_token", "key", "apikey",
        "api_key", "auth", "secret", "sid", "session"
    )
    private val USERINFO = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\\s]+@")
    private val PARAM = Regex("([?&])([^=&#]+)=([^&#]*)")
    private val PATH_LOGIN = Regex("/(live|movie|series|timeshift|hls|streaming|vod)/[^/]+/[^/]+/", RegexOption.IGNORE_CASE)
    private val BARE_LOGIN = Regex("^(https?://[^/]+)/([^/?#]+)/([^/?#]+)/(\\d+)(\\.[A-Za-z0-9]+)?(?=$|[?#])", RegexOption.IGNORE_CASE)

    /** The address with its login parts replaced by dots. */
    fun address(url: String): String {
        var s = url.trim()
        s = USERINFO.replace(s) { it.groupValues[1] + DOTS + "@" }
        s = PARAM.replace(s) { m -> if (m.groupValues[2].lowercase() in SECRET_PARAMS) m.groupValues[1] + m.groupValues[2] + "=" + DOTS else m.value }
        s = PATH_LOGIN.replace(s) { "/" + it.groupValues[1] + "/" + DOTS + "/" + DOTS + "/" }
        // http://host/USER/PASS/123.ts
        s = BARE_LOGIN.replace(s) { it.groupValues[1] + "/" + DOTS + "/" + DOTS + "/" + it.groupValues[4] + it.groupValues[5] }
        return s
    }

    /** A user name as its first two letters and dots, so you can tell which login it is without showing it. */
    fun username(name: String): String = if (name.length <= 2) DOTS else name.take(2) + DOTS
}
