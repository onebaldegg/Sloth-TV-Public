package com.example.livetv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.livetv.model.Channel
import com.example.livetv.recording.Connections
import com.example.livetv.recording.RecordingService
import com.example.livetv.settings.SettingsStore

/**
 * The next stream to try when one fails, for full screen, multiview and recordings alike. Nothing is offered
 * when the setting is off, the TV has no network, or after [MAX] backups for the same channel.
 */
object BackupFinder {

    const val MAX = 3

    private fun online(context: Context): Boolean {
        val net = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val now = net.getNetworkCapabilities(net.activeNetwork ?: return false) ?: return false
        return now.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Another stream of the channel the user chose ([original], shown as [title]), not among [tried] (which holds
     * the original too). Blocked channels are never offered.
     */
    fun next(context: Context, original: String, title: String?, tried: Set<String>, own: String? = null): Channel? {
        if (tried.size > MAX || !SettingsStore(context).getBool("pb_backup", true) || !online(context)) return null
        val guide = GuideHolder.guide ?: return null
        val names = ChannelOverrides.get(context)
        // The stream may have left the playlist since it was saved: then go by its title.
        val failed = guide.channels.firstOrNull { it.streamUrl == original }
            ?: Channel(null, title ?: return null, null, null, original)
        // Not from a subscription whose connections recordings are using ([own]: the recording asking).
        val login = Connections.logins(context)
        val busy = RecordingService.sources(own).mapNotNull(login).groupingBy { it }.eachCount()
        fun free(url: String) = login(url).let { k -> (busy[k] ?: 0) == 0 || busy[k]!! < Connections.limit(context, k) }
        return BackupStreams.candidates(guide.channels, failed) { names.name(it) }
            .firstOrNull { it.streamUrl !in tried && !ChannelPrefs.needsPin(context, it.streamUrl) && free(it.streamUrl) }
    }
}
