package com.example.livetv.playback

/**
 * Stream and picture addresses come from the provider. Only web addresses (and the odd stream type) are accepted:
 * not files, other apps' content, or an address with no type at all (which the player reads as a file on this device).
 * Only a recording is played from a file. [guard] applies the same rule to every address the player opens, including
 * the pieces and keys a provider's playlist lists.
 */
object PlaybackUrls {
    private val STREAM = setOf("http", "https", "rtsp", "rtmp", "rtmps", "udp", "rtp")

    fun allowed(url: String, recording: Boolean): Boolean {
        val t = url.trim()
        val scheme = if (t.contains(':')) t.substringBefore(':').lowercase() else ""
        if (scheme == "file") return recording
        return scheme in STREAM
    }

    /** Wraps a data source so it refuses any address [allowed] refuses. */
    @androidx.media3.common.util.UnstableApi
    fun guard(inner: androidx.media3.datasource.DataSource.Factory, recording: () -> Boolean): androidx.media3.datasource.DataSource.Factory =
        androidx.media3.datasource.ResolvingDataSource.Factory(inner) { spec ->
            if (!allowed(spec.uri.toString(), recording())) throw java.io.IOException("This kind of address is not allowed")
            spec
        }
}
