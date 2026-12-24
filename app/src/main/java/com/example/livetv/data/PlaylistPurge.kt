package com.example.livetv.data

import android.content.Context
import com.example.livetv.auth.AccountType
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.playback.LastChannelStore
import com.example.livetv.playback.RecentChannelsStore
import com.example.livetv.recording.RecordingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Everything that points at a playlist that is about to be deleted goes with it: recordings, series rules and reminders
 * planned on its channels, the channel the app would resume, the recent channels, and its saved channel list. Run it
 * before the playlist is removed (its channels are looked up from the saved guide). Logging out does not call it:
 * the playlists stay saved then.
 */
object PlaylistPurge {

    suspend fun run(context: Context, removed: Playlist) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val all = PlaylistStore.all(app)
        val accounts = all.map { it.account }.filter { it.type == AccountType.XTREAM }
        // Two saved logins can share a server and user name: the other one's plans must stay.
        val shared = all.any { it.id != removed.id && it.account.key == removed.account.key }

        // The channels of this playlist: from the loaded guide, and from the saved copy (a switched-off or not yet loaded
        // playlist is not in the loaded guide).
        val urls = HashSet<String>()
        GuideHolder.guide?.channels?.forEach { if (it.playlistId == removed.id) urls += it.streamUrl }
        runCatching { GuideCache.load(app, removed.id)?.guide?.channels?.forEach { urls += it.streamUrl } }

        val mine: (String) -> Boolean = { url ->
            url in urls || (!shared && removed.account.type == AccountType.XTREAM &&
                AccountMatch.of(url, accounts)?.key == removed.account.key)
        }
        runCatching { RecordingManager(app).forgetWhere(mine) }
        runCatching { LastChannelStore(app).let { s -> s.load()?.let { if (mine(it.url)) s.clear() } } }
        runCatching { RecentChannelsStore(app).removeWhere(mine) }
        if (!shared) runCatching { AppDatabase.get(app).channelDao().clearAccount(removed.account.key) }
    }
}
