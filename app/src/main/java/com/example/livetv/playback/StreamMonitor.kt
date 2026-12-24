package com.example.livetv.playback

import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener

/**
 * Watches the stream playing full screen: how long it took to start, how often it stopped to load, how many
 * pictures were dropped, and its real frame rate ([onFrameRate], once per stream, on the main thread).
 */
@UnstableApi
class StreamMonitor(private val onFrameRate: (Float) -> Unit) : AnalyticsListener, VideoFrameMetadataListener {

    var startedInMs = -1L; private set
    var stalls = 0; private set
    var stalledMs = 0L; private set
    var dropped = 0; private set
    var fps: Float? = null; private set
    /** True once the picture has played (a later stop is a freeze, not a slow start). */
    var hasPlayed = false; private set

    private var askedAt = 0L
    private var stallStart = 0L
    private var skipping = false
    private val main = Handler(Looper.getMainLooper())

    // filled on the player's own thread
    private val times = LongArray(SAMPLE)
    private var seen = 0
    @Volatile private var stream = 0

    fun attach(player: ExoPlayer) {
        player.addAnalyticsListener(this)
        player.setVideoFrameMetadataListener(this)
    }

    /** A new stream is being opened. */
    fun reset() {
        startedInMs = -1; stalls = 0; stalledMs = 0; dropped = 0; fps = null; hasPlayed = false
        stallStart = 0
        skipping = false
        askedAt = SystemClock.elapsedRealtime()
        synchronized(times) { stream++; seen = 0 }
    }

    fun onState(state: Int, playWhenReady: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (state == Player.STATE_BUFFERING && hasPlayed && playWhenReady && !skipping && stallStart == 0L) {
            stalls++; stallStart = now
            android.util.Log.i("SlothStream", "stopped to load (number $stalls)")
        }
        if (state == Player.STATE_READY) {
            if (stallStart != 0L) {
                stalledMs += now - stallStart
                android.util.Log.i("SlothStream", "playing again after ${now - stallStart} ms")
                stallStart = 0
            }
            hasPlayed = true
            skipping = false
        }
    }

    /** The viewer skipped: the loading that follows is not the stream stopping. */
    fun onSkip() { skipping = true }

    fun onFirstPicture() {
        if (startedInMs < 0) {
            startedInMs = SystemClock.elapsedRealtime() - askedAt
            android.util.Log.i("SlothStream", "first picture after $startedInMs ms")
        }
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        dropped += droppedFrames
    }

    override fun onVideoFrameAboutToBeRendered(
        presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?
    ) {
        val sample: LongArray
        val of: Int
        synchronized(times) {
            val at = seen++ - SKIP                              // the first pictures arrive unevenly
            if (at < 0 || at >= SAMPLE) return
            times[at] = presentationTimeUs
            if (at < SAMPLE - 1) return
            sample = times.copyOf(); of = stream
        }
        val measured = FrameRate.measure(sample) ?: run { synchronized(times) { if (of == stream) seen = 0 }; return }
        main.post { if (of == stream) { fps = measured; onFrameRate(measured) } }
    }

    private companion object { const val SKIP = 12; const val SAMPLE = 120 }
}
