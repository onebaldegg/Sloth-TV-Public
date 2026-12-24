package com.example.livetv.data

/**
 * What to tell the user when a download or a server reply fails. A reply that could not be read is not described (its
 * text could hold part of what was sent, such as the login): only that it was not understood.
 */
object ErrorText {
    fun of(e: Throwable, fallback: String = "failed"): String = when (e) {
        is org.json.JSONException -> "the server sent a reply Sloth TV could not read"
        else -> e.message?.takeIf { it.isNotBlank() } ?: fallback
    }
}
