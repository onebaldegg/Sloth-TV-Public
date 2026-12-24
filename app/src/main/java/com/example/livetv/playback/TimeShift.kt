package com.example.livetv.playback

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.example.livetv.recording.RecordingStorage
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Live rewind. This fetches the live stream itself (still one connection), keeps the last [keepSeconds] on the
 * drive, and the player plays from that copy through [Factory]. Closing it deletes the copy.
 */
@UnstableApi
class TimeShift private constructor(
    private val source: String, private val userAgent: String, private val dir: File, private val keepSeconds: Int,
    private val cushion: Int                       // pieces of video to hold in hand
) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true).build()
    private val lock = Object()
    private val saved = ArrayList<HlsList.Saved>()
    private var jumpsBefore = 0
    private var target = 6
    private var nextNumber = 0L
    private var lastSequence = -1L
    private val follower = LineFollower(cushion + 1)
    private var failure: String? = null
    @Volatile private var closed = false
    @Volatile private var call: Call? = null

    private val worker = Thread({ run() }, "SlothTV-rewind")

    private fun file(number: Long) = File(dir, "p$number.ts")

    private fun get(url: String, max: Long): Pair<String, ByteArray> {
        val c = http.newCall(Request.Builder().url(url).header("User-Agent", userAgent).build())
        call = c
        c.execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            // relative addresses count from where the server sent us, not from where we asked
            return r.request.url.toString() to BoundedBody.bytes(r.body, max)
        }
    }

    private fun run() {
        var playlist = source
        var failures = 0
        // copies left by the previous channel, or by a time the app was closed while playing
        dir.parentFile?.listFiles()?.forEach { if (it != dir) it.deleteRecursively() }
        try {
            while (!closed) {
                var got = 0
                try {
                    var (base, body) = get(playlist, BoundedBody.PLAYLIST_MAX)
                    // Stay with the server that answered: asking the first address again can reach the other one.
                    if (base != playlist) {
                        android.util.Log.i("SlothRewind", "staying with one server (redirected: ${base.toHttpUrl().host != playlist.toHttpUrl().host})")
                        playlist = base
                    }
                    var text = String(body)
                    if (text.contains("#EXT-X-STREAM-INF")) {
                        // only the picture and sound are kept, so captions of their own would be lost
                        if (HlsList.separateCaptions(text)) return fail("separate captions")
                        val variant = HlsList.bestVariant(text) ?: return fail("separate sound")
                        playlist = base.toHttpUrl().resolve(variant).toString()
                        val again = get(playlist, BoundedBody.PLAYLIST_MAX); base = again.first; text = String(again.second)
                    }
                    val live = HlsList.parse(text)
                    if (!live.supported || live.ended) {
                        // A stream that never worked this way gives up; one that was playing treats it as a missed poll.
                        if (synchronized(lock) { saved.isEmpty() }) return fail("not a plain live stream")
                        throw IOException("playlist not usable")
                    }
                    synchronized(lock) { target = live.target }
                    // first time round, start near the live edge; after that, only what is new
                    val pick = follower.pick(live.pieces.first().sequence, live.pieces.size)
                    var jumped = pick.jumped
                    val fresh = live.pieces.drop(pick.from)
                    for (piece in fresh) {
                        if (closed) return
                        val bytes = get(base.toHttpUrl().resolve(piece.uri).toString(), BoundedBody.PIECE_MAX).second
                        val gap = lastSequence >= 0 && !jumped && piece.sequence != lastSequence + 1
                        val number = nextNumber++
                        file(number).writeBytes(bytes)
                        lastSequence = piece.sequence
                        synchronized(lock) {
                            saved += HlsList.Saved(number, piece.seconds, piece.discontinuity || gap || jumped)
                            trim()
                            lock.notifyAll()
                        }
                        jumped = false
                        got++
                    }
                    failures = 0
                } catch (e: IOException) {
                    if (closed) return
                    if (playlist != source && failures >= 1) playlist = source        // that server stopped answering
                    if (++failures >= 3 && synchronized(lock) { saved.isEmpty() }) return fail(e.message ?: "no answer")
                }
                Thread.sleep(if (got > 0) (target * 500L).coerceIn(500L, 2000L) else 800L)      // fetch new video promptly
            }
        } catch (e: InterruptedException) {
            // closing
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            fail("the stream sent too much data")       // playing goes on the ordinary way
        }
    }

    private fun fail(why: String) {
        android.util.Log.i("SlothRewind", "not available: $why")
        synchronized(lock) { failure = why; lock.notifyAll() }
    }

    private fun trim() {
        var total = saved.sumOf { it.seconds }
        while (saved.size > 3 && (total > keepSeconds || RecordingStorage.freeBytes(File(dir, "x")) < SPARE_BYTES)) {
            val old = saved.removeAt(0)
            total -= old.seconds
            if (old.discontinuity) jumpsBefore++
            file(old.number).delete()
        }
    }

    /** The playlist the player reads; waits for the first pieces. */
    private fun playlist(): ByteArray {
        synchronized(lock) {
            val until = System.currentTimeMillis() + 20_000
            // Start only with a cushion: playing one piece alone runs dry before the next one arrives.
            while (saved.size < cushion && failure == null && !closed && System.currentTimeMillis() < until) lock.wait(250)
            if (saved.isEmpty()) throw IOException("Live rewind: ${failure ?: "no video yet"}")
            val piece = saved.takeLast(6).map { it.seconds }.average()
            return HlsList.write(target, saved, jumpsBefore, cushion * piece + 2) { "$SCHEME://piece/$it.ts" }.toByteArray()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        call?.cancel()
        worker.interrupt()
        synchronized(lock) { lock.notifyAll() }
        Thread({ runCatching { worker.join(3000) }; dir.deleteRecursively() }, "SlothTV-rewind-clean").start()
    }

    /** Hands the player the playlist and the saved pieces. */
    inner class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = object : BaseDataSource(false) {
            private var opened: Uri? = null
            private var bytes: ByteArray? = null
            private var piece: RandomAccessFile? = null
            private var at = 0
            private var left = 0L

            override fun open(dataSpec: DataSpec): Long {
                transferInitializing(dataSpec)
                opened = dataSpec.uri
                val length: Long
                if (dataSpec.uri.host == "piece") {
                    val number = dataSpec.uri.lastPathSegment!!.substringBefore('.').toLong()
                    val f = RandomAccessFile(file(number), "r")
                    f.seek(dataSpec.position)
                    piece = f
                    length = f.length() - dataSpec.position
                } else {
                    val all = playlist()
                    bytes = all
                    at = dataSpec.position.toInt()
                    length = (all.size - at).toLong()
                }
                left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) length else dataSpec.length
                transferStarted(dataSpec)
                return left
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (left <= 0) return C.RESULT_END_OF_INPUT
                val want = minOf(length.toLong(), left).toInt()
                val n = piece?.read(buffer, offset, want) ?: bytes!!.let {
                    System.arraycopy(it, at, buffer, offset, want); at += want; want
                }
                if (n < 0) return C.RESULT_END_OF_INPUT
                left -= n
                bytesTransferred(n)
                return n
            }

            override fun getUri(): Uri? = opened

            override fun close() {
                piece?.close(); piece = null; bytes = null
                if (opened != null) { opened = null; transferEnded() }
            }
        }
    }

    companion object {
        private const val SCHEME = "slothrewind"
        const val ADDRESS = "$SCHEME://live/index.m3u8"
        private const val SPARE_BYTES = 1_500_000_000L

        /**
         * Starts keeping [url] (a live .m3u8 stream), on the recording drive when there is one. Without a drive a
         * shorter stretch is kept on the TV itself. Null when there is no room.
         */
        fun start(context: Context, url: String, userAgent: String, cushion: Int): TimeShift? {
            val drive = runCatching { RecordingStorage.chosen(context) }.getOrNull()
            val driveFile = drive?.let { runCatching { RecordingStorage.newFile(context, "rewind", reserve = false) }.getOrNull() }
            val onDrive = driveFile?.parentFile
            val base = File(onDrive ?: context.cacheDir, ".rewind")
            // anything left from before is cleared by the worker, not here: this runs while the channel changes
            val dir = File(base, System.currentTimeMillis().toString())
            if (!dir.mkdirs()) return null
            val free = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0L)
            if (free < SPARE_BYTES + 200_000_000L) { dir.delete(); return null }
            return TimeShift(url, userAgent, dir, if (onDrive != null) 30 * 60 else 10 * 60, cushion).also { it.worker.start() }
        }
    }
}
