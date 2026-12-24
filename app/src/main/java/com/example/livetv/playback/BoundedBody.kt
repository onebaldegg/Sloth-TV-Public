package com.example.livetv.playback

import okhttp3.ResponseBody
import java.io.IOException

/**
 * Reads a reply from a stream server into memory, but only up to a limit. A server that sends far too much (or never
 * stops) would otherwise fill the memory and end the app: the time-outs only count the wait between pieces of data.
 */
object BoundedBody {

    /** Most that a playlist of pieces may be, and a single piece of video. */
    const val PLAYLIST_MAX = 4L * 1024 * 1024
    const val PIECE_MAX = 64L * 1024 * 1024

    /** A channel or title list from a provider (large ones run to tens of megabytes), and a guide file once unzipped. */
    const val LIST_MAX = 100L * 1024 * 1024
    const val EPG_MAX = 600L * 1024 * 1024

    /** A stream that fails once more than [max] bytes have come out of it. */
    fun capped(input: java.io.InputStream, max: Long): java.io.InputStream = object : java.io.FilterInputStream(input) {
        private var total = 0L
        private fun count(n: Int) { if (n > 0) { total += n; if (total > max) throw IOException("The reply is too large") } }
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { count(it) }
    }

    fun bytes(body: ResponseBody?, max: Long): ByteArray {
        if (body == null) return ByteArray(0)
        if (body.contentLength() > max) throw IOException("The reply is too large")
        val source = body.source()
        val buffer = okio.Buffer()
        while (true) {
            if (source.read(buffer, 64 * 1024) == -1L) break
            if (buffer.size > max) throw IOException("The reply is too large")
        }
        return buffer.readByteArray()
    }

    fun text(body: ResponseBody?, max: Long): String = String(bytes(body, max), Charsets.UTF_8)
}
