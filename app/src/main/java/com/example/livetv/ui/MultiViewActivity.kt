package com.example.livetv.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.example.livetv.R
import com.example.livetv.auth.AccountType
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.PlaylistStore
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Several live channels on one screen: Multiview (up to 4) and picture-in-picture (a main picture plus a small one).
 *
 * The highlighted screen is the one you hear; the D-pad moves the highlight. OK opens the screen's menu (add a screen,
 * full screen, change channel, remove). Channels are picked from the transparent TV guide on top of the pictures.
 * Every screen is a separate stream, so it counts as a separate connection on the subscription.
 */
@UnstableApi
class MultiViewActivity : AppCompatActivity() {

    private class Pane(val frame: FrameLayout, val view: PlayerView, val border: View, val tag: TextView, val message: TextView) {
        var url: String? = null
        var title: String = ""
        var userAgent: String? = null
        var player: ExoPlayer? = null
        var retries = 0
        var chosen: String? = null                  // what was picked for this screen; backups stand in for it
        var chosenTitle = ""
        val tried = HashSet<String>()
        var stall: Runnable? = null
    }

    private lateinit var root: FrameLayout
    private lateinit var banner: TextView
    private val panes = ArrayList<Pane>()          // in PiP mode: [0] = main picture, [1] = small window
    private var selected = 0
    private var pipMode = false
    private var pickingFor: Pane? = null           // the screen the guide is choosing a channel for
    private val allowed = HashMap<String, Int>()   // playlist id -> connections the subscription allows
    private val handler = Handler(Looper.getMainLooper())
    private val hideBanner = Runnable { banner.visibility = View.GONE }
    private var okDown = false
    private var lastBack = 0L

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pane = pickingFor
        pickingFor = null
        val data = result.data
        if (pane == null) return@registerForActivityResult
        if (result.resultCode == RESULT_OK && data != null) {
            val url = data.getStringExtra(WatchActivity.EXTRA_URL) ?: return@registerForActivityResult
            tune(pane, url, data.getStringExtra(WatchActivity.EXTRA_TITLE).orEmpty(), data.getStringExtra(WatchActivity.EXTRA_USER_AGENT))
            select(panes.indexOf(pane).coerceAtLeast(0))
            checkLimit(url)
        } else if (pane.url == null) {
            // Left the guide without choosing: take the empty screen away again.
            if (pipMode) {
                val keep = panes.firstOrNull { it.url != null }
                if (keep != null) exitTo(keep) else finish()
            } else remove(pane)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        supportActionBar?.hide()
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }
        banner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = dp(14).toFloat() }
        }
        root.addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })
        setContentView(root)
        root.requestFocus()

        pipMode = intent.getBooleanExtra(EXTRA_PIP, false)
        val url = intent.getStringExtra(WatchActivity.EXTRA_URL)
        if (url == null) { finish(); return }
        val title = intent.getStringExtra(WatchActivity.EXTRA_TITLE).orEmpty()
        val ua = intent.getStringExtra(WatchActivity.EXTRA_USER_AGENT)
        checkLimit(url)

        if (pipMode) {
            // The channel you were watching drops into the small window; the guide then picks the main picture.
            val main = addPane(surface = true)
            val small = addPane(surface = false)
            tune(small, url, title, ua)
            select(1)
            layoutPanes()
            root.post { openGuideFor(main) }
        } else {
            val first = addPane(surface = true)
            tune(first, url, title, ua)
            select(0)
            layoutPanes()
        }
    }

    // ---------------------------------------------------------------- panes

    private fun addPane(surface: Boolean): Pane {
        val frame = FrameLayout(this)
        val view = LayoutInflater.from(this).inflate(if (surface) R.layout.pane_surface else R.layout.pane_texture, frame, false) as PlayerView
        view.isFocusable = false
        view.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        frame.addView(view, FrameLayout.LayoutParams(-1, -1))
        val message = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        frame.addView(message, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        val border = View(this)
        frame.addView(border, FrameLayout.LayoutParams(-1, -1))
        val tag = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        frame.addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, dp(8), dp(8)) })
        val pane = Pane(frame, view, border, tag, message)
        // By touch: tap a screen to choose it; tap it again, or press and hold, for its menu.
        view.setOnClickListener { val i = panes.indexOf(pane); if (i == selected) menu() else { select(i); showBanner() } }
        view.setOnLongClickListener { select(panes.indexOf(pane)); menu(); true }
        panes += pane
        root.addView(frame, root.childCount - 1)          // keep the banner on top
        return pane
    }

    private fun tune(pane: Pane, url: String, title: String, userAgent: String?, isRetry: Boolean = false, isBackup: Boolean = false) {
        pane.player?.release()
        pane.stall?.let { handler.removeCallbacks(it) }
        pane.url = url; pane.title = title; pane.userAgent = userAgent
        if (!isRetry) pane.retries = 0
        if (!isRetry && !isBackup) {
            pane.chosen = url; pane.chosenTitle = title
            pane.tried.clear(); pane.tried += url
        }
        pane.message.text = ""
        if (com.example.livetv.recording.Connections.takenByRecordings(this, url, otherScreens(pane, url))) {
            pane.player = null; pane.view.player = null
            pane.message.text = "A recording needs this connection.\nPress OK to choose another channel."
            updateTags(); return
        }
        if (com.example.livetv.data.ChannelPrefs.needsPin(this, url)) {
            pane.player = null; pane.view.player = null
            pane.message.text = "Locked channel.\nWatch it full screen to enter your PIN."
            updateTags(); return
        }
        if (!com.example.livetv.playback.PlaybackUrls.allowed(url, recording = false)) {
            pane.player = null; pane.view.player = null
            pane.message.text = "This channel's address can't be played here."
            updateTags(); return
        }
        val http = DefaultHttpDataSource.Factory().apply {
            setAllowCrossProtocolRedirects(true)
            if (!userAgent.isNullOrBlank()) setUserAgent(userAgent)
        }
        val item = MediaItem.fromUri(Uri.parse(url))
        val source = if (url.contains(".m3u8")) HlsMediaSource.Factory(http).createMediaSource(item)
        else ProgressiveMediaSource.Factory(http).createMediaSource(item)
        // Smaller buffers than the single-channel player: up to four of these run at once.
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(8_000, 20_000, 1_500, 3_000).build()
        val player = ExoPlayer.Builder(this, androidx.media3.exoplayer.DefaultRenderersFactory(this)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)).setLoadControl(load).build()
        pane.player = player
        player.addListener(object : Player.Listener {
            private var played = false
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) played = true
                // Loading with no picture for a long time, or closed by the server: try a backup.
                pane.stall?.let { handler.removeCallbacks(it) }
                if (pane.player !== player || (state != Player.STATE_BUFFERING && state != Player.STATE_ENDED)) return
                val wait = if (played) 10_000L else 20_000L
                pane.stall = Runnable { if (pane.player === player) useBackup(pane) }.also { handler.postDelayed(it, wait) }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (pane.player !== player) return
                if (pane.retries >= 1 && useBackup(pane)) return
                if (pane.retries < 2) {
                    pane.retries++
                    handler.postDelayed({ if (pane.player === player) tune(pane, url, title, userAgent, isRetry = true) }, 1500L * pane.retries)
                } else pane.message.text = "Can't play this channel.\nYour subscription may not allow another connection.\nPress OK to change the channel."
            }
            override fun onRenderedFirstFrame() { pane.message.text = "" }
        })
        pane.view.player = player
        player.setMediaSource(source)
        player.playWhenReady = true
        player.prepare()
        applyAudio()
        updateTags()
        showBanner()
    }

    /** Puts another stream of the same channel on this screen. False when there is none to try. */
    private fun useBackup(pane: Pane): Boolean {
        val chosen = pane.chosen ?: return false
        val next = com.example.livetv.data.BackupFinder.next(this, chosen, pane.chosenTitle, pane.tried) ?: return false
        pane.tried += next.streamUrl
        val name = com.example.livetv.data.ChannelOverrides.get(this).name(next)
        android.util.Log.i("SlothBackup", "multiview: '${pane.chosenTitle}' not responding; trying '$name'")
        android.widget.Toast.makeText(this, "${pane.chosenTitle} is not responding. Trying a backup", android.widget.Toast.LENGTH_SHORT).show()
        tune(pane, next.streamUrl, name, next.userAgent, isBackup = true)
        return true
    }

    private fun remove(pane: Pane) {
        val i = panes.indexOf(pane)
        if (i < 0) return
        pane.stall?.let { handler.removeCallbacks(it) }
        pane.player?.release(); pane.player = null
        pane.view.player = null
        root.removeView(pane.frame)
        panes.removeAt(i)
        if (panes.isEmpty()) { finish(); return }
        select(selected.coerceAtMost(panes.size - 1))
        layoutPanes()
        showBanner()
    }

    /** 1 = full screen, 2 = side by side, 3 = two above one, 4 = 2 x 2. PiP = full screen plus a corner window. */
    private fun layoutPanes() {
        root.post {
            val w = root.width
            val h = root.height
            if (w == 0 || h == 0) { layoutPanes(); return@post }
            fun place(p: Pane, x: Int, y: Int, pw: Int, ph: Int) {
                p.frame.layoutParams = FrameLayout.LayoutParams(pw, ph).apply { leftMargin = x; topMargin = y }
            }
            if (pipMode && panes.size == 2) {
                place(panes[0], 0, 0, w, h)
                val sw = (w * 0.30f).toInt()
                val sh = sw * 9 / 16
                place(panes[1], w - sw - dp(24), h - sh - dp(24), sw, sh)
            } else {
                val hw = w / 2
                val hh = h / 2
                when (panes.size) {
                    1 -> place(panes[0], 0, 0, w, h)
                    2 -> { place(panes[0], 0, (h - hh) / 2, hw, hh); place(panes[1], hw, (h - hh) / 2, hw, hh) }
                    3 -> { place(panes[0], 0, 0, hw, hh); place(panes[1], hw, 0, hw, hh); place(panes[2], (w - hw) / 2, hh, hw, hh) }
                    else -> panes.forEachIndexed { i, p -> place(p, (i % 2) * hw, (i / 2) * hh, hw, hh) }
                }
            }
            updateTags()
        }
    }

    // ---------------------------------------------------------------- selection = audio

    private fun select(i: Int) {
        selected = i.coerceIn(0, (panes.size - 1).coerceAtLeast(0))
        applyAudio()
        updateTags()
    }

    private fun applyAudio() = panes.forEachIndexed { i, p -> p.player?.volume = if (i == selected) 1f else 0f }

    private fun updateTags() {
        val accent = Themes.current(this).accent
        panes.forEachIndexed { i, p ->
            val on = i == selected
            p.border.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                if (on) setStroke(dp(4), accent) else setStroke(dp(1), 0x55FFFFFF)
            }
            p.tag.text = if (p.url == null) "" else (if (on) "🔊  " else "") + p.title
            p.tag.visibility = if (p.url == null) View.GONE else View.VISIBLE
            p.tag.background = GradientDrawable().apply { setColor(if (on) accent else 0xAA000000.toInt()); cornerRadius = dp(6).toFloat() }
        }
    }

    // ---------------------------------------------------------------- connections

    /** Other screens now streaming from the same subscription as [url]. */
    private fun otherScreens(pane: Pane, url: String): Int {
        val login = com.example.livetv.recording.Connections.logins(this)
        val key = login(url) ?: return 0
        return panes.count { it !== pane && it.player != null && it.url?.let(login) == key }
    }

    /** Recordings come first: when one starts, screens give up connections, the ones you are not on first. */
    private val connectionWatch: () -> Unit = {
        val order = panes.indices.sortedBy { if (it == selected) 1 else 0 }.map { panes[it] }
        for (pane in order) {
            val url = pane.url ?: continue
            if (pane.player == null) continue
            if (!com.example.livetv.recording.Connections.takenByRecordings(this, url, otherScreens(pane, url))) continue
            pane.stall?.let { handler.removeCallbacks(it) }
            pane.player?.release(); pane.player = null; pane.view.player = null
            pane.message.text = "A recording needs this connection.\nPress OK to choose another channel."
        }
    }

    private fun playlistOf(url: String): String? =
        GuideHolder.guide?.channels?.firstOrNull { it.streamUrl == url }?.playlistId

    /** Asks the provider how many connections this subscription allows (Xtream logins report it). */
    private fun checkLimit(url: String) {
        val id = playlistOf(url) ?: return
        if (allowed.containsKey(id)) { warnIfOver(id); return }
        val account = PlaylistStore.get(this, id)?.account ?: return
        if (account.type != AccountType.XTREAM) return
        lifecycleScope.launch {
            val max = withContext(Dispatchers.IO) {
                runCatching {
                    XtreamClient(account.host, account.username, account.password).authenticate()
                        .optJSONObject("user_info")?.optString("max_connections")?.toIntOrNull()
                }.getOrNull()
            } ?: return@launch
            if (max > 0) { allowed[id] = max; showBanner(); warnIfOver(id) }
        }
    }

    private fun warnIfOver(id: String) {
        val max = allowed[id] ?: return
        val used = panes.count { p -> p.url?.let { playlistOf(it) } == id }
        if (used > max) Toast.makeText(this,
            "Your subscription allows $max connection${if (max == 1) "" else "s"}; you are using $used. A screen may stop or fail.",
            Toast.LENGTH_LONG).show()
    }

    private fun showBanner() {
        val n = panes.count { it.url != null }
        val max = panes.mapNotNull { p -> p.url?.let { playlistOf(it) }?.let { allowed[it] } }.minOrNull()
        banner.text = (if (pipMode) "Picture in picture" else "Multiview") +
            "  •  $n screen${if (n == 1) "" else "s"} = $n connection${if (n == 1) "" else "s"} on your subscription" +
            (if (max != null) " (your plan allows $max)" else "") + "  •  OK for options"
        banner.visibility = View.VISIBLE
        banner.bringToFront()
        handler.removeCallbacks(hideBanner)
        handler.postDelayed(hideBanner, 7000)
    }

    // ---------------------------------------------------------------- guide + menu

    private fun openGuideFor(pane: Pane) {
        pickingFor = pane
        pick.launch(Intent(this, EpgActivity::class.java)
            .putExtra(EpgActivity.EXTRA_CURRENT_URL, pane.url ?: panes.firstOrNull { it.url != null }?.url)
            .putExtra(EpgActivity.EXTRA_PICK, true))
    }

    private fun menu() {
        val pane = panes.getOrNull(selected) ?: return
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (!pipMode && panes.size < MAX) items += "Add screen   (uses 1 more connection)" to {
            val p = addPane(surface = false)
            layoutPanes()
            openGuideFor(p)
        }
        if (pipMode) {
            items += "Switch sound to the ${if (selected == 0) "small window" else "main picture"}" to { select(1 - selected); showBanner() }
            items += "Swap the two pictures" to { swap() }
        }
        items += "Full screen" to { exitTo(pane) }
        items += "Change channel" to { openGuideFor(pane) }
        if (panes.size > 1) items += "Remove this screen" to {
            if (pipMode) panes.firstOrNull { it !== pane }?.let { exitTo(it) } else remove(pane)
        }
        items += (if (pipMode) "Close picture in picture" else "Close multiview") to { exitTo(pane) }
        AlertDialog.Builder(this)
            .setTitle(pane.title.ifBlank { "Screen ${selected + 1}" })
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
        showBanner()
    }

    private fun swap() {
        if (panes.size != 2) return
        // Swap the windows, not the players: each screen keeps its own player, so neither channel reloads and its
        // retries, backup streams and stall checks keep working (they belong to the screen the player was made for).
        java.util.Collections.swap(panes, 0, 1)
        panes[1].frame.bringToFront()             // the small window stays on top
        banner.bringToFront()
        select(1 - selected)                       // the sound stays with the same channel
        layoutPanes()
        showBanner()
    }

    private fun releaseAll() {
        handler.removeCallbacksAndMessages(null)
        panes.forEach { p -> p.stall?.let { handler.removeCallbacks(it) }; p.player?.release(); p.player = null; p.view.player = null }
    }

    /** Back to the normal full-screen player on [pane]'s channel. */
    private fun exitTo(pane: Pane) {
        val url = pane.url
        releaseAll()                                // free the connections before the main player reconnects
        if (url != null) startActivity(Intent(this, WatchActivity::class.java)
            .putExtra(WatchActivity.EXTRA_URL, url)
            .putExtra(WatchActivity.EXTRA_TITLE, pane.title)
            .putExtra(WatchActivity.EXTRA_USER_AGENT, pane.userAgent))
        finish()
    }

    // ---------------------------------------------------------------- remote

    private fun move(keyCode: Int) {
        if (panes.size < 2) { showBanner(); return }
        if (pipMode) { select(1 - selected); showBanner(); return }
        val from = panes[selected].frame
        val cx = from.left + from.width / 2
        val cy = from.top + from.height / 2
        var best = -1
        var bestScore = Int.MAX_VALUE
        panes.forEachIndexed { i, p ->
            if (i == selected) return@forEachIndexed
            val dx = p.frame.left + p.frame.width / 2 - cx
            val dy = p.frame.top + p.frame.height / 2 - cy
            val (ahead, side) = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -dx to dy
                KeyEvent.KEYCODE_DPAD_RIGHT -> dx to dy
                KeyEvent.KEYCODE_DPAD_UP -> -dy to dx
                else -> dy to dx
            }
            if (ahead > dp(20)) {
                val score = ahead + kotlin.math.abs(side) * 2
                if (score < bestScore) { bestScore = score; best = i }
            }
        }
        if (best >= 0) select(best)
        showBanner()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val k = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        when (k) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down && event.repeatCount == 0) move(k)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MENU -> {
                // Open on release, and only for a press that started here (not the one that picked a channel in the guide).
                if (down) { if (event.repeatCount == 0) okDown = true } else if (okDown) { okDown = false; menu() }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = System.currentTimeMillis()
        if (now - lastBack < 2500) { panes.getOrNull(selected)?.let { exitTo(it) } ?: finish() }
        else {
            lastBack = now
            Toast.makeText(this, "Press Back again to close ${if (pipMode) "picture in picture" else "multiview"}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Fully hidden (Home button, another app): stop every stream. The transparent guide on top does not trigger this. */
    override fun onStart() {
        super.onStart()
        com.example.livetv.recording.RecordingService.listeners.add(connectionWatch)
    }

    override fun onStop() {
        com.example.livetv.recording.RecordingService.listeners.remove(connectionWatch)
        super.onStop()
        releaseAll()
        finish()
    }

    override fun onDestroy() {
        releaseAll()
        super.onDestroy()
    }

    companion object {
        private const val MAX = 4
        private const val EXTRA_PIP = "extra_pip"

        fun intent(ctx: Context, url: String, title: String?, userAgent: String?, pip: Boolean): Intent =
            Intent(ctx, MultiViewActivity::class.java)
                .putExtra(WatchActivity.EXTRA_URL, url)
                .putExtra(WatchActivity.EXTRA_TITLE, title)
                .putExtra(WatchActivity.EXTRA_USER_AGENT, userAgent)
                .putExtra(EXTRA_PIP, pip)
    }
}
