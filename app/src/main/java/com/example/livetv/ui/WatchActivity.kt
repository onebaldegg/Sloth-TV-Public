package com.example.livetv.ui

import android.app.PictureInPictureParams
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.widget.Toast
import com.example.livetv.auth.CredentialStore
import com.example.livetv.settings.SettingsStore
import androidx.media3.ui.PlayerView
import com.example.livetv.R
import com.example.livetv.playback.StreamMonitor
import com.example.livetv.playback.LastChannelStore
import com.example.livetv.recording.RecordingService

/**
 * Full-screen playback on Media3/ExoPlayer, with the M3 polish:
 *   • Auto frame-rate: tells the Shield to switch HDMI output to the content's
 *     real frame rate (23.976/24/25/50/60 Hz) to kill judder.
 *   • Live pause/resume: play-pause toggles the live stream (buffer permitting).
 *   • Picture-in-Picture: shrink to a corner while you browse, with the right
 *     aspect ratio taken from the video.
 */
@UnstableApi
class WatchActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private var player: ExoPlayer? = null
    private var videoSize: VideoSize = VideoSize.UNKNOWN
    private var waitingForConnection = false      // a recording has the connection this channel would need

    private val connectionWatch: () -> Unit = { yieldToRecordings() }

    private fun showBusy(url: String) {
        waitingForConnection = true
        showStreamMessage(com.example.livetv.recording.Connections.busyMessage(this, url))
    }

    /** Recordings come first: let go of the stream when they need its connection, and pick it up again after. */
    private fun yieldToRecordings() {
        if (!::playerView.isInitialized) return
        val url = currentUrl() ?: return
        val taken = com.example.livetv.recording.Connections.takenByRecordings(this, url)
        if (taken && player != null) {
            releasePlayer()
            showBusy(url)
        } else if (!taken && waitingForConnection) {
            waitingForConnection = false
            showStreamMessage(null)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) beginPlayback()
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_USER_AGENT = "extra_user_agent"
        const val EXTRA_IS_VOD = "extra_is_vod"          // a movie/episode, not a live channel
        const val EXTRA_VOD_MODE = "extra_vod_mode"      // which on-demand list to return to
        const val EXTRA_REC_CHANNEL = "extra_rec_channel"   // channel a recording came from
        const val EXTRA_REC_STARTED = "extra_rec_started"   // when it was recorded

        @Volatile private var instance: WatchActivity? = null
        @Volatile private var guideRequested = false
        @Volatile private var alarmsRestored = false
        private var updateChecked = false

        /** Change channel behind the open guide without closing it. */
        fun tuneInPlace(url: String, title: String?, userAgent: String?) { instance?.tuneTo(url, title, userAgent) }

        fun forgetGuide() { guideRequested = false }

        private const val EXTRA_CLEAR_ONLY = "extra_clear_only"
        private const val STALL_MS = 20_000L             // no picture yet
        private const val FREEZE_MS = 10_000L            // it was playing and stopped
        private const val RETRIES = 5

        /** Close every overlay on top of the player (menu, guide, settings…) and show only the channel. */
        fun clearOverlays(context: android.content.Context) {
            context.startActivity(
                Intent(context, WatchActivity::class.java)
                    .putExtra(EXTRA_CLEAR_ONLY, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from an overlay that released us: pick the channel back up.
        if (::playerView.isInitialized && player == null) beginPlayback()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !::playerView.isInitialized) return
        // The setup guide goes first; a waiting update is asked about after it closes (never two menus at once).
        if (SetupGuide.takePending(this))
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_SETUP, true))
        else offerUpdate()
    }

    /** A newer version found at start, asked about once the player is in front. */
    private var pendingUpdate: com.example.livetv.update.Updater.Update? = null

    private fun offerUpdate() {
        val update = pendingUpdate ?: return
        if (!hasWindowFocus() || isInPictureInPictureMode) return
        pendingUpdate = null
        UpdateUi.offer(this, update)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        com.example.livetv.recording.RecordingService.listeners.remove(connectionWatch)
        super.onDestroy()
    }

    // ---- a stream that fails: retry a few times, then say so instead of leaving a black screen ----
    private var playRetries = 0
    private var failedUrl: String? = null

    private fun onStreamError(error: androidx.media3.common.PlaybackException) {
        val p = player ?: return
        val url = currentUrl() ?: return
        // Fell too far behind a live stream: jump back to "now". Normal on live TV, so no message.
        if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition(); p.prepare(); return
        }
        // Live rewind could not handle this stream: play it the ordinary way.
        if (shift != null && !monitor.hasPlayed) {
            noRewind += url
            switchStream()
            return
        }
        if (failedUrl != url) { failedUrl = url; playRetries = 0 }
        // One quick retry first; after that another stream of the same channel beats waiting.
        if (playRetries >= 1 && switchToBackup(url)) return
        if (playRetries < RETRIES) {
            playRetries++
            showStreamMessage("Connection problem. Trying again ($playRetries of $RETRIES)...")
            val wait = longArrayOf(1_000, 2_000, 4_000, 6_000, 8_000)[playRetries - 1]
            playerView.postDelayed({ if (player === p && currentUrl() == url) p.prepare() }, wait)
        } else {
            showStreamMessage(if (isVod()) "This could not be played. Press Back."
                else "This channel is not responding.\nPress Up or Down for another channel, or OK for the menu.")
        }
    }

    // ---- backup streams ----

    /** [url] is playing in place of [original], which stopped working. [listed]: still in a playlist. */
    private class StandIn(val original: String, val title: String?, val listed: Boolean) {
        var url = original
        val tried = hashSetOf(original)
    }

    private var standIn: StandIn? = null

    /**
     * The channel the user chose: Up/Down, "previous", Favorite and the channel's name, block and hide go by it,
     * also while a backup stream stands in for it.
     */
    fun chosenUrl(): String? = standIn?.takeIf { it.url == currentUrl() && it.listed }?.original ?: currentUrl()

    /** Plays another stream of the failing channel, if there is one. Returns false when nothing was changed. */
    private fun switchToBackup(url: String): Boolean {
        if (isVod() || url != currentUrl()) return false
        val listed = com.example.livetv.data.GuideHolder.guide?.channels?.any { it.streamUrl == url } ?: return false
        // A stream that left the playlist is replaced by the one found: it also becomes the "last channel".
        val state = standIn?.takeIf { it.url == url } ?: StandIn(url, currentTitle(), listed)
        val next = com.example.livetv.data.BackupFinder.next(this, state.original, state.title, state.tried) ?: return false
        val names = com.example.livetv.data.ChannelOverrides.get(this)
        val playlist = com.example.livetv.data.PlaylistStore.get(this, next.playlistId)?.name
        toast("Channel not responding. Trying a backup" + (playlist?.let { " from $it" } ?: ""))
        state.tried += next.streamUrl
        state.url = next.streamUrl
        standIn = state
        android.util.Log.i("SlothBackup", "'${state.title}' not responding; trying '${names.name(next)}' (${playlist ?: "?"})")
        changeStream(next.streamUrl, names.name(next), next.userAgent)
        return true
    }

    /** A channel that stays without a picture (loading, or the server closed it) gets a backup too. */
    private val stallCheck = Runnable {
        val p = player ?: return@Runnable
        val stuck = p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_ENDED
        if (!stuck || !p.playWhenReady) return@Runnable
        val url = currentUrl() ?: return@Runnable
        // No other stream to move to: a frozen one is opened again, once.
        if (!switchToBackup(url) && monitor.hasPlayed && !reconnected) {
            reconnected = true
            p.stop(); p.seekToDefaultPosition(); p.prepare()
        }
    }
    private var reconnected = false

    private fun watchForStall(state: Int) {
        playerView.removeCallbacks(stallCheck)
        if (!isVod() && (state == Player.STATE_BUFFERING || state == Player.STATE_ENDED))
            playerView.postDelayed(stallCheck, if (monitor.hasPlayed) FREEZE_MS else STALL_MS)
    }

    /** A message that stays on the picture until it plays again or you change channel. */
    private var streamMessage: android.widget.TextView? = null

    private fun showStreamMessage(text: String?) {
        if (text == null) { streamMessage?.visibility = android.view.View.GONE; return }
        val view = streamMessage ?: android.widget.TextView(this).also { t ->
            t.setTextColor(android.graphics.Color.WHITE)
            t.textSize = 18f
            t.gravity = android.view.Gravity.CENTER
            val pad = (20 * resources.displayMetrics.density).toInt()
            t.setPadding(pad, pad / 2, pad, pad / 2)
            t.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xCC000000.toInt()); cornerRadius = pad / 2f
            }
            val root = playerView.parent as android.view.ViewGroup
            root.addView(t, root.indexOfChild(playerView) + 1,
                android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            streamMessage = t
        }
        view.text = text
        view.visibility = android.view.View.VISIBLE
    }

    private fun isCatchup() = intent.getStringExtra(EXTRA_VOD_MODE) == CatchupUi.MODE
    fun isCatchupPlayback() = isVod() && isCatchup()

    private fun goLive(next: CatchupUi.Onward.Live) {
        listOf(EXTRA_IS_VOD, EXTRA_VOD_MODE).forEach { intent.removeExtra(it) }
        tuneTo(next.url, next.name, intent.getStringExtra(EXTRA_USER_AGENT))
        note("Live")
    }

    /** Keys for the catch-up bar's "Live TV" button; null when the key is not for it. */
    private fun handleLiveButton(event: KeyEvent, isOk: Boolean, down: Boolean): Boolean? {
        val k = event.keyCode
        if (k == KeyEvent.KEYCODE_DPAD_UP) {
            if (down) { controls.showPlayback(); controls.selectLive(true) }
            return true
        }
        if (!controls.isPlaybackBar || !controls.liveSelected) return null
        if (isOk) {
            if (down) {
                swallowUpFor = k                       // the release must not open the live channel's menu
                controls.hide()
                CatchupUi.live(intent)?.let { goLive(it) }
            }
            return true
        }
        if (down) controls.selectLive(false)           // any other key moves off the button, then does its job
        return if (k == KeyEvent.KEYCODE_DPAD_DOWN) true else null
    }

    /** Catch-up reached the end of what it had: play what has aired since, or go to the live channel. */
    private fun catchupOnward() {
        if (!isCatchup()) return
        when (val next = CatchupUi.onward(this, intent) ?: return) {
            is CatchupUi.Onward.More -> {
                intent.putExtra(EXTRA_URL, next.url)
                controls.hide()
                switchStream()
            }
            is CatchupUi.Onward.Live -> goLive(next)
        }
    }

    /** Settings > Other > VOD > Autoplay next episode. */
    private fun playNextEpisode() {
        if (intent.getStringExtra(EXTRA_VOD_MODE) != VodActivity.MODE_SERIES) return
        if (!SettingsStore(this).getBool("vod_autoplay", true)) return
        val queue = VodActivity.episodeQueue
        val at = queue.indexOfFirst { it.first == currentUrl() }
        val next = if (at < 0) null else queue.getOrNull(at + 1)
        if (next == null) return
        releasePlayer()                        // saves this one as watched
        intent.putExtra(EXTRA_URL, next.first).putExtra(EXTRA_TITLE, next.second)
        controls.hide()
        toast("Next: ${next.second}")
        beginPlayback()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) = onStreamError(error)

        override fun onPlaybackStateChanged(playbackState: Int) {
            monitor.onState(playbackState, player?.playWhenReady == true)
            watchForStall(playbackState)
            if (playbackState == Player.STATE_READY) { playRetries = 0; reconnected = false; if (!noting) showStreamMessage(null) }
            if (playbackState == Player.STATE_ENDED && isVod()) playerView.post { if (isCatchup()) catchupOnward() else playNextEpisode() }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            // "Captions on" carries over to the next channel: pick its first caption track.
            applyCaptionRule()
        }
        override fun onVideoSizeChanged(size: VideoSize) {
            videoSize = size
        }
        override fun onRenderedFirstFrame() {
            monitor.onFirstPicture()
            if (::controls.isInitialized) controls.refreshBanner()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This is the launcher screen: not signed in yet → go to login first.
        if (!CredentialStore(this).isLoggedIn) {
            startActivity(Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            finish()
            return
        }
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.playerView)
        playerView.useController = false          // OK opens the menu overlay; transport bar comes next
        controls = PlayerControls(this, findViewById(R.id.controlsLayer))
        setUpTouch()
        instance = this
        com.example.livetv.recording.RecordingService.listeners.add(connectionWatch)
        if (!updateChecked) {
            updateChecked = true
            UpdateUi.checkQuietly(this) { pendingUpdate = it; offerUpdate() }
        }
        if (!alarmsRestored) {          // once per app start: alarms do not survive a force stop or an update
            alarmsRestored = true
            val app = applicationContext
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.example.livetv.recording.RecordingManager(app).rearmAll() }
                runCatching { com.example.livetv.reminder.Reminders.rearmAll(app) }
                runCatching { com.example.livetv.recording.Connections.refresh(app, force = true) }
                runCatching { com.example.livetv.data.Catchup.refresh(app) }
            }
        }
    }

    /** Tablet build: the video answers to touch (see TabletTouch). */
    private fun setUpTouch() {
        val surface = playerView.parent as android.view.View
        val touch = TabletTouch(surface,
            onTap = {
                when {
                    controls.isShowing -> controls.hide()
                    isVod() -> controls.showPlayback()
                    else -> controls.showQuick()
                }
            },
            onDoubleTap = { controls.showTransport() },
            onHold = { openMenu() },
            onSwipe = { dx, dy ->
                val p = player
                if (controls.isShowing) controls.hide()
                else if (isVod()) {
                    if (dx != 0 && p != null) {
                        monitor.onSkip()
                        p.seekTo((p.currentPosition + dx * 30_000L).coerceAtLeast(0))
                        controls.showPlayback()
                    }
                } else if (dy != 0) zap(dy) else previousChannel()
            })
        playerView.setOnTouchListener(touch)
        surface.setOnTouchListener(touch)
    }
    private var menuShownOnce = false

    override fun onStart() {
        super.onStart()
        watchVolume(true)
        if (!::playerView.isInitialized) return
        beginPlayback()
        com.example.livetv.data.GuideLoader.checkDueDetached(this)      // an update may have fallen due while away
        // Channel up/down needs the channel list: load it in the background once per launch.
        if (!guideRequested && com.example.livetv.data.GuideHolder.loadedAt == 0L) {
            guideRequested = true
            lifecycleScope.launch { runCatching { com.example.livetv.data.GuideLoader.load(this@WatchActivity) } }
        }
    }

    /** Called when the menu/guide/recordings picks a channel while we're already running. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_CLEAR_ONLY, false)) {
            // Just "clear the screen": keep the current channel and its intent untouched.
            if (::controls.isInitialized) controls.hide()
            return
        }
        setIntent(intent)
        standIn = null
        if (!::playerView.isInitialized) return
        switchStream()
    }

    /** Play the requested channel, else resume the last one (full screen), else open the menu. */
    private fun beginPlayback() {
        if (player != null) return
        var url = intent.getStringExtra(EXTRA_URL)
        if (url == null && SettingsStore(this).getBool("gen_last_channel", true)) {
            LastChannelStore(this).load()?.takeIf { !it.url.startsWith("file:") }?.let { last ->      // never resume a recording as a channel
                url = last.url
                intent.removeExtra(EXTRA_IS_VOD)             // the last channel is live TV, so the PIN check applies
                intent.removeExtra(EXTRA_VOD_MODE)
                intent.putExtra(EXTRA_URL, last.url)
                intent.putExtra(EXTRA_TITLE, last.title)
                intent.putExtra(EXTRA_USER_AGENT, last.userAgent)
            }
        }
        val u = url
        if (u == null) {
            if (!menuShownOnce) { menuShownOnce = true; openMenu() }
            return
        }
        if (!com.example.livetv.playback.PlaybackUrls.allowed(u, recording = isRecordingPlayback())) {
            toast("This channel's address can't be played here."); return
        }
        if (!isVod() && com.example.livetv.data.ChannelPrefs.needsPin(this, u) && unlockedUrl != u) { askUnlock(u); return }
        if (unlockedUrl != u) unlockedUrl = null
        if (!com.example.livetv.recording.Connections.takenByRecordings(this, u) && openExternally(u)) return
        // Only live channels become "last channel" / history; movies and episodes don't.
        if (!isVod() && standIn?.let { it.url == u && it.listed } != true) {
            LastChannelStore(this).save(u, intent.getStringExtra(EXTRA_TITLE), intent.getStringExtra(EXTRA_USER_AGENT))
            com.example.livetv.playback.RecentChannelsStore(this)
                .add(u, intent.getStringExtra(EXTRA_TITLE), intent.getStringExtra(EXTRA_USER_AGENT))
        }
        if (!isVod() || isCatchup()) {
            resumeKey = null
            startPlayback(u, intent.getStringExtra(EXTRA_USER_AGENT))
            if (isCatchup()) playerView.postDelayed({ if (isCatchup() && player != null) controls.showPlayback() }, 500)
            return
        }
        // A movie, episode or recording: carry on from where you stopped last time.
        val key = com.example.livetv.recording.RecordingMeta.key(u)
        val from = com.example.livetv.recording.RecordingMeta.resume(this, key)
        resumeKey = key
        startPlayback(u, intent.getStringExtra(EXTRA_USER_AGENT), from)
        playerView.removeCallbacks(resumeSaver)
        playerView.postDelayed(resumeSaver, 10_000)
        playerView.postDelayed({ if (isVod() && player != null) controls.showPlayback(resumedFrom = from) }, 500)
    }

    /** Menu overlay (main menu | groups | channels) over the live video. */
    fun openMenu(focusSearch: Boolean = false) {
        if (::controls.isInitialized) controls.hide()
        startActivity(Intent(this, MainActivity::class.java).putExtra("focus_search", focusSearch))
    }

    /** The AI assistant over the playing channel. */
    fun openAssistant() {
        if (::controls.isInitialized) controls.hide()
        startActivity(Intent(this, AssistantActivity::class.java))
    }

    /** Full-screen TV guide overlay on top of the playing channel. */
    fun openGuide() {
        if (::controls.isInitialized) controls.hide()
        startActivity(Intent(this, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_CURRENT_URL, CatchupUi.channelUrl(intent) ?: chosenUrl()))
    }

    // ---- host API used by PlayerControls ----
    fun exo(): ExoPlayer? = player
    fun currentUrl(): String? = intent.getStringExtra(EXTRA_URL)
    fun currentTitle(): String? = intent.getStringExtra(EXTRA_TITLE)
    fun currentChannel() = currentUrl()?.let { u ->
        com.example.livetv.data.GuideHolder.guide?.channels?.firstOrNull { it.streamUrl == u }
    }
    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    fun isRecording() = com.example.livetv.recording.RecordingService.isRecording(currentUrl())
    fun openSettings() {
        if (::controls.isInitialized) controls.hide()
        startActivity(Intent(this, SettingsActivity::class.java))
    }
    fun reloadStream() { releasePlayer(); beginPlayback() }

    /** Multiview, or picture-in-picture inside the app, starting with the channel on screen. */
    fun openMultiView(pip: Boolean) {
        val url = currentUrl()
        if (url == null || isVod()) { toast("Available while watching live TV"); return }
        val title = currentChannel()?.let { com.example.livetv.data.ChannelOverrides.get(this).name(it) } ?: currentTitle()
        val ua = intent.getStringExtra(EXTRA_USER_AGENT)
        if (::controls.isInitialized) controls.hide()
        releasePlayer()                       // one connection at a time: the new screen opens its own
        startActivity(MultiViewActivity.intent(this, url, title, ua, pip))
    }

    /** Switch channel in place (recent tiles / history). */
    fun tuneTo(url: String, title: String?, userAgent: String?) {
        standIn = null
        changeStream(url, title, userAgent)
    }

    private fun changeStream(url: String, title: String?, userAgent: String?) {
        // Every caller tunes to a live channel. A stale on-demand flag would skip the PIN check in beginPlayback.
        listOf(EXTRA_IS_VOD, EXTRA_VOD_MODE).forEach { intent.removeExtra(it) }
        CatchupUi.clear(intent)
        intent.putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_USER_AGENT, userAgent)
        controls.hide()
        switchStream()
    }

    // ---- changing channels keeps the same player when it can: building one takes time ----

    private var shift: com.example.livetv.playback.TimeShift? = null    // keeping the live stream for rewind
    private val noRewind = HashSet<String>()                            // streams it cannot handle

    private fun endRewind() {
        shift?.close()
        shift = null
    }

    private var noting = false                     // a short rewind note is up: the picture resuming must not clear it
    private val hideNote = Runnable { noting = false; showStreamMessage(null) }

    private fun note(text: String) {
        playerView.removeCallbacks(hideNote)
        showStreamMessage(text)
        noting = true
        playerView.postDelayed(hideNote, 2500)
    }

    /** Rewind and fast-forward on a live channel (the remote's own keys). */
    private fun handleLiveSeek(event: KeyEvent): Boolean? {
        val back = event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
        if (!back && event.keyCode != KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) return null
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val p = player ?: return true
        if (shift == null) { note("Rewind is not available on this channel"); return true }
        val size = when { event.repeatCount > 15 -> 60_000L; event.repeatCount > 5 -> 30_000L; else -> 10_000L }
        val length = p.duration.takeIf { it > 0 } ?: return true
        // where playing "live" sits: a little short of the newest video
        val edge = (length - (p.currentTimeline.takeIf { !it.isEmpty }
            ?.getWindow(p.currentMediaItemIndex, androidx.media3.common.Timeline.Window())?.defaultPositionMs
            ?.let { length - it } ?: 0L)).coerceIn(0L, length)
        val to = p.currentPosition + if (back) -size else size
        monitor.onSkip()
        if (!back && to >= edge) { p.seekToDefaultPosition(); p.playWhenReady = true; note("Live"); return true }
        val target = to.coerceIn(0L, length)
        p.seekTo(target)
        val behind = ((edge - target) / 1000).coerceAtLeast(0)
        note((if (back) "\u23EA  " else "\u23E9  ") + "%d:%02d behind live".format(behind / 60, behind % 60) +
            if (back && target == 0L) "  (as far back as it goes)" else "")
        return true
    }

    private var spare: ExoPlayer? = null
    private var playerSetup = ""                     // what the current player was built with
    private val monitor = StreamMonitor { fps -> matchScreen(fps) }
    private var infoBox: StreamTuning.InfoBox? = null

    private fun matchScreen(fps: Float) {
        // a released or replaced player must not be restarted: "spare" is one waiting to be reused
        StreamTuning.matchFrameRate(this, fps, player) { monitor.onSkip() }
    }

    private fun switchStream() {
        saveResume()
        showStreamMessage(null)
        playerView.removeCallbacks(resumeSaver)
        playerView.removeCallbacks(stallCheck)
        player?.let { p ->
            p.removeListener(playerListener)
            p.stop()                                  // closes the old connection straight away
            p.clearMediaItems()
            spare = p
        }
        player = null
        endRewind()
        beginPlayback()
        // Not taken up (locked channel, other player, no free connection): let it go.
        spare?.release(); spare = null
    }

    /** Refreshes the "Stream info" box every second while it is switched on. */
    private val infoTicker = object : Runnable {
        override fun run() {
            playerView.removeCallbacks(this)
            val p = player
            val wanted = SettingsStore(this@WatchActivity).getBool("pb_stream_info", false)
            if (p != null && wanted && !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode))
                (infoBox ?: StreamTuning.InfoBox(this@WatchActivity, playerView).also { infoBox = it }).show(p, monitor)
            else infoBox?.hide()
            if (p != null) playerView.postDelayed(this, 1000)
        }
    }

    fun refreshStreamInfo() { infoTicker.run() }

    private lateinit var controls: PlayerControls
    private var swallowUpFor = -1
    private var okHoldHandled = false

    // ---- channel changing from the D-pad ----

    /**
     * The channels Up/Down moves through, in the TV guide's order: those of the list the channel was picked
     * from (see [com.example.livetv.data.ZapScope]). If the playing channel is not in that list (a recent
     * channel or a SLOTH result, say), every visible channel instead, with the playing one kept so Up/Down
     * moves to its neighbours.
     */
    private fun zapList(favorites: Set<String>): List<com.example.livetv.model.Channel> {
        val g = com.example.livetv.data.GuideHolder.guide ?: return emptyList()
        val s = SettingsStore(this)
        val hidden = g.groups.filter { !s.getBool("grp_show::$it", true) }.toSet()
        val all = com.example.livetv.data.ChannelOrder.all(this, g).map { it.channel }
        val picked = com.example.livetv.data.ZapScope.selected(this)
        if (picked != null) {
            val list = com.example.livetv.data.ViewOrder.apply(this, picked,
                all.filter { GroupMenu.shows(picked, it, favorites, hidden) }) { it.streamUrl }
            if (list.any { it.streamUrl == chosenUrl() }) return list
        }
        return all.filter { (it.group ?: "Uncategorized") !in hidden || it.streamUrl == chosenUrl() }
    }

    /** +1 = channel up (the next one in the guide), −1 = channel down. Wraps at the ends. */
    private fun zap(delta: Int) {
        lifecycleScope.launch {
            val favorites = com.example.livetv.data.local.AppDatabase.get(this@WatchActivity)
                .favoriteDao().allUrls().toSet()
            val list = zapList(favorites)
            if (list.size == 1 && list[0].streamUrl == chosenUrl()) toast("This is the only channel in this list")
            else zapWithin(list, delta)
        }
    }

    private fun zapWithin(list: List<com.example.livetv.model.Channel>, delta: Int) {
        if (list.isEmpty()) { toast("Channel list is still loading…"); return }
        val idx = list.indexOfFirst { it.streamUrl == chosenUrl() }
        val next = if (idx < 0) list.first() else list[(idx + delta).mod(list.size)]
        val name = com.example.livetv.data.ChannelOverrides.get(this).name(next)
        tuneTo(next.streamUrl, name, next.userAgent)
        controls.showBanner()
    }

    /** Right = flip back to the channel you were watching before this one (press again to flip forward). */
    private fun previousChannel() {
        val prev = com.example.livetv.playback.RecentChannelsStore(this).all().firstOrNull { it.url != currentUrl() && it.url != chosenUrl() }
        if (prev == null) { toast("No previous channel yet"); return }
        tuneTo(prev.url, prev.title, prev.userAgent)
        controls.showBanner()
    }

    /**
     * Hold OK on a live channel (no guide needed) — or the transport bar's Record tile:
     *  • Record now until the program ends (+ the minutes set in Settings → Recordings; default 1)
     *  • Record now until a set time… (pick the end time from drop-down lists)
     */
    fun showRecordMenu() {
        val url = currentUrl() ?: return
        if (unlockedUrl == url) recordMenu() else PinDialog.guard(this, url) { recordMenu() }
    }

    private fun recordMenu() {
        if (::controls.isInitialized) controls.hide()
        val url = currentUrl() ?: return
        val title = currentTitle() ?: currentChannel()?.name ?: "Recording"
        // Not every channel is in the loaded guide (e.g. right after a cold start): build one from what's playing.
        val channel = currentChannel() ?: com.example.livetv.model.Channel(
            tvgId = null, name = title, logoUrl = null, group = null,
            streamUrl = url, userAgent = intent.getStringExtra(EXTRA_USER_AGENT))
        val program = currentChannel()?.let { com.example.livetv.data.GuideHolder.guide?.nowPlaying(it) }
        val post = RecordUi.postPadMinutes(this)

        val options = mutableListOf<Pair<String, () -> Unit>>()
        val svc = com.example.livetv.recording.RecordingService
        if (svc.isRecording(url)) {
            options += "Stop recording this channel" to { svc.stop(this, url); toast("Recording stopped") }
            if (svc.active) options += "Stop ALL recordings" to { svc.stop(this); toast("All recordings stopped") }
        } else {
            if (program != null) {
                options += "Record now until the program ends (+$post min)" to {
                    RecordUi.untilProgramEnd(this, channel, program.title, program.stopMillis)
                }
            }
            options += "Record now until a set time…" to {
                RecordUi.untilChosenTime(this, channel, program?.title ?: title, program?.stopMillis)
            }
        }
        AlertDialog.Builder(this).setTitle(program?.title ?: title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
    }

    private fun isVod() = intent.getBooleanExtra(EXTRA_IS_VOD, false)
    fun isPlayingVod() = isVod()

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** ◀ ▶ skip (holding skips further), OK or Play/Pause toggles. Each press shows the playback bar. */
    private fun handleVodKey(event: KeyEvent): Boolean? {
        val p = player ?: return null
        val k = event.keyCode
        val back = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_MEDIA_REWIND
        val forward = k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        val toggle = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        if (!back && !forward && !toggle) return null
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (toggle) {
            if (event.repeatCount == 0) p.playWhenReady = !p.playWhenReady
        } else {
            val size = when { event.repeatCount > 15 -> 60_000L; event.repeatCount > 5 -> 30_000L; else -> 10_000L }
            val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            monitor.onSkip()
            if (!back && isCatchup() && p.duration > 0 && p.currentPosition + size >= p.duration - 5_000) {
                catchupOnward()
                return true
            }
            p.seekTo((p.currentPosition + if (back) -size else size).coerceIn(0, dur))
        }
        controls.showPlayback()
        return true
    }

    // ---- mute, and captions while muted ----
    private var appMuted = false              // the Mute button in the bottom menu
    private var autoCaptions = false          // captions we switched on because the sound is off
    private var captionsDeclined = false      // chose "Off" by hand while muted: leave them off until unmuted

    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            applyCaptionRule()
            if (::controls.isInitialized) controls.refreshSound()
        }
    }

    private fun systemMuted(): Boolean {
        val am = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        return am.isStreamMute(android.media.AudioManager.STREAM_MUSIC) ||
            am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0
    }

    fun isMuted() = appMuted || systemMuted()

    /** Muted becomes unmuted (including the Shield's own mute), and the other way round. */
    fun toggleMute() {
        if (isMuted()) {
            appMuted = false
            if (systemMuted()) {
                val am = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0)
                if (systemMuted()) toast("The Shield's volume is at zero. Turn it up with the remote.")
            }
        } else appMuted = true
        player?.volume = if (appMuted) 0f else 1f
        applyCaptionRule()
    }

    fun declineCaptions() { autoCaptions = false; captionsDeclined = isMuted() }

    /** Captions show when you've turned them on, or while the sound is muted (if that option is on). */
    fun applyCaptionRule() {
        val p = player ?: return
        val s = SettingsStore(this)
        val muted = isMuted()
        if (!muted) captionsDeclined = false
        val forMute = muted && s.getBool("cc_when_muted", true) && !captionsDeclined
        val keepOn = s.getBool("cc_on", false)
        val tracks = p.currentTracks
        val showing = !p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) &&
            tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        if ((keepOn || forMute) && !showing) {
            val g = captionGroup(tracks) ?: return
            autoCaptions = !keepOn
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
        } else if (!keepOn && !forMute && autoCaptions) {
            autoCaptions = false
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        }
    }

    private fun captionGroup(tracks: androidx.media3.common.Tracks): androidx.media3.common.Tracks.Group? {
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isTrackSupported(0) }
        val choices = groups.map { g ->
            val f = g.getTrackFormat(0)
            val mime = if (f.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) f.codecs else f.sampleMimeType
            val builtIn = mime == MimeTypes.APPLICATION_CEA608 || mime == MimeTypes.APPLICATION_MP4CEA608 ||
                mime == MimeTypes.APPLICATION_CEA708
            com.example.livetv.playback.CaptionChoice.Track(
                guessed = builtIn && f.accessibilityChannel == androidx.media3.common.Format.NO_VALUE && f.language == null,
                separate = mime == MimeTypes.TEXT_VTT || mime == MimeTypes.APPLICATION_TTML,
                language = f.language)
        }
        return groups.getOrNull(com.example.livetv.playback.CaptionChoice.pick(choices, java.util.Locale.getDefault().language))
    }

    private fun watchVolume(on: Boolean) {
        runCatching {
            if (on) {
                val filter = android.content.IntentFilter().apply {
                    addAction("android.media.VOLUME_CHANGED_ACTION")
                    addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
                }
                androidx.core.content.ContextCompat.registerReceiver(this, volumeReceiver, filter,
                    androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            } else unregisterReceiver(volumeReceiver)
        }
    }

    // ---- blocked channels ----
    private var unlockedUrl: String? = null
    private var askingPin = false

    private fun askUnlock(url: String) {
        if (askingPin) return
        askingPin = true
        PinDialog.require(this, "This channel is locked. Enter your PIN to watch it.", onCancel = {
            askingPin = false
            unlockedUrl = null
            toast("Channel locked. Press Up or Down for another channel.")
        }) {
            askingPin = false
            unlockedUrl = url
            beginPlayback()
        }
    }

    // ---- external player ----
    private var sentExternally: String? = null

    /** Channel options > Use external player. Returns true when the item was handed to another app. */
    private fun openExternally(url: String): Boolean {
        val mode = SettingsStore(this).getString("ext_player", "never")
        if (!url.trim().lowercase().let { it.startsWith("http://") || it.startsWith("https://") } ||
            mode == "never" || (mode == "vod" && !isVod())) return false
        if (sentExternally == url) return false          // coming back from the other player: play it here
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*")
            .putExtra("title", this.intent.getStringExtra(EXTRA_TITLE))
        return try {
            startActivity(intent)
            sentExternally = url
            if (isVod()) listOf(EXTRA_URL, EXTRA_TITLE, EXTRA_USER_AGENT, EXTRA_IS_VOD, EXTRA_VOD_MODE).forEach { this.intent.removeExtra(it) }
            true
        } catch (e: android.content.ActivityNotFoundException) {
            toast("No other video player is installed, so Sloth TV is playing it")
            false
        }
    }

    // ---- display mode and caption style ----
    fun applyDisplayMode() {
        val url = currentUrl() ?: return
        val parent = playerView.parent as android.view.View
        val w = parent.width
        val h = parent.height
        if (w == 0 || h == 0) { parent.post { if (currentUrl() == url) applyDisplayMode() }; return }
        val mode = com.example.livetv.data.ChannelPrefs.displayMode(this, com.example.livetv.recording.RecordingMeta.key(url))
        var vw = w
        var vh = h
        var resize = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        val fill = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
        when (mode) {
            "full" -> resize = fill
            "zoom" -> resize = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            // A wide film sent inside a 16:9 picture: enlarge until its black bars are off screen.
            "zoom235" -> { vw = (w * 1.3225f).toInt(); vh = (h * 1.3225f).toInt() }
            "reduced" -> { vw = (w * 0.85f).toInt(); vh = (h * 0.85f).toInt() }
            "4_3" -> { vw = h * 4 / 3; resize = fill }
            "16_9" -> { vh = minOf(h, w * 9 / 16); vw = vh * 16 / 9; resize = fill }
            "235" -> { vh = (w / 2.35f).toInt(); resize = fill }
        }
        playerView.layoutParams = android.widget.FrameLayout.LayoutParams(vw, vh, android.view.Gravity.CENTER)
        playerView.resizeMode = resize
    }

    fun applyCaptionStyle() {
        val view = playerView.subtitleView ?: return
        val s = SettingsStore(this)
        val scale = when (s.getString("cc_size", "normal")) { "small" -> 0.75f; "large" -> 1.35f; "xlarge" -> 1.75f; else -> 1f }
        view.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        val style = s.getString("cc_style", "system")
        view.setApplyEmbeddedStyles(style == "system")
        view.setApplyEmbeddedFontSizes(false)
        if (style == "system") { view.setUserDefaultStyle(); return }
        val fg = if (style == "yellow") android.graphics.Color.YELLOW else android.graphics.Color.WHITE
        val boxed = style != "outline"
        view.setStyle(androidx.media3.ui.CaptionStyleCompat(
            fg, if (boxed) 0xD0000000.toInt() else 0, 0,
            if (boxed) androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE else androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK, null))
    }

    /** Before hiding the channel on screen, move to the next one. */
    fun zapAwayFromCurrent() = zap(+1)

    // ---- remembering where you stopped ----
    private var resumeKey: String? = null
    private val resumeSaver = object : Runnable {
        override fun run() {
            if (player?.isPlaying == true) saveResume()
            playerView.postDelayed(this, 10_000)
        }
    }

    private fun saveResume() {
        val key = resumeKey ?: return
        val p = player ?: return
        com.example.livetv.recording.RecordingMeta.saveResume(this, key, p.currentPosition, p.duration.coerceAtLeast(0))
    }

    fun playbackMeta(): com.example.livetv.recording.RecordingMeta.Meta? =
        resumeKey?.let { com.example.livetv.recording.RecordingMeta.load(this, it) }
    fun isRecordingPlayback() = isVod() && intent.getStringExtra(EXTRA_VOD_MODE) == "recordings"
    fun recordedChannel(): String? = intent.getStringExtra(EXTRA_REC_CHANNEL)
    fun recordedAt(): Long = intent.getLongExtra(EXTRA_REC_STARTED, 0L)

    /**
     * Remote keys: OK → quick bar, D-pad Down → transport bar (when nothing is showing).
     * While a bar is up, keys move focus between tiles; Up closes, Down on the quick bar
     * switches to the transport bar, Back closes.
     */
    private val holdOk = HoldOk()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::controls.isInitialized) return super.dispatchKeyEvent(event)
        if (controls.isMoving && controls.handleMoveKey(event)) return true
        if (controls.isShowing && holdOk.handle(event, currentFocus)) return true     // arrange a menu button
        val k = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (event.action == KeyEvent.ACTION_UP && k == swallowUpFor) { swallowUpFor = -1; return true }
        val isOk = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!isVod()) handleLiveSeek(event)?.let { return it }

        if (isVod() && (!controls.isShowing || controls.isPlaybackBar)) {
            // Movies, episodes and recordings: ◀ ▶ skip, OK pause/play, ▲ hides the bar, ▼ audio and subtitles.
            // In catch-up, ▲ goes to the "Live TV" button instead.
            if (isCatchup()) handleLiveButton(event, isOk, down)?.let { return it }
            handleVodKey(event)?.let { return it }
            if (k == KeyEvent.KEYCODE_DPAD_UP) { if (down) controls.hide(); return true }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) controls.showTransport(); return true }
        }
        if (!controls.isShowing && !isVod()) {
            // Live channel, nothing on screen: the D-pad is the channel changer.
            when (k) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) zap(+1); return true }       // channel up
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) zap(-1); return true }     // channel down
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) previousChannel(); return true }
            }
        }
        if (!controls.isShowing) {
            if (isOk) {
                // Tap OK → quick bar (on release). Hold OK → recording options for this channel.
                // A new press starts fresh: when a hold opens a menu, the menu gets the release, not us.
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) okHoldHandled = false
                when {
                    event.action == KeyEvent.ACTION_DOWN && event.repeatCount >= 1 && !okHoldHandled -> {
                        okHoldHandled = true; showRecordMenu()
                    }
                    event.action == KeyEvent.ACTION_UP -> {
                        if (okHoldHandled) okHoldHandled = false else controls.showQuick()
                    }
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) { swallowUpFor = k; controls.showTransport() }; return true }
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) controls.restartAutoHide()
        if (k == KeyEvent.KEYCODE_DPAD_UP) { if (down) controls.hide(); return true }
        if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) controls.showTransport(); return true }
        return super.dispatchKeyEvent(event)
    }

    /** Holding Back on the bare video just clears any bar; it must not count as an exit press. */
    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (::controls.isInitialized) controls.hide()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    private var lastBackAt = 0L

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::controls.isInitialized && (controls.isShowing || controls.isBanner)) { controls.hide(); return }
        if (isVod()) {
            // Leave the movie/episode: back to the live channel, with the on-demand list reopened.
            val mode = intent.getStringExtra(EXTRA_VOD_MODE)
            listOf(EXTRA_URL, EXTRA_TITLE, EXTRA_USER_AGENT, EXTRA_IS_VOD, EXTRA_VOD_MODE).forEach { intent.removeExtra(it) }
            CatchupUi.clear(intent)
            releasePlayer()
            beginPlayback()
            if (mode == "recordings") startActivity(Intent(this, RecordingsActivity::class.java))
            else if (mode != null && mode != CatchupUi.MODE) startActivity(Intent(this, VodActivity::class.java).putExtra(VodActivity.EXTRA_MODE, mode))
            return
        }
        val confirm = SettingsStore(this).getBool("gen_confirm_exit", true)
        val now = System.currentTimeMillis()
        if (!confirm || now - lastBackAt < 2000) {
            @Suppress("DEPRECATION") super.onBackPressed()
        } else {
            lastBackAt = now
            Toast.makeText(this, "Press Back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startPlayback(url: String, userAgent: String?, startAtMs: Long = 0L) {
        waitingForConnection = false
        if (com.example.livetv.recording.Connections.takenByRecordings(this, url)) { showBusy(url); return }
        val httpFactory = DefaultHttpDataSource.Factory().apply {
            setAllowCrossProtocolRedirects(true)
            PlaybackSettings.userAgent(this@WatchActivity, userAgent)?.let { setUserAgent(it) }
        }

        val mediaItem = MediaItem.fromUri(Uri.parse(url))
        // A recording is a file on the drive, not a web address: the default data source opens files and web addresses alike.
        val dataFactory: androidx.media3.datasource.DataSource.Factory = com.example.livetv.playback.PlaybackUrls.guard(
            androidx.media3.datasource.DefaultDataSource.Factory(this, httpFactory)) { isRecordingPlayback() }
        val patience = StreamTuning.Patience { monitor.hasPlayed && !isVod() }
        endRewind()
        val settings = SettingsStore(this)
        if (!isVod() && url.startsWith("http") && url.contains(".m3u8") && url !in noRewind &&
            settings.getBool("pb_rewind", true)) {
            shift = com.example.livetv.playback.TimeShift.start(this, url,
                PlaybackSettings.userAgent(this, userAgent) ?: androidx.media3.common.util.Util.getUserAgent(this, "SlothTV"),
                if (PlaybackSettings.closest(this)) 2 else 3)       // pieces held in hand
        }
        val rewinding = shift
        val source = if (rewinding != null) {
            val item = MediaItem.fromUri(com.example.livetv.playback.TimeShift.ADDRESS)
            HlsMediaSource.Factory(rewinding.Factory()).createMediaSource(item)
        } else if (url.contains(".m3u8")) {
            HlsMediaSource.Factory(dataFactory).setLoadErrorHandlingPolicy(patience)
                .createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dataFactory).setLoadErrorHandlingPolicy(patience).createMediaSource(mediaItem)
        }

        // Channel options > Audio / Video decoder: try the software decoders first when asked to.
        val softVideo = PlaybackSettings.softwareVideo(this, url)
        val softAudio = PlaybackSettings.softwareAudio(this, url)
        val renderers = androidx.media3.exoplayer.DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            // the device's own decoders first; FFmpeg (app/libs) only takes what they cannot play
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setMediaCodecSelector { mime, secure, tunneling ->
                val found = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                val soft = (softVideo && mime.startsWith("video/")) || (softAudio && mime.startsWith("audio/"))
                if (soft) found.sortedByDescending { it.softwareOnly } else found
            }

        val setup = "$softVideo $softAudio ${settings.getString("pb_buffer", "normal")} ${PlaybackSettings.closest(this)}"
        val kept = spare?.takeIf { setup == playerSetup }
        if (kept != null) spare = null
        playerSetup = setup
        val exo = kept?.apply {
            // choices made for the last channel (resolution, sound track, captions) do not carry over
            trackSelectionParameters = androidx.media3.common.TrackSelectionParameters.getDefaults(this@WatchActivity)
            volume = 1f
            setPlaybackSpeed(1f)
        } ?: ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
            .setLoadControl(PlaybackSettings.loadControl(this))
            // Extra distance from live is added only when a channel actually stops to load: 2 s each time.
            .setLivePlaybackSpeedControl(androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl.Builder()
                .setTargetLiveOffsetIncrementOnRebufferMs(2_000).build())
            .build()
            .also { monitor.attach(it) }
        StreamTuning.beforeNewStream(this)
        monitor.reset()
        reconnected = false
        playerView.player = exo
        exo.addListener(playerListener)
        if (appMuted) exo.volume = 0f
        autoCaptions = false
        applyCaptionStyle()
        applyDisplayMode()
        if (startAtMs > 0) exo.setMediaSource(source, startAtMs) else exo.setMediaSource(source)
        exo.playWhenReady = true
        exo.prepare()
        player = exo
        infoTicker.run()
    }

    // --- Live pause/resume ---
    private fun togglePlayPause() {
        val p = player ?: return
        p.playWhenReady = !p.playWhenReady
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { togglePlayPause(); true }
            KeyEvent.KEYCODE_MEDIA_RECORD -> { toggleRecord(); true }
            KeyEvent.KEYCODE_MENU -> { openSettings(); true }
            KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> { openAssistant(); true }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    /** Record the current channel to disk, or stop recording it. Recordings of other channels are not touched. */
    private fun toggleRecord() {
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        val channelName = intent.getStringExtra(EXTRA_TITLE) ?: "Recording"
        // named after the program on air; the channel only when the guide has nothing
        val title = currentChannel()?.let { com.example.livetv.data.GuideHolder.guide?.nowPlaying(it)?.title } ?: channelName
        val userAgent = intent.getStringExtra(EXTRA_USER_AGENT)
        val service = com.example.livetv.recording.RecordingService
        if (service.isRecording(url)) {
            service.stop(this, url)
            Toast.makeText(this, "Recording stopped", Toast.LENGTH_SHORT).show()
            return
        }
        // A blocked channel needs the PIN to record, unless it was just unlocked to watch.
        if (unlockedUrl == url) startRecording(url, title, channelName, userAgent)
        else PinDialog.guard(this, url) { startRecording(url, title, channelName, userAgent) }
    }

    private fun startRecording(url: String, title: String, channelName: String, userAgent: String?) {
        val service = com.example.livetv.recording.RecordingService
        lifecycleScope.launch {
            val manager = com.example.livetv.recording.RecordingManager(this@WatchActivity)
            if (!manager.canStartNow(url)) {
                Toast.makeText(this@WatchActivity, "No free connection: recordings are using them all", Toast.LENGTH_LONG).show()
                return@launch
            }
            val next = manager.nextClash(url)
            service.start(this@WatchActivity, url, title, channelName, userAgent)
            val warn = next?.let {
                ". Stop it before " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(it)) +
                    " or your next recording will be missed"
            }.orEmpty()
            Toast.makeText(this@WatchActivity, "Recording started$warn", Toast.LENGTH_LONG).show()
        }
    }

    // --- Picture-in-Picture ---
    /** Entering PiP when the user leaves (e.g. presses Home) keeps playback alive. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Only when "Switch to picture-in-picture mode on press Home" is on (it is off by default: Home closes playback).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && player?.isPlaying == true && !isVod() &&
            SettingsStore(this).getBool("gen_pip_home", false)) {
            enterPip()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun enterPip() {
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(pipAspectRatio())
            .build()
        try {
            enterPictureInPictureMode(params)
        } catch (e: IllegalStateException) {
            // Device doesn't support PiP in this state; ignore and stay full-screen.
        }
    }

    /** PiP requires an aspect ratio between ~0.42 and ~2.39; clamp to be safe. */
    private fun pipAspectRatio(): Rational {
        val w = videoSize.width.takeIf { it > 0 } ?: 16
        val h = videoSize.height.takeIf { it > 0 } ?: 9
        val ratio = w.toFloat() / h.toFloat()
        val clamped = ratio.coerceIn(0.42f, 2.39f)
        return Rational((clamped * 1000).toInt(), 1000)
    }


    override fun onStop() {
        super.onStop()
        unlockedUrl = null                 // leaving the player (Home, standby) locks the channel again
        watchVolume(false)
        appMuted = false
        if (!::playerView.isInitialized) return
        // In PiP we keep playing; only release when actually stopping.
        if (!(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode)) {
            releasePlayer()                    // also saves where you stopped
            if (isVod()) {
                // Leaving to the home screen ends playback: the bar and timer go away, and next time you get live TV.
                resumeKey = null
                if (::controls.isInitialized) controls.hide()
                listOf(EXTRA_URL, EXTRA_TITLE, EXTRA_USER_AGENT, EXTRA_IS_VOD, EXTRA_VOD_MODE).forEach { intent.removeExtra(it) }
                CatchupUi.clear(intent)
            }
        }
    }

    private fun releasePlayer() {
        saveResume()
        showStreamMessage(null)
        if (::playerView.isInitialized) { playerView.removeCallbacks(resumeSaver); playerView.removeCallbacks(stallCheck) }
        player?.removeListener(playerListener)
        player?.release()
        player = null
        spare?.release()
        spare = null
        infoBox?.hide()
        endRewind()
    }
}
