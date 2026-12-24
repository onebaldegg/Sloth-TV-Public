package com.example.livetv.ui

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import com.example.livetv.data.ChannelPrefs
import com.example.livetv.settings.SettingsStore

/** Settings > Playback and General > User-Agent, as the players need them. */
@UnstableApi
object PlaybackSettings {

    /** The channel's own User-Agent if it has one, otherwise the one chosen in Settings (null = the player's own). */
    fun userAgent(ctx: Context, channelAgent: String?): String? = channelAgent?.takeIf { it.isNotBlank() }
        ?: when (SettingsStore(ctx).getString("gen_user_agent", "default")) {
            "vlc" -> "VLC/3.0.20 LibVLC/3.0.20"
            "exoplayer" -> "ExoPlayer"
            else -> null
        }

    /** Small starts faster; large rides out a shaky connection. */
    fun loadControl(ctx: Context): DefaultLoadControl = when (SettingsStore(ctx).getString("pb_buffer", "normal")) {
        "small" -> DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 30_000, 1_000, 2_000).build()
        "large" -> DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 120_000, 3_000, 6_000).build()
        else -> DefaultLoadControl.Builder().build()
    }

    /** Settings > Playback > Live position. */
    fun closest(ctx: Context) = SettingsStore(ctx).getString("pb_live_position", "closest") == "closest"

    fun softwareVideo(ctx: Context, url: String) =
        ChannelPrefs.softwareVideo(ctx, url) || SettingsStore(ctx).getString("pb_video_decoder", "hardware") == "software"

    fun softwareAudio(ctx: Context, url: String) =
        ChannelPrefs.softwareAudio(ctx, url) || SettingsStore(ctx).getString("pb_audio_decoder", "hardware") == "software"
}
