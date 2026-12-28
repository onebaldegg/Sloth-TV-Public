package com.example.livetv.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import coil.load
import com.example.livetv.R
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.MenuArea
import com.example.livetv.data.MenuLayout
import com.example.livetv.data.MenuLayouts
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.FavoriteEntity
import com.example.livetv.model.Channel
import com.example.livetv.playback.RecentChannelsStore
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The two on-screen control surfaces over live video:
 *  • Quick bar  (OK):          channel info + progress, then the first bottom menu.
 *  • Transport bar (D-pad ↓):  the second bottom menu.
 * Which buttons are in which menu, and in what order, is the user's choice (see [MenuLayout]).
 * Both are themed from [Palette]; the focused tile is a contrasting box so text is always readable.
 */
@UnstableApi
class PlayerControls(private val host: WatchActivity, private val layer: FrameLayout) {

    private enum class Mode { NONE, BANNER, QUICK, TRANSPORT, PLAYBACK }

    private var mode = Mode.NONE
    /** A menu or bar that takes the remote. The channel banner does not: the keys act as on the bare picture. */
    val isShowing get() = mode != Mode.NONE && mode != Mode.BANNER
    val isBanner get() = mode == Mode.BANNER
    val isPlaybackBar get() = mode == Mode.PLAYBACK

    // The "Live TV" button on the catch-up bar: Up highlights it, OK presses it.
    private var liveButton: TextView? = null
    var liveSelected = false
        private set

    fun selectLive(selected: Boolean) {
        liveSelected = selected
        paintLiveButton()
    }

    private fun paintLiveButton() {
        val v = liveButton ?: return
        v.setTextColor(if (liveSelected) palette.focusText else Color.WHITE)
        v.background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(if (liveSelected) palette.focusBg else 0x66000000)
            if (!liveSelected) setStroke(dp(2), palette.accent)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val autoHide: Runnable = Runnable {
        // While playback is paused the bar stays, so you can see where you are.
        if (mode == Mode.PLAYBACK && host.exo()?.playWhenReady == false) restartAutoHide() else hide()
    }
    private val clockFmt = SimpleDateFormat("EEE, MMM d, h:mm a", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val recents by lazy { RecentChannelsStore(host) }

    private lateinit var palette: Palette
    private lateinit var topLeft: TextView
    private lateinit var topRight: TextView
    private lateinit var infoBlock: LinearLayout
    private lateinit var tileScroll: HorizontalScrollView
    private lateinit var tileRow: LinearLayout
    private lateinit var hintView: TextView
    private lateinit var scrim: View

    private var favorited = false
    private fun dp(v: Int) = (v * host.resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- build

    private fun build() {
        layer.removeAllViews()
        palette = Themes.current(host)

        // Bottom scrim so white text reads over any video.
        scrim = View(host).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, (palette.panel and 0xFFFFFF) or 0xE6000000.toInt()))
            layoutParams = FrameLayout.LayoutParams(-1, dp(380), Gravity.BOTTOM)
        }
        layer.addView(scrim)
        // Top scrim.
        layer.addView(View(host).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf((palette.panel and 0xFFFFFF) or 0x99000000.toInt(), Color.TRANSPARENT))
            layoutParams = FrameLayout.LayoutParams(-1, dp(110), Gravity.TOP)
        })

        topLeft = label(17f, bold = false).apply {
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(32), dp(22), 0, 0) }
        }
        topRight = label(17f, bold = false).apply {
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(22), dp(32), 0) }
        }
        layer.addView(topLeft); layer.addView(topRight)

        val bottom = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(28), 0, dp(28), dp(20)) }
        }
        infoBlock = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), 0, dp(6), dp(10)) }
        bottom.addView(infoBlock)

        tileRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tileScroll = HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            addView(tileRow)
        }
        bottom.addView(tileScroll)
        hintView = label(13f, color = palette.textDim).apply {
            text = "\u25BC  Controls: record, audio, captions and more"
            gravity = Gravity.CENTER
            textSize = 11f
            setPadding(0, dp(2), 0, 0)
        }
        bottom.addView(hintView, LinearLayout.LayoutParams(-1, -2))
        layer.addView(bottom)
    }

    private fun label(size: Float, bold: Boolean = false, color: Int = palette.text) = TextView(host).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
    }

    /** The SLOTH button: the picture fills the whole tile with the name written over it. */
    private fun slothTile(heightDp: Int, onClick: () -> Unit): View {
        val radius = dp(12).toFloat()
        val box = FrameLayout(host).apply {
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(heightDp)).apply { marginEnd = dp(8) }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
            // The picture covers the background, so the highlight is a thick border drawn on top of it.
            foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(dp(4), Color.WHITE); cornerRadius = radius
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(dp(1), 0x55FFFFFF); cornerRadius = radius
                })
            }
            setOnClickListener { onClick(); restartAutoHide() }
        }
        box.addView(ImageView(host).apply {
            setImageResource(R.drawable.sloth_face)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(-1, -1))
        // A dark fade behind the name keeps it readable on any part of the picture.
        box.addView(View(host).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, 0xF0000000.toInt()))
        }, FrameLayout.LayoutParams(-1, dp(40), Gravity.BOTTOM))
        box.addView(TextView(host).apply {
            text = "SLOTH"
            textSize = 15f
            letterSpacing = 0.12f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(5) })
        return box
    }

    private var soundButton: ViewGroup? = null

    /** MUTED / UNMUTED: shows how the sound is now; OK switches it. */
    private fun soundTile(card: Boolean = false, heightDp: Int, after: () -> Unit): View =
        tile(R.drawable.ic_unmuted, "UNMUTED", card = card, heightDp = heightDp) {
            host.toggleMute(); paintSound(); after()
        }.also { soundButton = it as ViewGroup; paintSound() }

    private fun paintSound() {
        val button = soundButton ?: return
        val muted = host.isMuted()
        (button.getChildAt(0) as ImageView).setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_unmuted)
        (button.getChildAt(1) as TextView).text = if (muted) "MUTED" else "UNMUTED"
    }

    /** One focusable tile: icon above a (max 2-line) label. Focused = contrasting box. */
    private fun tile(
        @DrawableRes icon: Int,
        text: String,
        width: Int = 104,
        logoUrl: String? = null,
        card: Boolean = false,
        channelBadge: String? = null,      // set for channel tiles: shows full-colour logo, or an initials badge
        subtitle: String? = null,          // second line (what is on now)
        progress: Float? = null,           // thin progress bar along the bottom
        heightDp: Int = 73,
        fullColor: Boolean = false,        // a picture (the SLOTH face): never tinted, and larger
        onClick: () -> Unit
    ): View {
        val isChannel = channelBadge != null
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isChannel) Gravity.CENTER_HORIZONTAL else Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = false
            background = if (card) palette.cardBackground(dp(12).toFloat()) else palette.rowBackground(dp(12).toFloat())
            setPadding(dp(5), dp(5), dp(5), dp(3))
            layoutParams = LinearLayout.LayoutParams(dp(width), dp(heightDp)).apply { marginEnd = dp(8) }
            setOnClickListener { onClick(); restartAutoHide() }
        }
        if (isChannel) {
            // Always full colour (never tinted): the channel's logo, or a coloured initials badge until/unless it loads.
            val frame = FrameLayout(host).apply { layoutParams = LinearLayout.LayoutParams(dp(68), dp(32)) }
            val initials = TextView(host).apply {
                this.text = "TV"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = GradientDrawable().apply { setColor(palette.accent); cornerRadius = dp(8).toFloat() }
                layoutParams = FrameLayout.LayoutParams(dp(40), dp(30), Gravity.CENTER)
            }
            frame.addView(initials)
            if (!logoUrl.isNullOrBlank()) frame.addView(ImageView(host).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1)
                load(logoUrl) { listener(onSuccess = { _, _ -> initials.visibility = View.GONE }) }
            })
            box.addView(frame)
        } else box.addView(ImageView(host).apply {
            setImageResource(icon)
            if (!fullColor) imageTintList = palette.titleColors()          // plain icons recolour with focus
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(if (fullColor) 54 else 32), dp(if (fullColor) 54 else 32))
            isDuplicateParentStateEnabled = true
        })
        box.addView(TextView(host).apply {
            this.text = text
            textSize = if (card) 12f else 11f
            maxLines = if (subtitle != null || !card) 1 else 2
            if (subtitle != null) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.titleColors())
            isDuplicateParentStateEnabled = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
        })
        if (subtitle != null) box.addView(TextView(host).apply {
            this.text = subtitle
            textSize = 11f
            maxLines = 1
            gravity = Gravity.CENTER
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.dimColors())
            isDuplicateParentStateEnabled = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1) }
        })
        if (progress != null) box.addView(ProgressTrack(host, palette.accent, thin = true).apply {
            fraction = progress
            layoutParams = LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(2); marginStart = dp(6); marginEnd = dp(6) }
        })
        return box
    }

    // ---------------------------------------------------------------- show / hide

    fun showQuick() = show(Mode.QUICK)
    fun showTransport() = show(Mode.TRANSPORT)

    private fun show(m: Mode) {
        moving = null
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(bannerRefresh)
        build()
        mode = m
        val channel = host.currentChannel()
        topLeft.text = listOfNotNull("Sloth TV", channel?.group).joinToString("  •  ")
        topRight.text = clockFmt.format(Date())

        hintView.visibility = if (m == Mode.QUICK) View.VISIBLE else View.GONE
        if (m == Mode.QUICK) {
            ((tileScroll.parent as View).layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(8)
            scrim.layoutParams.height = dp(250)
        }
        if (m == Mode.QUICK) {
            buildInfo(channel); buildQuickTiles()
            // The stream's format (HD / fps / audio) is only known a moment after tuning: refresh the badges once.
            handler.postDelayed({ if (mode == Mode.QUICK) buildInfo(host.currentChannel()) }, 1600)
        } else {
            infoBlock.visibility = View.GONE; buildTransportTiles()
            ((tileScroll.parent as View).layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(10)
            scrim.layoutParams.height = dp(170)
        }

        layer.visibility = View.VISIBLE
        // The first menu opens on TV guide when it is there; the second on its first button.
        val start = (if (m == Mode.QUICK) tileRow.findViewWithTag<View>("guide") else null) ?: tileRow.getChildAt(0)
        start?.requestFocus()
        restartAutoHide()
        refreshFavorite()
    }

    fun hide() {
        moving = null
        handler.removeCallbacks(bannerRefresh)
        handler.removeCallbacks(autoHide)
        handler.removeCallbacks(ticker)
        mode = Mode.NONE
        layer.visibility = View.GONE
        layer.removeAllViews()
    }

    fun restartAutoHide() {
        handler.removeCallbacks(autoHide)
        val seconds = com.example.livetv.settings.SettingsStore(host).getString("player_info_timeout", "9").toLongOrNull() ?: 9L
        handler.postDelayed(autoHide, if (mode == Mode.PLAYBACK) 6000L else seconds * 1000L)
    }

    // ---------------------------------------------------------------- channel banner (Up / Down)

    // Redrawn a couple of times: the picture and sound format are only known a moment after tuning.
    private val bannerRefresh: Runnable = Runnable { refreshBanner() }

    /** What is on the channel just changed to, over the picture. No buttons; it goes away by itself. */
    fun showBanner() {
        hide()
        palette = Themes.current(host)
        mode = Mode.BANNER
        refreshBanner()
        layer.visibility = View.VISIBLE
        handler.postDelayed(bannerRefresh, 1600)
        handler.postDelayed(bannerRefresh, 4000)
        restartAutoHide()
    }

    fun refreshBanner() {
        if (mode != Mode.BANNER) return
        layer.removeAllViews()
        val channel = host.currentChannel()
        val overrides = ChannelOverrides.get(host)
        val guide = GuideHolder.guide
        val look = com.example.livetv.settings.SettingsStore(host)
        val now = System.currentTimeMillis()
        val name = channel?.let { overrides.name(it) } ?: host.currentTitle() ?: "Live TV"
        val cur = channel?.let { guide?.nowPlaying(it, now) }
        val next = if (cur != null) channel.tvgId?.let { guide?.epg?.get(it) }?.firstOrNull { it.startMillis >= cur.stopMillis } else null
        val startFmt = SimpleDateFormat("hh:mm", Locale.getDefault())
        val stopFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
        fun span(from: Long, to: Long) = "${startFmt.format(Date(from))} \u2013 ${stopFmt.format(Date(to))}"
        fun line(size: Float, bold: Boolean = false) = label(size, bold = bold, color = Color.WHITE).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }

        // See-through shading, darkest at the very bottom, so the picture stays visible behind the text.
        layer.addView(View(host).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0x99000000.toInt(), 0xD9000000.toInt()))
        }, FrameLayout.LayoutParams(-1, dp(240), Gravity.BOTTOM))

        val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (look.getBool("player_show_logo", true)) {
            val box = FrameLayout(host)
            val initials = label(22f, bold = true, color = Color.WHITE).apply {
                text = "TV"
                gravity = Gravity.CENTER
            }
            box.addView(initials, FrameLayout.LayoutParams(-1, -1))
            if (!channel?.logoUrl.isNullOrBlank()) box.addView(ImageView(host).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                load(channel?.logoUrl) { listener(onSuccess = { _, _ -> initials.visibility = View.GONE }) }
            }, FrameLayout.LayoutParams(-1, -1))
            row.addView(box, LinearLayout.LayoutParams(dp(86), dp(60)).apply { marginEnd = dp(18) })
        }

        val col = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        // The channel's own group, whichever list it was picked from. (" \u00B7 playlist" only tells twins apart.)
        val group = channel?.group?.let { g ->
            val playlist = com.example.livetv.data.PlaylistStore.get(host, channel.playlistId)?.name
            if (playlist != null) g.removeSuffix(" \u00B7 $playlist") else g
        }
        if (!group.isNullOrBlank()) col.addView(line(13f, bold = true).apply { text = group; setTextColor(palette.accent) })
        val titleRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(line(24f, bold = true).apply { text = cur?.title ?: name; maxWidth = dp(640) })
        if (recordingHere(channel)) titleRow.addView(recordingChip().small())
        col.addView(titleRow)

        // Times, how far in, time left, the channel, then the stream badges.
        val facts = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (cur != null) {
            facts.addView(line(15f).apply { text = span(cur.startMillis, cur.stopMillis) })
            if (look.getBool("player_progress_bar", true)) facts.addView(
                ProgressTrack(host, Color.WHITE, thin = true).apply { fraction = cur.progressAt(now) },
                LinearLayout.LayoutParams(dp(46), dp(10)).apply { marginStart = dp(14) })
            val left = ((cur.stopMillis - now) / 60000).coerceAtLeast(0)
            facts.addView(line(15f).apply { text = "$left min"; setPadding(dp(14), 0, dp(22), 0) })
        }
        val number = channel?.takeIf { look.getBool("guide_show_numbers", false) }?.let { c ->
            val index = guide?.channels?.indexOfFirst { it.streamUrl == c.streamUrl } ?: -1
            if (index >= 0) overrides.number(c, index + 1) else null
        }
        facts.addView(line(15f, bold = true).apply { text = (if (number != null) "$number  " else "") + name; maxWidth = dp(300) })
        badgeList().forEachIndexed { i, badge ->
            facts.addView(TextView(host).apply {
                text = badge; textSize = 11f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(0xFF1B2340.toInt())
                setPadding(dp(7), 0, dp(7), dp(1))
                background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(0xE6D8DEF2.toInt()) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(if (i == 0) 18 else 8) })
        }
        col.addView(facts, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        val about = if (cur == null) "No guide data for this channel" else cur.description?.replace(Regex("\\s+"), " ")
        if (!about.isNullOrBlank()) col.addView(line(15f).apply { text = about },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        if (next != null) col.addView(line(15f).apply { text = "${span(next.startMillis, next.stopMillis)}    ${next.title}" },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))

        layer.addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(32), 0, dp(32), dp(22)) })
    }

    // ---------------------------------------------------------------- quick bar (OK)

    private fun chip(text: String, filled: Boolean = false) = TextView(host).apply {
        this.text = text
        textSize = 12f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(if (filled) Color.WHITE else palette.text)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        background = GradientDrawable().apply {
            cornerRadius = dp(5).toFloat()
            if (filled) setColor(palette.accent) else { setColor(0x33FFFFFF); setStroke(dp(1), 0x66FFFFFF) }
        }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) }
    }

    /** The channel on screen (or the one a backup is standing in for) is being recorded. */
    private fun recordingHere(channel: Channel?) =
        com.example.livetv.recording.RecordingService.isRecording(channel?.streamUrl) ||
            com.example.livetv.recording.RecordingService.isRecording(host.chosenUrl())

    /** A red record dot: this channel is being recorded. */
    private fun recordingChip() = chip("\u25CF REC", filled = true).apply {
        background = GradientDrawable().apply { setColor(0xFFD50000.toInt()); cornerRadius = dp(5).toFloat() }
        textSize = 13f
    }

    // ---------------------------------------------------------------- playback bar (recordings, movies, episodes)

    private var timeNow: TextView? = null
    private var timeTotal: TextView? = null
    private var timeTrack: ProgressTrack? = null

    private val ticker: Runnable = object : Runnable {
        override fun run() {
            if (mode != Mode.PLAYBACK) return
            updateTime()
            handler.postDelayed(this, 500)
        }
    }

    private fun clockText(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun updateTime() {
        val p = host.exo() ?: return
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        timeNow?.text = (if (p.playWhenReady) "\u25B6  " else "\u2759\u2759  ") + clockText(p.currentPosition)
        timeTotal?.text = if (dur > 0) clockText(dur) else "--:--"
        timeTrack?.let { it.fraction = if (dur > 0) p.currentPosition.toFloat() / dur else 0f; it.invalidate() }
    }

    /** Programme details plus a time bar you can move along with Left/Right. */
    fun showPlayback(resumedFrom: Long = 0L) {
        if (mode != Mode.PLAYBACK) {
            liveSelected = false
            handler.removeCallbacks(ticker)
            build()
            mode = Mode.PLAYBACK
            tileScroll.visibility = View.GONE
            buildPlaybackInfo(resumedFrom)
            // The stream format (HD / audio) is known a moment after the file opens.
            handler.postDelayed({ if (mode == Mode.PLAYBACK) { buildPlaybackInfo(resumedFrom); updateTime() } }, 1600)
            hintView.visibility = View.VISIBLE
            val live = if (host.isCatchupPlayback()) "\u25B2  Live TV button      " else ""
            hintView.text = "\u25C0 \u25B6  skip back / ahead (hold to go faster)      OK  pause / play      $live\u25BC  audio and subtitles      Back  exit"
            layer.visibility = View.VISIBLE
            handler.post(ticker)
        }
        updateTime()
        restartAutoHide()
    }

    private fun buildPlaybackInfo(resumedFrom: Long) {
        infoBlock.visibility = View.VISIBLE
        infoBlock.removeAllViews()
        val meta = host.playbackMeta()
        val recording = host.isRecordingPlayback()
        val title = host.currentTitle() ?: "Playback"
        val channelName = host.recordedChannel() ?: meta?.channel
        topLeft.text = "Sloth TV  \u2022  " + (if (recording) "Recorded program" else "On demand")
        topRight.text = clockFmt.format(Date())

        val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val logoBox = FrameLayout(host).apply { layoutParams = LinearLayout.LayoutParams(dp(104), dp(72)).apply { marginEnd = dp(18) } }
        if (!meta?.logoUrl.isNullOrBlank()) logoBox.addView(ImageView(host).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1); scaleType = ImageView.ScaleType.FIT_CENTER; load(meta?.logoUrl)
        }) else logoBox.addView(TextView(host).apply {
            text = (channelName ?: title).split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }.take(2)
                .joinToString("") { it.first().uppercase() }.ifEmpty { "TV" }
            textSize = 26f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply { setColor(palette.accent); cornerRadius = dp(14).toFloat() }
            layoutParams = FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER)
        })
        row.addView(logoBox)

        val col = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val l1 = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        l1.addView(label(28f, bold = true).apply {
            text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(440)
        })
        if (recording) l1.addView(chip("RECORDED", filled = true))
        badgeList().forEach { l1.addView(chip(it)) }          // on the title line: the facts line below is long
        col.addView(l1)
        val l2 = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val facts = mutableListOf<String>()
        channelName?.let { facts += it }
        if (meta != null && meta.programStart > 0)
            facts += "Aired ${timeFmt.format(Date(meta.programStart))} \u2013 ${timeFmt.format(Date(meta.programStop))}"
        if (host.recordedAt() > 0) facts += "Recorded ${clockFmt.format(Date(host.recordedAt()))}"
        l2.addView(label(16f, color = palette.textDim).apply {
            text = facts.joinToString("   \u2022   "); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(l2)
        col.addView(label(14f, color = palette.textDim).apply {
            text = meta?.description?.replace(Regex("\\s+"), " ")
                ?: if (recording) "No program description was available for this recording." else ""
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        if (resumedFrom > 0) col.addView(label(14f, color = palette.accent).apply {
            text = "Continuing from ${clockText(resumedFrom)}. Hold \u25C0 to go back to the start."
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        infoBlock.addView(row)

        // The time bar: elapsed, position, total.
        val time = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        timeNow = label(17f, bold = true)
        timeTotal = label(17f, color = palette.textDim)
        timeTrack = ProgressTrack(host, palette.accent, thin = false)
        time.addView(timeNow)
        time.addView(timeTrack, LinearLayout.LayoutParams(0, dp(18), 1f).apply { marginStart = dp(14); marginEnd = dp(14) })
        time.addView(timeTotal)
        liveButton = null
        if (host.isCatchupPlayback()) {
            liveButton = label(16f, bold = true).apply {
                text = "\u25CF  LIVE TV"
                setPadding(dp(16), dp(6), dp(16), dp(6))
            }
            time.addView(liveButton, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
            paintLiveButton()
        }
        infoBlock.addView(time, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    /** Compact version of a badge for the quick bar. */
    private fun TextView.small() = apply { textSize = 10f; setPadding(dp(6), 0, dp(6), 0) }

    private fun buildInfo(channel: Channel?) {
        infoBlock.visibility = View.VISIBLE
        infoBlock.removeAllViews()
        infoBlock.setPadding(dp(6), 0, dp(6), dp(3))
        val overrides = ChannelOverrides.get(host)
        val guide = GuideHolder.guide
        val now = System.currentTimeMillis()
        val chName = channel?.let { overrides.name(it) } ?: host.currentTitle() ?: "Live TV"
        // Channel numbers follow the guide's setting (off unless switched on).
        val showNumbers = com.example.livetv.settings.SettingsStore(host).getBool("guide_show_numbers", false)
        val number = channel?.takeIf { showNumbers }?.let { c ->
            val idx = guide?.channels?.indexOfFirst { it.streamUrl == c.streamUrl } ?: -1
            if (idx >= 0) overrides.number(c, idx + 1) else null
        }
        val cur = channel?.let { guide?.nowPlaying(it, now) }
        val next = if (cur != null) channel.tvgId?.let { guide?.epg?.get(it) }?.firstOrNull { it.startMillis >= cur.stopMillis } else null

        val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Big channel logo.
        val logoBox = FrameLayout(host).apply { layoutParams = LinearLayout.LayoutParams(dp(78), dp(52)).apply { marginEnd = dp(14) } }
        if (!channel?.logoUrl.isNullOrBlank()) logoBox.addView(ImageView(host).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            scaleType = ImageView.ScaleType.FIT_CENTER
            load(channel?.logoUrl)
        }) else logoBox.addView(TextView(host).apply {
            text = "TV"
            textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply { setColor(palette.accent); cornerRadius = dp(14).toFloat() }
            layoutParams = FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER)
        })
        val look = com.example.livetv.settings.SettingsStore(host)
        if (look.getBool("player_show_logo", true)) row.addView(logoBox)

        val col = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        // 1) What is on, with a LIVE chip.
        val l1 = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Width limited so a long title cannot push the LIVE and REC tags off the screen.
        l1.addView(label(21f, bold = true).apply { text = cur?.title ?: chName; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(600) })
        l1.addView(chip("LIVE", filled = true).small())
        if (recordingHere(channel)) l1.addView(recordingChip().small())
        col.addView(l1)
        // 2) Time span, time left, channel number + name, stream badges.
        val l2 = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (cur != null) {
            val left = ((cur.stopMillis - now) / 60000).coerceAtLeast(0)
            l2.addView(label(13f, color = palette.textDim).apply {
                text = "${timeFmt.format(Date(cur.startMillis))} \u2013 ${timeFmt.format(Date(cur.stopMillis))}   \u2022   " +
                    (if (left >= 60) "${left / 60} h ${left % 60} min left" else "$left min left") + "   \u2022   "
            })
        }
        l2.addView(label(13f, bold = true).apply { text = (if (number != null) "$number  " else "") + chName })
        badgeList().forEach { l2.addView(chip(it).small()) }
        col.addView(l2)
        // 3) Description (one line) and what is next.
        cur?.description?.takeIf { it.isNotBlank() }?.let { d ->
            col.addView(label(12f, color = palette.textDim).apply {
                text = d.replace(Regex("\\s+"), " "); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(0) }
            })
        }
        if (next != null) col.addView(label(12f, color = palette.textDim).apply {
            text = "NEXT   ${timeFmt.format(Date(next.startMillis))} \u2013 ${timeFmt.format(Date(next.stopMillis))}   ${next.title}"
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(0) }
        }) else if (cur == null) col.addView(label(12f, color = palette.textDim).apply {
            text = "No guide data for this channel"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(0) }
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        infoBlock.addView(row)

        // Full-width progress through the program, with a playhead.
        if (cur != null && look.getBool("player_progress_bar", true)) infoBlock.addView(ProgressTrack(host, palette.accent, thin = false).apply {
            fraction = cur.progressAt(now)
            layoutParams = LinearLayout.LayoutParams(-1, dp(14)).apply { topMargin = dp(2) }
        })
    }

    /** A progress track: grey line, accent fill, and (for the big one) a round playhead. */
    private class ProgressTrack(ctx: android.content.Context, private val accent: Int, private val thin: Boolean) : View(ctx) {
        var fraction = 0f
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val d = resources.displayMetrics.density
            val h = if (thin) 3f * d else 4f * d
            val cy = height / 2f
            val left = if (thin) 0f else 7f * d
            val right = width - left
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = 0x55FFFFFF
            c.drawRoundRect(left, cy - h / 2, right, cy + h / 2, h, h, paint)
            val x = left + (right - left) * fraction.coerceIn(0f, 1f)
            paint.color = accent
            c.drawRoundRect(left, cy - h / 2, x, cy + h / 2, h, h, paint)
            if (!thin) { paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(x, cy, 7f * d, paint) }
        }
    }

    /** Stream facts as short chips: FHD, 60 FPS, STEREO. */
    private fun badgeList(): List<String> {
        val p = host.exo() ?: return emptyList()
        val parts = mutableListOf<String>()
        val h = p.videoFormat?.height ?: 0
        parts += when { h >= 2160 -> "4K"; h >= 1080 -> "FHD"; h >= 720 -> "HD"; h > 0 -> "SD"; else -> "" }
        p.videoFormat?.frameRate?.takeIf { it > 0 }?.let { parts += "${Math.round(it)} FPS" }
        audioLabel()?.let { parts += it.uppercase().replace(" SURROUND", "") }
        return parts.filter { it.isNotEmpty() }
    }

    private fun buildQuickTiles() = buildTiles()

    private fun buildTransportTiles() = buildTiles()

    /** The bottom menu being shown, in the user's order. */
    private fun buildTiles() {
        tileRow.removeAllViews()
        soundButton = null
        val quick = mode == Mode.QUICK
        val area = if (quick) MenuArea.FIRST else MenuArea.SECOND
        val layout = MenuLayouts.load(host)
        var ids = layout.visible(area)
        if (!quick && host.isPlayingVod()) {
            // Movies and recordings have no first menu (OK pauses), so what belongs to the second stays reachable here.
            val elsewhere = layout.visible(MenuArea.FIRST)
                .filter { MenuLayout.button(it, MenuArea.FIRST)?.home == MenuArea.SECOND }
            ids = (ids + elsewhere).filter { MenuLayout.button(it, MenuArea.FIRST)?.changesMenu == true }.toMutableList().also {
                if ("mute" !in it && !layout.isHidden(MenuArea.SECOND, "mute"))
                    it.add((it.indexOf("record") + 1).coerceAtLeast(minOf(1, it.size)), "mute")
            }
        }
        for (id in ids) for (v in tilesFor(id, quick)) {
            v.tag = id
            if (!host.isPlayingVod()) v.onHold { arrange(area, id) }
            tileRow.addView(v)
        }
        // The first menu does not wrap round: it begins and ends at its two ends. The second does.
        if (quick) (0 until tileRow.childCount).map { tileRow.getChildAt(it) }.chainHorizontally(wrap = false)
        else loopTiles()
    }

    /** One button; "recents" is one tile per recently watched channel. */
    private fun tilesFor(id: String, quick: Boolean): List<View> {
        val tall = if (quick) 86 else 73
        fun button(icon: Int, text: String, width: Int = 104, click: () -> Unit) =
            tile(icon, text, width = width, card = quick, heightDp = tall, onClick = click)
        return listOf(when (id) {
            "sloth" -> slothTile(tall) { host.openAssistant() }
            "mute" -> soundTile(card = quick, heightDp = tall) {
                // Captions take a moment to switch; redraw so the buttons show the new state.
                handler.postDelayed({ redraw() }, 250)
            }
            "guide" -> button(R.drawable.ic_guide, "TV guide") { host.openGuide() }
            "recents" -> return recentTiles()
            "clear" -> button(R.drawable.ic_clear, "Clear") { recents.clear(); show(mode) }
            "settings" -> button(R.drawable.ic_settings, "Settings") { hide(); host.openSettings() }
            "record" -> button(R.drawable.ic_record, if (host.isRecording()) "Stop recording" else "Record") {
                host.showRecordMenu()
            }
            "favorite" -> button(R.drawable.ic_star, if (favorited) "Unfavorite" else "Favorite") { toggleFavorite() }
            "pip" -> button(R.drawable.ic_pip, "PiP") { hide(); host.openMultiView(pip = true) }
            "multiview" -> button(R.drawable.ic_multiview, "Multiview") { hide(); host.openMultiView(pip = false) }
            "captions" -> button(R.drawable.ic_subtitles, PlayerPanels.currentCaption(host)) {
                hide(); PlayerPanels.showCaptions(host) {}
            }
            "channel_options" -> button(R.drawable.ic_options, "Channel options") {
                hide(); PlayerPanels.showChannelOptions(host)
            }
            "resolution" -> {
                val size = host.exo()?.videoSize?.takeIf { it.width > 0 }?.let { "${it.width} × ${it.height}" }
                button(R.drawable.ic_resolution, size ?: "Resolution") { chooseResolution() }
            }
            "display" -> button(R.drawable.ic_aspect, PlayerPanels.displayLabel(com.example.livetv.data.ChannelPrefs.displayMode(
                host, com.example.livetv.recording.RecordingMeta.key(host.currentUrl().orEmpty())))) {
                hide(); PlayerPanels.showDisplayMode(host) {}
            }
            "audio" -> button(R.drawable.ic_audio, audioLabel() ?: "Audio", width = 120) {
                chooseTrack(C.TRACK_TYPE_AUDIO, "Audio")
            }
            else -> return emptyList()
        })
    }

    private fun recentTiles(): List<View> {
        val current = host.currentUrl()
        val overrides = ChannelOverrides.get(host)
        val guide = GuideHolder.guide
        val now = System.currentTimeMillis()
        return recents.all().filter { it.url != current }.take(8).map { r ->
            val ch = guide?.channels?.firstOrNull { it.streamUrl == r.url }
            val name = ch?.let { overrides.name(it) } ?: r.title          // the channel's name, as you have set it
            val prog = ch?.let { guide?.nowPlaying(it, now) }
            tile(R.drawable.ic_channel, name, width = 156, logoUrl = ch?.logoUrl, card = true,
                channelBadge = name, subtitle = prog?.title ?: "No guide data", progress = prog?.progressAt(now) ?: 0f,
                heightDp = 86) { host.tuneTo(r.url, r.title, r.userAgent) }
        }
    }

    /** Left on the first tile goes to the last; Right on the last goes to the first. */
    private fun loopTiles() = (0 until tileRow.childCount).map { tileRow.getChildAt(it) }.chainHorizontally()

    /** Draws the open menu again, keeping the highlight on the same button (or on [focus]). */
    private fun redraw(focus: String? = null) {
        if (mode != Mode.QUICK && mode != Mode.TRANSPORT) return
        val all = { (0 until tileRow.childCount).map { tileRow.getChildAt(it) } }
        val at = all().indexOfFirst { it.hasFocus() }
        val had = all().getOrNull(at)
        val tag = focus ?: had?.tag as? String
        val nth = if (focus != null || had == null) 0 else all().filter { it.tag == had.tag }.indexOf(had)
        buildTiles()
        val same = all().filter { it.tag == tag }
        (same.getOrNull(nth) ?: same.firstOrNull() ?: tileRow.getChildAt(at.coerceIn(0, maxOf(0, tileRow.childCount - 1))))
            ?.requestFocus()
    }

    // ---------------------------------------------------------------- arranging the buttons (hold OK)

    private var moving: String? = null
    private var movedFrom: MenuLayout? = null
    private var movePress = 0
    val isMoving get() = moving != null

    private fun arrange(area: MenuArea, id: String) {
        handler.removeCallbacks(autoHide)                     // the menu stays while you choose
        ArrangeDialog.show(host, area, id,
            startMove = {
                moving = id
                movedFrom = MenuLayouts.load(host)
                hintView.visibility = View.VISIBLE
                hintView.text = "\u25C0 \u25B6  move it      OK  put it there      Back  cancel"
                handler.removeCallbacks(autoHide)
                MoveBar.show(host, sideways = true, moving = { moving != null }) {
                    (0 until tileRow.childCount).map { tileRow.getChildAt(it) }.firstOrNull { it.tag == id }
                }
            },
            changed = { focus -> redraw(focus) },
            closed = { if (moving == null) restartAutoHide() else handler.removeCallbacks(autoHide) })
    }

    private fun endMove() {
        moving = null
        hintView.visibility = if (mode == Mode.QUICK) View.VISIBLE else View.GONE
        hintView.text = "\u25BC  Controls: record, audio, captions and more"
        restartAutoHide()
    }

    /** While a button is being moved the arrow keys move it. True when the key was used here. */
    fun handleMoveKey(event: android.view.KeyEvent): Boolean {
        val id = moving ?: return false
        val k = event.keyCode
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        if (down && event.repeatCount == 0) movePress = k
        val released = event.action == android.view.KeyEvent.ACTION_UP && movePress == k
        val area = if (mode == Mode.QUICK) MenuArea.FIRST else MenuArea.SECOND
        when (k) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) {
                val step = if (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                MenuLayouts.save(host, MenuLayouts.load(host).shift(id, area, step))
                redraw(id)
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> if (released) endMove()
            android.view.KeyEvent.KEYCODE_BACK -> if (released) {
                movedFrom?.let { MenuLayouts.save(host, it) }
                redraw(id)
                endMove()
            }
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            else -> return false
        }
        return true
    }

    // --- tracks
    private fun audioLabel(): String? {
        val f = host.exo()?.currentTracks?.groups?.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?.firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            ?: return null
        val ch = when (f.channelCount) {
            1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1 surround"; 8 -> "7.1 surround"
            else -> if (f.channelCount > 0) "${f.channelCount} ch" else "Audio"
        }
        return ch
    }

    private fun chooseResolution() {
        val p = host.exo() ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        data class Opt(val label: String, val group: androidx.media3.common.Tracks.Group?, val idx: Int)
        val opts = mutableListOf(Opt("Auto", null, 0))
        groups.forEach { g -> for (i in 0 until g.length) { val f = g.getTrackFormat(i)
            if (g.isTrackSupported(i)) opts += Opt("${f.width} × ${f.height}", g, i) } }
        if (opts.size == 1) { host.toast("Only one quality available for this channel"); return }
        val from = mode
        AlertDialog.Builder(host).setTitle("Resolution")
            .setItems(opts.map { it.label }.toTypedArray()) { _, i ->
                val o = opts[i]
                val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                if (o.group != null) b.setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.idx))
                p.trackSelectionParameters = b.build()
                show(from)
            }.show()
    }

    private fun chooseTrack(type: Int, title: String) {
        val p = host.exo() ?: return
        val groups = p.currentTracks.groups.filter { it.type == type }
        val entries = mutableListOf<Pair<String, TrackSelectionOverride>>()
        groups.forEach { g -> for (i in 0 until g.length) if (g.isTrackSupported(i)) {
            val f = g.getTrackFormat(i)
            val name = listOfNotNull(f.language?.uppercase(), f.label,
                when (f.channelCount) { 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }).joinToString(" · ").ifBlank { "Track ${entries.size + 1}" }
            entries += name to TrackSelectionOverride(g.mediaTrackGroup, i)
        } }
        if (entries.size < 2) { host.toast("No other $title tracks"); return }
        val from = mode
        AlertDialog.Builder(host).setTitle(title)
            .setItems(entries.map { it.first }.toTypedArray()) { _, i ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(type).setOverrideForType(entries[i].second).build()
                show(from)
            }.show()
    }

    /** Keeps the MUTED / UNMUTED button right if the sound changes while the bar is open. */
    fun refreshSound() {
        if (mode == Mode.QUICK) paintSound() else redraw()
    }

    // --- favorite
    private fun refreshFavorite() {
        val url = host.chosenUrl() ?: return
        host.lifecycleScope.launch {
            val fav = AppDatabase.get(host).favoriteDao().allUrls().contains(url)
            if (fav != favorited) { favorited = fav; redraw() }
        }
    }

    private fun toggleFavorite() {
        val url = host.chosenUrl() ?: return
        host.lifecycleScope.launch {
            val dao = AppDatabase.get(host).favoriteDao()
            if (favorited) { dao.remove(url); com.example.livetv.data.ViewOrder.forgetFavorite(host, url); favorited = false; host.toast("Removed from favorites") }
            else { dao.add(FavoriteEntity(url)); favorited = true; host.toast("Added to favorites") }
            NameCleanup.offer(host)
            redraw()
        }
    }
}
