package com.example.livetv.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.example.livetv.playback.FrameRate
import com.example.livetv.playback.StreamMonitor
import com.example.livetv.settings.SettingsStore
import java.util.Locale

/** The full-screen player's picture and network tuning: frame rate matching, retries and the stream info box. */
@UnstableApi
object StreamTuning {

    /** Switches the TV to the refresh rate that suits [fps]. The screen blinks once when it has to change. */
    fun matchFrameRate(activity: Activity, fps: Float, player: ExoPlayer? = null, onPause: () -> Unit = {}) {
        if (!SettingsStore(activity).getBool("pb_afr", true)) { releaseFrameRate(activity); return }
        @Suppress("DEPRECATION")
        val display = activity.windowManager.defaultDisplay ?: return
        val now = display.mode
        val same = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val best = FrameRate.bestMode(fps, same.map { it.modeId to it.refreshRate }) ?: return
        if (best == now.modeId && activity.window.attributes.preferredDisplayModeId == best) return
        android.util.Log.i("SlothStream", "content ${"%.3f".format(Locale.US, fps)} fps: screen " +
            "${"%.2f".format(Locale.US, now.refreshRate)} -> ${"%.2f".format(Locale.US, same.first { it.modeId == best }.refreshRate)} Hz")
        fun switch() { activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = best } }
        // Dolby and DTS sound go straight to the TV or receiver, and a screen switch breaks that link mid-play.
        // So the sound is let go first, and play carries on from the same place once the screen has settled.
        if (player == null || best == now.modeId || player.audioFormat?.sampleMimeType !in PASSED_THROUGH) { switch(); return }
        onPause()
        player.stop()
        switch()
        activity.window.decorView.postDelayed({
            if (!activity.isDestroyed && player.playbackState == androidx.media3.common.Player.STATE_IDLE && player.mediaItemCount > 0)
                player.prepare()
        }, 2_000)
    }

    private val PASSED_THROUGH = setOf("audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/vnd.dts", "audio/vnd.dts.hd", "audio/true-hd")

    /**
     * Call before a new picture starts. A screen left slow (24, 25 or 50 Hz for the last one) draws only some of a
     * faster picture, which then cannot be measured and stays jerky: so it goes back to normal speed first.
     */
    fun beforeNewStream(activity: Activity) {
        @Suppress("DEPRECATION")
        val rate = activity.windowManager.defaultDisplay?.mode?.refreshRate ?: return
        if (rate < 59f) releaseFrameRate(activity)
    }

    /** Hands the screen back to its normal mode. */
    fun releaseFrameRate(activity: Activity) {
        if (activity.window.attributes.preferredDisplayModeId != 0)
            activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 }
    }

    /** Keeps trying a dropped connection for longer once a stream has been playing (a dead channel still fails fast). */
    class Patience(private val playing: () -> Boolean) : DefaultLoadErrorHandlingPolicy() {
        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
            if (playing()) 6 else super.getMinimumLoadableRetryCount(dataType)
    }

    /** The "Stream info" box, top left of the picture. */
    class InfoBox(private val activity: Activity, private val over: View) {
        private var view: TextView? = null

        fun hide() { view?.visibility = View.GONE }

        fun show(player: ExoPlayer, monitor: StreamMonitor) {
            val box = view ?: TextView(activity).also { t ->
                val d = activity.resources.displayMetrics.density
                t.setTextColor(Color.WHITE)
                t.textSize = 13f
                t.setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
                t.background = GradientDrawable().apply { setColor(0xB0000000.toInt()); cornerRadius = 8 * d }
                val root = over.parent as ViewGroup
                root.addView(t, root.indexOfChild(over) + 1, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                    setMargins((20 * d).toInt(), (20 * d).toInt(), 0, 0)
                })
                view = t
            }
            box.text = text(player, monitor)
            box.visibility = View.VISIBLE
        }

        private fun text(p: ExoPlayer, m: StreamMonitor): String {
            fun f(v: Float, places: Int = 2) = String.format(Locale.US, "%.${places}f", v).trimEnd('0').trimEnd('.')
            val video = p.videoFormat
            val audio = p.audioFormat
            @Suppress("DEPRECATION")
            val hz = activity.windowManager.defaultDisplay.mode.refreshRate
            val size = p.videoSize.takeIf { it.width > 0 }?.let { "${it.width} × ${it.height}" } ?: "-"
            val rate = m.fps?.let { "${f(it, 3)} fps" } ?: "measuring"
            val bits = video?.bitrate?.takeIf { it > 0 }?.let { "  •  ${f(it / 1_000_000f, 1)} Mbit/s" }.orEmpty()
            val behind = p.currentLiveOffset.takeIf { it != C.TIME_UNSET }?.let { "  •  ${it / 1000} s behind live" }.orEmpty()
            return listOf(
                "Picture: $size  •  $rate  •  ${video?.sampleMimeType?.substringAfter('/') ?: "-"}$bits",
                "Sound: ${audio?.sampleMimeType?.substringAfter('/') ?: "-"}" +
                    (audio?.channelCount?.takeIf { it > 0 }?.let { "  •  $it channels" }.orEmpty()),
                "Screen: ${f(hz)} Hz",
                "Buffer: ${f(p.totalBufferedDuration / 1000f, 1)} s ahead$behind",
                "Stopped to load: ${m.stalls} time${if (m.stalls == 1) "" else "s"} (${f(m.stalledMs / 1000f, 1)} s)" +
                    "  •  Dropped pictures: ${m.dropped}",
                "Started in: " + if (m.startedInMs < 0) "-" else "${f(m.startedInMs / 1000f, 1)} s"
            ).joinToString("\n")
        }
    }
}
