package com.example.livetv.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.example.livetv.R
import com.example.livetv.auth.CredentialStore
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import com.example.livetv.model.withoutLiveTag
import com.example.livetv.recording.RecordingManager
import com.example.livetv.settings.SettingsStore
import com.example.livetv.ui.epg.EpgScrollSync
import com.example.livetv.recording.RecordingMarks.Kind
import com.example.livetv.ui.epg.ProgramCell
import com.example.livetv.ui.epg.SyncHorizontalScrollView
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * TV guide over the live programme.
 *   State 0 (opens here): the guide full screen.
 *   Left (at the left edge of the guide) → state 1: the stacked groups appear on the left.
 *   Left again → state 2: the main menu appears too.
 *   Right from the menus → back into the guide (first item). Back hides the menus, then closes the guide.
 * Moving the D-pad across programs scrolls every row together (EpgScrollSync) and updates the
 * description panel. OK tunes the channel; long-press records or edits the channel's name/number.
 */
@UnstableApi
class EpgActivity : OverlayActivity() {

    private lateinit var timeHeaderScroll: SyncHorizontalScrollView
    private lateinit var timeHeaderInner: LinearLayout
    private lateinit var epgGrid: NavRecyclerView
    private var rowAdapter: RowAdapter? = null
    private lateinit var groupList: LinearLayout
    private lateinit var sidePanels: View
    private lateinit var navPanel: View
    private val mainMenu by lazy {
        MainMenu(this, mapOf("sloth" to R.id.navAssistant, "tv" to R.id.navGuide, "movies" to R.id.navMovies,
            "shows" to R.id.navShows, "recordings" to R.id.navRecordings, "settings" to R.id.navSettings), R.id.navLogout)
    }
    private lateinit var nowLine: View
    private val scrollSync = EpgScrollSync()
    private val labelFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE, MMM d, h:mm a", Locale.getDefault())
    private val dayFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
    private val dayTimeFmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
    private val recordingManager by lazy { RecordingManager(this) }
    private val overrides by lazy { ChannelOverrides.get(this) }
    private lateinit var palette: Palette

    // Detail panel
    private lateinit var detailTitle: TextView
    private lateinit var detailMeta: TextView
    private lateinit var detailDesc: TextView
    private lateinit var detailLogo: ImageView
    private lateinit var detailProgress: ProgressBar

    private var shownLogoUrl: String? = null
    private var guide: PlaylistRepository.Guide? = null
    private var currentUrl: String? = null
    private val favorites = HashSet<String>()
    private var selectedGroup = GroupMenu.DEFAULT
    private var nextEnd = Long.MAX_VALUE      // when the earliest programme on screen finishes
    private var shownState: List<Any?> = emptyList()
    private var panelState = 0

    private val handler = Handler(Looper.getMainLooper())

    // Timeline geometry
    private var slotPx = 0
    private var pxPerMin = 0f
    private var gridStart = 0L
    private var gridEnd = 0L
    private val slotMinutes = 30
    // The grid starts at the current half hour (past programmes are not shown) and runs up to 2 weeks ahead.
    private val hoursShown = com.example.livetv.epg.EpgWindow.FUTURE_DAYS * 24 + 1
    private val channelColDp = 214

    private val pickMode by lazy { intent.getBooleanExtra(EXTRA_PICK, false) }

    override fun onAssistKey() { if (!pickMode) super.onAssistKey() }

    private data class Row(val number: Int, val defaultNumber: Int, val channel: Channel)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_epg)
        timeHeaderScroll = findViewById(R.id.timeHeaderScroll)
        timeHeaderInner = findViewById(R.id.timeHeaderInner)
        epgGrid = findViewById(R.id.epgGrid)
        groupList = findViewById(R.id.epgGroupList)
        sidePanels = findViewById(R.id.sidePanels)
        navPanel = findViewById(R.id.epgNavPanel)
        nowLine = findViewById(R.id.nowLine)
        detailTitle = findViewById(R.id.detailTitle)
        detailMeta = findViewById(R.id.detailMeta)
        detailDesc = findViewById(R.id.detailDesc)
        detailLogo = findViewById(R.id.detailLogo)
        detailProgress = findViewById(R.id.detailProgress)
        currentUrl = intent.getStringExtra(EXTRA_CURRENT_URL)

        applyTheme()
        wireNav()

        epgGrid.layoutManager = LinearLayoutManager(this)
        epgGrid.setHasFixedSize(true)
        epgGrid.setItemViewCacheSize(6)
        epgGrid.itemAnimator = null
        epgGrid.pickCell = { row -> if (scrollSync.holdColumn) cellAt(row, columnPx) else null }
        val g = GuideHolder.guide
        // Cold start (or only the saved channel list, no EPG yet): fetch the real guide first.
        if (g == null || g.channels.isEmpty() || (g.epg.isEmpty() && GuideHolder.loadedAt == 0L)) {
            detailTitle.text = "Loading guide…"
            lifecycleScope.launch {
                val loaded = runCatching { fetchGuide() }.getOrNull() ?: g
                if (loaded == null || loaded.channels.isEmpty()) {
                    detailTitle.text = "Guide unavailable"
                    detailMeta.text = "Check your connection and try again."
                } else initGrid(loaded)
            }
            return
        }
        initGrid(g)
    }

    private suspend fun fetchGuide(): PlaylistRepository.Guide? =
        com.example.livetv.data.GuideLoader.load(this)

    private fun initGrid(g: PlaylistRepository.Guide) {
        guide = g
        slotPx = dp(120)                       // 30-min slot = 120dp
        pxPerMin = slotPx / slotMinutes.toFloat()
        gridStart = floorToSlot(System.currentTimeMillis())
        gridEnd = gridStart + hoursShown * 60L * 60L * 1000L

        findViewById<TextView>(R.id.epgDate).text = dateFmt.format(Date())
        buildTimeHeader()
        timeHeaderScroll.controller = scrollSync
        scrollSync.listener = { x -> positionNowLine(); rowAdapter?.onScrolled(x); updateDateLabel(x) }
        nowLine.viewTreeObserver.addOnGlobalLayoutListener { positionNowLine() }

        lifecycleScope.launch {
            favorites.addAll(AppDatabase.get(this@EpgActivity).favoriteDao().allUrls())
            // Reopen on the group last used, unless it is gone or now empty.
            val hidden = hiddenGroups(g)       // once: working it out per channel froze the app on large lists
            val last = com.example.livetv.data.ZapScope.lastOpened(this@EpgActivity)
                ?.takeIf { key -> GroupMenu.exists(this@EpgActivity, g, key) &&
                    g.channels.any { GroupMenu.shows(key, it, favorites, hidden) } }
            // The guide opens on the channel being watched. If the last group does not have it, take one that does:
            // the list it was picked from, else its playlist's Favorites, its own group, or all channels.
            val watching = currentUrl?.let { url -> g.channels.firstOrNull { it.streamUrl == url } }
            val home = watching?.let { c ->
                listOfNotNull(
                    last, com.example.livetv.data.ZapScope.selected(this@EpgActivity),
                    GroupMenu.viewKey(c.playlistId, GroupMenu.FAVORITES_VIEW), c.group?.let { GroupMenu.viewKey(c.playlistId, it) },
                    GroupMenu.viewKey(c.playlistId, GroupMenu.ALL_VIEW), GroupMenu.DEFAULT
                ).firstOrNull { key -> GroupMenu.exists(this@EpgActivity, g, key) && GroupMenu.shows(key, c, favorites, hidden) }
            }
            selectedGroup = home ?: last ?: GroupMenu.fallback(this@EpgActivity, g, favorites)
            buildGroups()
            showGroup(selectedGroup, focusCurrent = true)
        }
        handler.postDelayed(object : Runnable {      // keep the line moving and drop programmes that finish
            override fun run() {
                refreshTimeline(); positionNowLine(); updateDateLabel(scrollSync.scrollX)     // the clock too
                refreshMarks()
                handler.postDelayed(this, 15_000)
            }
        }, 15_000)
    }

    /**
     * Time passes while the guide is open: once a programme has finished (or a new half hour starts) the grid
     * is redrawn from "now", keeping the highlight on the same channel.
     */
    private fun refreshTimeline() {
        val adapter = rowAdapter ?: return
        if (movingAt >= 0) return                     // not while a channel is being moved
        val now = System.currentTimeMillis()
        val start = floorToSlot(now)
        if (start != gridStart || now >= nextEnd) scrollSync.holdColumn = false
        if (start == gridStart && now < nextEnd) return
        if (!hasWindowFocus()) return                 // a menu or dialog is over the guide: do it afterwards
        val focused = currentFocus?.takeIf { isInside(it, epgGrid) }
        val row = focused?.let { epgGrid.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
        val left = focused?.getTag(R.id.tag_cell_left) as? Int
        val time = if (left != null) maxOf(gridStart + (left / pxPerMin * 60_000f).toLong(), now) else now
        val scroll = (scrollSync.scrollX - pxAt(start)).coerceAtLeast(0)     // the left edge moves on
        moveGridTo(start)
        nextEnd = Long.MAX_VALUE
        adapter.notifyDataSetChanged()
        epgGrid.doOnNextLayout {
            epgGrid.post {
                timeHeaderScroll.scrollTo(scroll, 0)
                if (row >= 0) focusRow(row, time)
                positionNowLine()
            }
        }
    }

    private fun moveGridTo(start: Long) {
        if (start == gridStart) return
        gridStart = start
        gridEnd = gridStart + hoursShown * 60L * 60L * 1000L
        buildTimeHeader()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            handler.post { refreshTimeline(); refreshMarks() }
            handler.postDelayed({ refreshMarks() }, 900)          // a recording just chosen is saved a moment later
        }
    }

    /** Everything that changes how the guide is arranged; compared when coming back to it. */
    private fun arrangement(): List<Any?> {
        val s = SettingsStore(this)
        return listOf(GuideHolder.guide, overrides.version, com.example.livetv.data.ViewOrder.version,
            s.getString("guide_sorting", "name"),
            s.getString("app_groups_sorting", "name"), s.getBool("names_editor", true),
            GuideHolder.guide?.groups?.filter { !s.getBool("grp_show::$it", true) },
            s.getBool(GroupMenu.CATCHUP_SETTING, true),
            // the playlists' order, and which "All channels" entries are showing
            com.example.livetv.data.PlaylistOrder.arrange(this, com.example.livetv.data.PlaylistStore.enabled(this)).map { it.id },
            (listOf("") + com.example.livetv.data.PlaylistStore.enabled(this).map { it.id }).map { GroupMenu.allShown(this, it) })
    }

    // ---------------------------------------------------------------- theme

    private fun applyTheme() {
        palette = Themes.current(this)
        val a = Themes.panelAlpha(this)
        findViewById<View>(R.id.epgNavPanel).setBackgroundColor(palette.navPanel(a))
        findViewById<View>(R.id.epgGroupsPanel).setBackgroundColor(palette.groupsPanel(a))
        findViewById<View>(R.id.epgDetail).setBackgroundColor(palette.contentPanel(a))
        findViewById<View>(R.id.epgHeaderRow).setBackgroundColor(palette.contentPanel(a))
        epgGrid.setBackgroundColor(palette.contentPanel(a))
        findViewById<TextView>(R.id.epgAppTitle).setTextColor(palette.text)
        detailTitle.setTextColor(palette.text)
        detailMeta.setTextColor(palette.accent)
        detailDesc.setTextColor(palette.textDim)
        detailProgress.progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
        findViewById<TextView>(R.id.epgDate).setTextColor(palette.accent)
        nowLine.setBackgroundColor(palette.accent)
    }

    // ---------------------------------------------------------------- Back: guide → +groups → +menu → close

    private var longPressHandled = false

    /**
     * Holding OK on a program opens its Record / Remind menu. Done here (not via the view's own
     * long-click) because a TV remote's held key arrives as repeated key-downs, which is reliable.
     * The key-up that ends the hold is swallowed so it doesn't also tune the channel.
     */
    // Tablet build: swipe right for the groups (again for the main menu), swipe left to return to the guide.
    private var swipeX = 0f
    private var swipeY = 0f
    private var swipeScroll = 0            // where the guide's timeline was when the swipe began
    private var swipeFromEdge = false     // began on the channel names, or with the guide already at its start

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (MoveBar.showing(this)) return super.dispatchTouchEvent(event)     // no swiping in the middle of a move
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            swipeX = event.x
            swipeY = event.y
            swipeScroll = scrollSync.scrollX
            swipeFromEdge = panelState > 0 || event.x < window.decorView.width * 0.3f || scrollSync.scrollX == 0
        } else if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
            val dx = event.x - swipeX
            val wide = kotlin.math.abs(dx) > dp(70) && kotlin.math.abs(dx) > 2 * kotlin.math.abs(event.y - swipeY)
            val open = wide && dx > 0 && swipeFromEdge && panelState < 2
            val close = wide && dx < 0 && panelState > 0
            if (open || close) {
                // Cancel the press underneath, so the swipe does not also choose what it started on.
                event.action = android.view.MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(event)
                if (open) setPanelState(panelState + 1) else enterGuide()
                epgGrid.post { timeHeaderScroll.scrollTo(swipeScroll, 0) }   // the swipe must not move the time
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (movingAt >= 0) { moveKey(event); return true }
        if (movingGroup != null) { groupMoveKey(event); return true }
        if (mainMenu.handleKey(event)) return true
        val k = event.keyCode
        if (k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER) {
            // A new press starts fresh (the menu opened by a hold may have received the release instead of us).
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) longPressHandled = false
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount >= 1 && !longPressHandled) {
                val action = currentFocus?.getTag(R.id.tag_long_press) as? Runnable
                if (action != null) { longPressHandled = true; action.run(); return true }
            }
            if (event.action == android.view.KeyEvent.ACTION_UP && longPressHandled) {
                longPressHandled = false
                return true
            }
            if (longPressHandled) return true      // further repeats of the same hold
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN &&
            (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT || k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) &&
            handleSideKey(k == android.view.KeyEvent.KEYCODE_DPAD_LEFT, held = event.repeatCount > 0)) return true
        if (event.action == android.view.KeyEvent.ACTION_DOWN &&
            (k == android.view.KeyEvent.KEYCODE_DPAD_UP || k == android.view.KeyEvent.KEYCODE_DPAD_DOWN)) holdTime()
        return super.dispatchKeyEvent(event)
    }

    private fun isInside(v: View?, parent: View): Boolean {
        var p: android.view.ViewParent? = v?.parent.let { if (v === parent) return true else it }
        while (p != null) { if (p === parent) return true; p = p.parent }
        return false
    }

    // ---- up/down keeps the time you started from ----
    private var columnPx = 0          // that time, as a distance from the grid's left edge

    /** The first Up or Down notes where you are; it stays in force until Left or Right. */
    private fun holdTime() {
        if (scrollSync.holdColumn) return
        val f = currentFocus?.takeIf { isInside(it, epgGrid) } ?: return
        val left = f.getTag(R.id.tag_cell_left) as? Int ?: return
        columnPx = maxOf(left, scrollSync.scrollX) + 1
        scrollSync.holdColumn = true
    }

    private fun cellAt(row: View, px: Int): View? {
        val lane = row.findViewById<LinearLayout>(R.id.rowPrograms) ?: return null
        val cells = (0 until lane.childCount).map { lane.getChildAt(it) }.filter { it.isFocusable }
        return cells.lastOrNull { (it.getTag(R.id.tag_cell_left) as? Int ?: 0) <= px } ?: cells.firstOrNull()
    }

    /**
     * Left opens the groups, then the main menu; Right from them returns to the first guide item.
     * A button being [held] only scrolls: crossing into or between the menus takes a separate press.
     */
    private fun handleSideKey(left: Boolean, held: Boolean): Boolean {
        scrollSync.holdColumn = false
        val f = currentFocus
        if (held && !isInside(f, epgGrid)) return true
        if (isInside(f, epgGrid)) {
            if (!left || f == null) return false
            val row = f.parent as? android.view.ViewGroup ?: return false
            var i = row.indexOfChild(f) - 1
            while (i >= 0) { if (row.getChildAt(i).isFocusable) return false; i-- }   // not at the left edge yet
            if ((f.getTag(R.id.tag_cell_left) as? Int ?: 0) > 0) return false
            // Stop at the start of the guide first; only a new press from there opens the menus.
            if (scrollSync.scrollX > 0) { timeHeaderScroll.scrollTo(0, 0); return true }
            if (held) return true
            if (panelState == 0) { setPanelState(1); return true }
            setPanelState(panelState)                                                     // re-focus the menus
            return true
        }
        if (isInside(f, groupList)) {
            if (left) {
                // One press: the main menu slides in (if it is not showing) and takes the highlight.
                if (panelState < 2) setPanelState(2)
                if (!pickMode) navPanel.post { findViewById<View>(R.id.navGuide).requestFocus() }
            } else enterGuide()
            return true
        }
        if (isInside(f, navPanel)) {
            if (left) return true
            if (panelState >= 2) GroupMenu.focusTarget(groupList)?.requestFocus() ?: enterGuide()
            else enterGuide()
            return true
        }
        return false
    }

    /**
     * Leave the menus and return to the guide. It snaps to the channel being watched when this list has it, so going
     * to the groups and back always lands on the channel you are on; otherwise it lands on the first listed item.
     */
    private fun enterGuide() {
        setPanelState(0)
        val manager = epgGrid.layoutManager as LinearLayoutManager
        val watching = (epgGrid.adapter as? RowAdapter)?.rows?.indexOfFirst { it.channel.streamUrl == currentUrl } ?: -1
        if (watching >= 0) {
            manager.scrollToPositionWithOffset(watching, dp(60))
            epgGrid.post { focusRow(watching) }
        } else {
            val first = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
            epgGrid.post { focusRow(first) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (panelState > 0) { enterGuide(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun setPanelState(requested: Int) {
        // While picking a channel for a screen, only the groups panel is offered (no jumping off to other menus).
        val state = if (pickMode) minOf(requested, 1) else requested
        panelState = state
        if (state == 0) {
            sidePanels.visibility = View.GONE
            epgGrid.post { positionNowLine() }
            return
        }
        sidePanels.visibility = View.VISIBLE
        if (state == 1) {
            navPanel.visibility = View.GONE
        }
        if (state >= 2) {
            navPanel.visibility = View.VISIBLE
        }
        // Focus the selected group so the D-pad starts in the menu you just revealed.
        GroupMenu.focusTarget(groupList)?.requestFocus()
        epgGrid.post { positionNowLine() }
    }

    private fun wireNav() {
        fun styled(id: Int, click: () -> Unit) = findViewById<Button>(id).apply {
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            textSize = 16f
            minHeight = 0; minimumHeight = 0
            stateListAnimator = null
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = palette.rowBackground(dp(8).toFloat())
            setTextColor(palette.titleColors())
            setOnClickListener { click() }
        }
        // Hold OK on a menu button to move or hide it.
        for ((id, view) in listOf("sloth" to R.id.navAssistant, "tv" to R.id.navGuide, "movies" to R.id.navMovies,
            "shows" to R.id.navShows, "recordings" to R.id.navRecordings, "settings" to R.id.navSettings))
            findViewById<View>(view).onHold { mainMenu.arrange(id) }
        mainMenu.apply()
        styled(R.id.navAssistant) { startActivity(Intent(this, AssistantActivity::class.java)) }
        styled(R.id.navGuide) { epgGrid.requestFocus() }.isSelected = true
        styled(R.id.navMovies) {
            startActivity(Intent(this, VodActivity::class.java).putExtra(VodActivity.EXTRA_MODE, VodActivity.MODE_MOVIES))
        }
        styled(R.id.navShows) {
            startActivity(Intent(this, VodActivity::class.java).putExtra(VodActivity.EXTRA_MODE, VodActivity.MODE_SERIES))
        }
        styled(R.id.navRecordings) { startActivity(Intent(this, RecordingsActivity::class.java)) }
        styled(R.id.navSettings) { startActivity(Intent(this, SettingsActivity::class.java)) }
        styled(R.id.navLogout) {
            LogoutDialog.confirm(this) {
                CredentialStore(this).logout()
                startActivity(Intent(this, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                })
                finish()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        findViewById<View?>(R.id.epgRoot)?.visibility = View.INVISIBLE   // don't show through Settings etc.
    }

    override fun onResume() {
        super.onResume()
        // Red dots follow recordings as they start and stop.
        com.example.livetv.recording.RecordingService.onChange = { refreshMarks() }
        refreshMarks()
        findViewById<View?>(R.id.epgRoot)?.visibility = View.VISIBLE
        if (::palette.isInitialized && Themes.current(this) != palette) { recreate(); return }
        mainMenu.apply()
        // Renamed channels, sorting or playlists may have changed in Settings.
        if (rowAdapter != null && arrangement() != shownState) {
            GuideHolder.guide?.takeIf { it.channels.isNotEmpty() }?.let { guide = it }
            val g = guide ?: return
            if (!GroupMenu.exists(this, g, selectedGroup)) selectedGroup = GroupMenu.fallback(this, g, favorites)
            buildGroups()
            showGroup(selectedGroup, focusCurrent = panelState == 0)
        }
    }

    override fun onDestroy() {
        com.example.livetv.recording.RecordingService.onChange = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- groups column

    private fun buildGroups() {
        val g = guide ?: return
        // Holding OK on a group offers to move it (not while picking a channel for a multiview screen).
        val hold: ((String, String) -> Unit)? = if (pickMode) null else { key, label -> groupHeld(key, label) }
        GroupMenu.render(groupList, g, palette, 15f, { selectedGroup }, hold) { showGroup(it, focusCurrent = false) }
    }

    /**
     * A view's channels in the usual order. The one place a view is filtered: the hidden groups are worked out
     * once here, never per channel (that froze the app on large lists).
     */
    private fun usualRows(g: PlaylistRepository.Guide, key: String): List<Row> {
        val hidden = hiddenGroups(g)
        return com.example.livetv.data.ChannelOrder.all(this, g)
            .filter { GroupMenu.shows(key, it.channel, favorites, hidden) }
            .map { Row(it.number, it.position, it.channel) }
    }

    /** The usual order, then the user's own order for that view if they made one. */
    private fun rowsFor(g: PlaylistRepository.Guide, key: String): MutableList<Row> =
        com.example.livetv.data.ViewOrder.apply(this, key, usualRows(g, key)) { it.channel.streamUrl }.toMutableList()

    /** Shows the list again with the highlight on the channel [url]. */
    private fun reshow(url: String) {
        val g = guide ?: return
        showGroup(selectedGroup, focusCurrent = false)
        val index = rowsFor(g, selectedGroup).indexOfFirst { it.channel.streamUrl == url }.coerceAtLeast(0)
        (epgGrid.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, dp(60))
        epgGrid.post { focusRow(index) }
    }

    // ---------------------------------------------------------------- arranging channels

    // ---------------------------------------------------------------- recording and reminder marks on the timeline

    private var marks: Map<String, List<com.example.livetv.recording.RecordingMarks.Mark>> = emptyMap()

    private val catchupDays by lazy { com.example.livetv.data.Catchup.lookup(this) }

    /** The channel's name, followed by a small mark when its past programs can be watched. */
    private fun channelLabel(channel: Channel): CharSequence {
        val name = overrides.name(channel)
        if (catchupDays(channel.streamUrl) <= 0) return name
        return android.text.SpannableString("$name  ↺").apply {
            val from = length - 1
            setSpan(android.text.style.ForegroundColorSpan(0xFF40C4FF.toInt()), from, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(1.35f), from, length, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), from, length, 0)
        }
    }

    private val twoLineGuide by lazy { SettingsStore(this).getBool("guide_two_line_titles", true) }

    private fun refreshMarks() {
        lifecycleScope.launch {
            marks = com.example.livetv.recording.RecordingMarks.load(this@EpgActivity)
            rowAdapter?.markVisible()
            if (movingAt < 0 && movingGroup == null) detailFor?.let { showDetail(it.first, it.second) }
        }
    }

    /** Draws on one program block the part of it that is recorded or scheduled on [url]. */
    private fun markCell(cell: ProgramCell, url: String, left: Int, right: Int) {
        val spans = marks[url].orEmpty().mapNotNull { m ->
            // pixels along the timeline; a recording with no set end reaches "now"
            val from = maxOf(pxAt(m.start), 0)
            val to = pxAt(m.end ?: maxOf(System.currentTimeMillis(), m.start))
            if (to <= left || from >= right) return@mapNotNull null
            val first = from >= left
            // The wording goes on the block the recording really begins in: "start a few minutes early" must not
            // push it into the sliver at the end of the program before.
            val slack = slotPx / 2                      // 15 minutes
            val named = from >= left - slack && from < right - slack
            val times = m.times()
            val labels = if (!named) emptyList() else when (m.kind) {
                Kind.RECORDING -> listOf("\u25CF REC  $times", "\u25CF REC", "\u25CF")
                Kind.SCHEDULED -> listOf("\u25CB SCHEDULED  $times", "\u25CB SCHEDULED", "\u25CB REC", "\u25CB")
                Kind.REMINDER -> listOf("REMINDER", "\u23F0")
            }
            ProgramCell.Span(
                (maxOf(from, left) - left).toFloat(), (minOf(to, right) - left).toFloat(), m.live, m.kind == Kind.REMINDER,
                startEdge = first && pxAt(m.start) >= 0, endEdge = m.end != null && to <= right, labels = labels)
        }
        // A marked block keeps its title on one line, below the wording. A sliver (the few minutes of early start or
        // late finish spilling into a neighbour) is drawn but leaves that block's title where it was.
        val marked = spans.any { it.to - it.from > dp(24) }
        cell.setPadding(dp(8), if (marked) dp(13) else 0, dp(8), 0)
        cell.maxLines = if (marked || (cell.tag != null && !twoLineGuide)) 1 else 2
        cell.mark(spans)
    }

    private var movingAt = -1                 // the row being moved, or -1
    private var movingGroup: String? = null   // the group row being moved (its key), or null
    private var movingGroupName = ""
    private var putGroupsBack: () -> Unit = {}

    private fun groupHeld(key: String, label: String) {
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle(label)
            .setItems(arrayOf("Move group")) { _, _ -> startGroupMove(key, label) }
            .show()
    }

    private fun startGroupMove(key: String, label: String) {
        movingGroup = key
        movingGroupName = label
        placing = false
        putGroupsBack = GroupMenu.snapshotGroups(this, GroupMenu.playlistOf(key))
        detailTitle.text = "Moving group $label"
        detailMeta.text = "Up / Down to move it  \u2022  OK to put it there  \u2022  Back to cancel"
        detailDesc.text = ""
        detailProgress.visibility = View.INVISIBLE
        showMovingGroup()
        MoveBar.show(this, moving = { movingGroup != null }) { movingGroup?.let { groupList.findViewWithTag<View>(it) } }
    }

    /** Highlights the group being moved, with arrows to show that it is. */
    private fun showMovingGroup() {
        val key = movingGroup ?: return
        val row = groupList.findViewWithTag<Button>(key) ?: return
        row.text = "\u2195  $movingGroupName"
        row.post { row.requestFocus() }
    }

    private fun endGroupMove(keep: Boolean) {
        val key = movingGroup ?: return
        movingGroup = null
        if (!keep) putGroupsBack()
        buildGroups()
        shownState = arrangement()
        detailTitle.text = ""
        detailMeta.text = ""
        groupList.findViewWithTag<View>(key)?.let { row -> row.post { row.requestFocus() } }
        if (keep) Toast.makeText(this, "Moved", Toast.LENGTH_SHORT).show()
    }

    /** While a group is being moved, the remote does only that (like moving a channel). */
    private fun groupMoveKey(event: android.view.KeyEvent) {
        val key = movingGroup ?: return
        val g = guide ?: return endGroupMove(false)
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                val playlist = GroupMenu.playlistOf(key)
                val group = GroupMenu.groupOf(key)
                val shown = GroupMenu.shownGroups(this, g, playlist)
                val at = shown.indexOf(group)
                if (at < 0) return endGroupMove(false)
                val step = if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                GroupMenu.moveGroup(this, g, playlist, group, (at + step).mod(shown.size))
                buildGroups()
                showMovingGroup()
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER ->
                if (down) { if (event.repeatCount == 0) placing = true }
                else if (placing) endGroupMove(true)
            android.view.KeyEvent.KEYCODE_BACK -> if (!down) endGroupMove(false)
        }
    }
    private var placing = false               // OK went down while moving

    private fun startMove(row: Row) {
        val adapter = rowAdapter ?: return
        val index = adapter.rows.indexOfFirst { it.channel.streamUrl == row.channel.streamUrl }
        if (index < 0) return
        movingAt = index
        placing = false
        detailTitle.text = "Moving ${overrides.name(row.channel)}"
        detailMeta.text = "Up / Down to move it  \u2022  OK to put it there  \u2022  Back to cancel"
        detailDesc.text = ""
        detailProgress.visibility = View.INVISIBLE
        focusRow(index)
        MoveBar.show(this, moving = { movingAt >= 0 }) { epgGrid.findViewHolderForAdapterPosition(movingAt)?.itemView }
    }

    /** The move's instructions go; by touch no highlight comes along to replace them. */
    private fun clearMoveHeading() {
        detailTitle.text = ""
        detailMeta.text = ""
    }

    /** While moving, the remote does only that. */
    private fun moveKey(event: android.view.KeyEvent) {
        val adapter = rowAdapter ?: run { movingAt = -1; return }
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                val step = if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                val to = (movingAt + step).mod(adapter.rows.size)
                adapter.rows.add(to, adapter.rows.removeAt(movingAt))
                adapter.notifyItemMoved(movingAt, to)
                movingAt = to
                (epgGrid.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(to, dp(60))
                epgGrid.post { focusRow(to) }
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER ->
                if (down) { if (event.repeatCount == 0) placing = true }
                else if (placing) {
                    val url = adapter.rows[movingAt].channel.streamUrl
                    val order = com.example.livetv.data.ViewOrder
                    val moved = adapter.rows.map { it.channel.streamUrl }
                    val usual = usualRows(guide!!, selectedGroup).map { it.channel.streamUrl }
                    if (moved == usual) order.clear(this, selectedGroup) else order.save(this, selectedGroup, moved)
                    movingAt = -1
                    clearMoveHeading()
                    reshow(url)
                    Toast.makeText(this, "Moved", Toast.LENGTH_SHORT).show()
                }
            android.view.KeyEvent.KEYCODE_BACK -> if (!down) {
                val url = adapter.rows[movingAt].channel.streamUrl
                movingAt = -1
                clearMoveHeading()
                reshow(url)                                  // nothing was saved: it goes back
            }
        }
    }

    /** Groups switched off in Settings. */
    private fun hiddenGroups(g: PlaylistRepository.Guide): Set<String> {
        val s = SettingsStore(this)
        return g.groups.filter { !s.getBool("grp_show::$it", true) }.toSet()
    }

    private fun showGroup(key: String, focusCurrent: Boolean) {
        val g = guide ?: return
        selectedGroup = key
        if (!pickMode) com.example.livetv.data.ZapScope.opened(this, key)
        scrollSync.holdColumn = false
        GroupMenu.mark(groupList, key)
        shownState = arrangement()
        nextEnd = Long.MAX_VALUE
        moveGridTo(floorToSlot(System.currentTimeMillis()))

        val rows = rowsFor(g, key)
        rowAdapter = RowAdapter(g, rows).also { epgGrid.adapter = it }
        if (rows.isEmpty()) { detailTitle.text = "No channels here"; detailMeta.text = ""; detailDesc.text = "" }

        if (focusCurrent) {
            val idx = rows.indexOfFirst { it.channel.streamUrl == currentUrl }.coerceAtLeast(0)
            (epgGrid.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, dp(60))
            epgGrid.post { focusRow(idx) }
        }
    }

    /** Put focus on the row's program at [time] (by default the one on now), or its first cell. */
    private fun focusRow(index: Int, time: Long = 0L) {
        val lane = epgGrid.findViewHolderForAdapterPosition(index)?.itemView
            ?.findViewById<LinearLayout>(R.id.rowPrograms)
        if (lane == null) { epgGrid.postDelayed({ focusRow(index, time) }, 80); return }
        val at = pxAt(maxOf(time, System.currentTimeMillis()))
        val cells = (0 until lane.childCount).map { lane.getChildAt(it) }.filter { it.isFocusable }
        (cells.lastOrNull { (it.getTag(R.id.tag_cell_left) as? Int ?: 0) <= at } ?: cells.firstOrNull())?.requestFocus()
    }

    // ---------------------------------------------------------------- time header + now line

    private fun buildTimeHeader() {
        timeHeaderInner.removeAllViews()
        val slots = hoursShown * 60 / slotMinutes
        for (i in 0 until slots) {
            val t = gridStart + i.toLong() * slotMinutes * 60L * 1000L
            val midnight = Calendar.getInstance().apply { timeInMillis = t }
                .let { it.get(Calendar.HOUR_OF_DAY) == 0 && it.get(Calendar.MINUTE) == 0 }
            timeHeaderInner.addView(TextView(this).apply {
                // Over two weeks a bare time is ambiguous: midnight slots carry the weekday.
                text = if (midnight) dayTimeFmt.format(Date(t)) else labelFmt.format(Date(t))
                if (midnight) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(palette.text)
                textSize = 13f
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = ViewGroup.LayoutParams(slotPx, ViewGroup.LayoutParams.MATCH_PARENT)
            })
        }
    }

    /** Top-left label: today's date and time while you're near now, else the day you've scrolled to. */
    private fun updateDateLabel(scrollX: Int) {
        if (pxPerMin <= 0f) return
        val visible = gridStart + (scrollX / pxPerMin * 60_000f).toLong()
        val now = System.currentTimeMillis()
        val sameDay = dayFmt.format(Date(visible)) == dayFmt.format(Date(now))
        findViewById<TextView>(R.id.epgDate).text = if (sameDay) dateFmt.format(Date(now)) else dayFmt.format(Date(visible))
    }

    /** The vertical "now" line: grid x of the current time, minus how far the grid has scrolled. */
    private fun positionNowLine() {
        if (gridStart == 0L) return
        val base = dp(channelColDp)
        val x = base + pxAt(System.currentTimeMillis()) - scrollSync.scrollX
        val visible = x >= base && x < (nowLine.parent as View).width
        nowLine.visibility = if (visible) View.VISIBLE else View.GONE
        nowLine.translationX = x.toFloat()
    }

    // ---------------------------------------------------------------- description panel

    private var lastFocusAt = 0L
    private var pendingDetail: Runnable? = null

    /** Straight away for a single press; while presses keep coming, only where the highlight comes to rest. */
    private fun queueDetail(channel: Channel, program: Program?) {
        if (movingAt >= 0 || movingGroup != null) return
        pendingDetail?.let { handler.removeCallbacks(it) }
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - lastFocusAt < 200
        lastFocusAt = now
        if (!rapid) { showDetail(channel, program); return }
        pendingDetail = Runnable { showDetail(channel, program) }.also { handler.postDelayed(it, 150) }
    }

    private var detailFor: Pair<Channel, Program?>? = null

    private fun showDetail(channel: Channel, program: Program?) {
        detailFor = channel to program
        val name = overrides.name(channel)
        // Only touch the logo when the channel changed (a new image request on every key press is wasted work).
        if (channel.logoUrl != shownLogoUrl) {
            shownLogoUrl = channel.logoUrl
            if (channel.logoUrl.isNullOrBlank()) { detailLogo.dispose(); detailLogo.visibility = View.GONE }
            else { detailLogo.visibility = View.VISIBLE; detailLogo.load(channel.logoUrl) }
        }

        if (program == null) {
            detailTitle.text = name
            detailMeta.text = "No guide information"
            detailDesc.text = channel.group.orEmpty()
            detailProgress.visibility = View.INVISIBLE
            return
        }
        val now = System.currentTimeMillis()
        val mins = (program.stopMillis - program.startMillis) / 60000
        detailTitle.text = withoutLiveTag(program.title)
        detailMeta.text = "${labelFmt.format(Date(program.startMillis))} — ${labelFmt.format(Date(program.stopMillis))}" +
            "   $mins min   $name" + (catchupDays(channel.streamUrl).let { if (it > 0) "   ↺ Catch-up $it days" else "" }) + (marks[channel.streamUrl]?.firstOrNull { m ->
                com.example.livetv.recording.RecordingMarks.covers(m, program.startMillis, program.stopMillis)
            }?.let { m ->
                when (m.kind) {
                    Kind.RECORDING -> "      \u25CF Recording " + m.times()
                    Kind.SCHEDULED -> "      \u25CB Scheduled to record " + m.times()
                    Kind.REMINDER -> "      Reminder set"
                }
            } ?: "")
        detailDesc.text = program.description?.takeIf { it.isNotBlank() } ?: channel.group.orEmpty()
        if (program.isLiveAt(now)) {
            detailProgress.visibility = View.VISIBLE
            detailProgress.progress = (program.progressAt(now) * 1000).toInt()
        } else detailProgress.visibility = View.INVISIBLE
    }

    // ---------------------------------------------------------------- actions

    /** First OK tunes the channel behind the guide; OK again on the same channel confirms and closes the guide. */
    private fun play(channel: Channel) {
        if (pickMode) {          // choosing a channel for a multiview / picture-in-picture screen
            setResult(RESULT_OK, Intent()
                .putExtra(WatchActivity.EXTRA_URL, channel.streamUrl)
                .putExtra(WatchActivity.EXTRA_TITLE, overrides.name(channel))
                .putExtra(WatchActivity.EXTRA_USER_AGENT, channel.userAgent))
            finish()
            return
        }
        com.example.livetv.data.ZapScope.picked(this, selectedGroup)
        if (channel.streamUrl == currentUrl) { finish(); return }
        currentUrl = channel.streamUrl
        WatchActivity.tuneInPlace(channel.streamUrl, overrides.name(channel), channel.userAgent)
        rowAdapter?.refreshPlaying()
    }

    /** Long-press a program: record it, get a reminder before it starts, or star the channel. */
    private fun programMenu(row: Row, program: Program?) {
        PinDialog.guard(this, row.channel.streamUrl) { programOptions(row, program) }
    }

    private fun programOptions(row: Row, program: Program?) {
        val ch = row.channel
        val name = overrides.name(ch)
        val now = System.currentTimeMillis()
        val post = RecordUi.postPadMinutes(this)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        // the recordings under way for this very showing (two can overlap on a channel)
        val own = if (program == null) emptyList() else marks[ch.streamUrl].orEmpty().filter {
            it.live && com.example.livetv.recording.RecordingMarks.covers(it, program.startMillis, program.stopMillis)
        }.mapNotNull { it.key }
        val onAirOrOpen = program == null || program.startMillis <= now || own.isNotEmpty()
        if (onAirOrOpen && com.example.livetv.recording.RecordingService.isRecording(ch.streamUrl)) {
            options += "Stop recording this channel" to {
                val service = com.example.livetv.recording.RecordingService
                if (own.isEmpty()) service.stop(this, ch.streamUrl) else own.forEach { service.stopOne(this, it) }
                Toast.makeText(this, "Recording stopped", Toast.LENGTH_SHORT).show()
            }
        }
        // What is already set to record this showing (under way or scheduled).
        val mine = if (program == null) emptyList() else marks[ch.streamUrl].orEmpty().filter {
            it.kind != Kind.REMINDER &&
                com.example.livetv.recording.RecordingMarks.covers(it, program.startMillis, program.stopMillis)
        }
        val series = mine.firstNotNullOfOrNull { it.series }
        if (program != null) {
            val live = program.isLiveAt(now)
            val upcoming = program.startMillis > now
            if (!live && !upcoming) {
                Toast.makeText(this, "That program has already ended", Toast.LENGTH_SHORT).show()
                return
            }
            if (live && own.isNotEmpty()) {
                // already being recorded: only "Stop recording", above
            } else if (live) {
                options += "Record now until the program ends (+$post min)" to {
                    RecordUi.untilProgramEnd(this, ch, program.title, program.stopMillis)
                }
                options += "Record now until a set time…" to {
                    RecordUi.untilChosenTime(this, ch, program.title, program.stopMillis)
                }
            } else {
                // A showing that is already set to record offers to cancel that instead.
                val planned = mine.firstNotNullOfOrNull { it.planned }
                if (planned != null) options += "Cancel scheduled recording" to { cancelRecording(planned) }
                else if (mine.isEmpty()) {
                    options += "Record this program" to { recordOnce(ch, program) }
                    options += "Record this program until a set time\u2026" to {
                        RecordUi.untilChosenTime(this, ch, program.title, program.stopMillis, program.startMillis)
                    }
                }
            }
            // Only a showing that is part of a series offers to cancel the series.
            if (series == null) options += "Record series" to { recordSeries(ch, program) }
            else options += "Cancel series recordings" to { confirmCancelSeries(series, mine.firstNotNullOfOrNull { it.planned }) }
            if (upcoming) {
                val reminders = com.example.livetv.reminder.Reminders
                val key = reminders.keyFor(ch.streamUrl, program)
                options += if (reminders.get(this, key) == null) "Remind me" to { remind(row, program) }
                else "Cancel reminder" to {
                    reminders.remove(this, key)
                    refreshMarks()
                    Toast.makeText(this, "Reminder cancelled", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            // No guide data for this channel, so there's no program end to count from.
            options += "Record now until a set time…" to { RecordUi.untilChosenTime(this, ch, name, null) }
        }
        val kept = com.example.livetv.data.Catchup.days(this, ch.streamUrl)
        if (kept > 0 && !pickMode) {
            if (program != null && program.isLiveAt(now)) options += "Restart this program" to {
                CatchupUi.play(this, ch, program.title, program.startMillis, program.stopMillis)
            }
            options += "Past programs ($kept days)\u2026" to { CatchupUi.pastPrograms(this, ch, name) }
        }
        val starred = ch.streamUrl in favorites
        options += (if (starred) "Remove channel from favorites" else "Add channel to favorites") to { setFavorite(row, !starred) }
        if (!pickMode) options += "Move channel" to { startMove(row) }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(program?.title ?: overrides.name(ch))
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
    }

    private fun setFavorite(row: Row, starred: Boolean) {
        val url = row.channel.streamUrl
        // Where the highlight is, for putting it back if the channel leaves the list being shown.
        val at = currentFocus?.let { epgGrid.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
        lifecycleScope.launch {
            val dao = AppDatabase.get(this@EpgActivity).favoriteDao()
            if (starred) { dao.add(com.example.livetv.data.local.FavoriteEntity(url)); favorites.add(url) }
            else { dao.remove(url); favorites.remove(url); com.example.livetv.data.ViewOrder.forgetFavorite(this@EpgActivity, url) }
            val name = overrides.name(row.channel)
            Toast.makeText(this@EpgActivity,
                if (starred) "$name added to favorites" else "$name removed from favorites", Toast.LENGTH_SHORT).show()
            if (!starred && GroupMenu.isFavorites(selectedGroup)) {
                showGroup(selectedGroup, focusCurrent = false)
                val left = rowAdapter?.itemCount ?: 0
                if (left == 0) setPanelState(1)                    // nothing left: back to the groups
                else {
                    val next = at.coerceIn(0, left - 1)
                    (epgGrid.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(next, dp(60))
                    epgGrid.post { focusRow(next) }
                }
            }
            NameCleanup.offer(this@EpgActivity) {
                // New names can move rows: show the list again with the highlight on the same channel.
                reshow(url)
            }
        }
    }

    private fun remind(row: Row, program: Program) {
        val ok = com.example.livetv.reminder.Reminders.schedule(this, row.channel, overrides.name(row.channel), program)
        refreshMarks()
        Toast.makeText(this,
            if (ok) "Reminder set: ${program.title} at ${labelFmt.format(Date(program.startMillis))}"
            else "That program has already started", Toast.LENGTH_SHORT).show()
    }

    private fun cancelRecording(planned: com.example.livetv.data.local.ScheduledRecordingEntity) {
        lifecycleScope.launch {
            recordingManager.cancel(planned)          // for a series, only this showing
            refreshMarks()
            val series = if (planned.seriesRuleId != null) " (this showing only; the series stays on)" else ""
            Toast.makeText(this@EpgActivity, "Scheduled recording cancelled$series", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmCancelSeries(
        rule: com.example.livetv.data.local.SeriesRuleEntity,
        showing: com.example.livetv.data.local.ScheduledRecordingEntity?
    ) {
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Cancel series recordings?")
            .setMessage("\"${rule.titlePattern}\" on ${com.example.livetv.data.ChannelNames.from(this).current(rule.streamUrl, rule.channelName)}\n\nShowings that have not started are cancelled. " +
                "Recordings you already have are kept.")
            .setPositiveButton("Cancel series") { _, _ ->
                lifecycleScope.launch {
                    // this showing too, if it was set on its own before the series
                    if (showing != null && showing.seriesRuleId != rule.id && showing.startMillis > System.currentTimeMillis())
                        recordingManager.cancel(showing)
                    recordingManager.removeSeries(rule)
                    refreshMarks()
                    Toast.makeText(this@EpgActivity, "Series recordings cancelled", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Keep series", null)
            .create()
        dialog.show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun recordOnce(channel: Channel, program: Program) {
        lifecycleScope.launch {
            val id = recordingManager.schedule(channel, program.title, program.startMillis, program.stopMillis)
            val msg = when {
                id >= 0 -> "Recording scheduled: ${program.title}"
                id == com.example.livetv.recording.RecordingManager.NO_CONNECTION -> "No free connection: another recording is already set for that time"
                else -> "Already scheduled"
            }
            Toast.makeText(this@EpgActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun recordSeries(channel: Channel, program: Program) {
        lifecycleScope.launch {
            recordingManager.addSeriesRule(channel, program.title)
            GuideHolder.guide?.let { recordingManager.scanSeries(it) }
            Toast.makeText(this@EpgActivity, "Series recording on: ${program.title}", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- geometry

    private fun pxAt(timeMillis: Long): Int = ((timeMillis - gridStart) / 60000f * pxPerMin).roundToInt()

    private fun floorToSlot(now: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            val m = get(Calendar.MINUTE)
            set(Calendar.MINUTE, m - (m % slotMinutes))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    // ---------------------------------------------------------------- rows

    private fun spacer() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** One block of a row: a program, or an empty stretch. Positions are in pixels from the grid's left edge. */
    private class Segment(val left: Int, val right: Int, val program: Program?)

    private inner class RowAdapter(
        private val guide: PlaylistRepository.Guide,
        val rows: MutableList<Row>
    ) : RecyclerView.Adapter<RowAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val number: TextView = view.findViewById(R.id.rowNumber)
            val logo: ImageView = view.findViewById(R.id.rowLogo)
            val channelName: TextView = view.findViewById(R.id.rowChannel)
            val scroll: SyncHorizontalScrollView = view.findViewById(R.id.rowScroll)
            val programs: LinearLayout = view.findViewById(R.id.rowPrograms)
            // The row's whole timeline, and which stretch of it [first, last) currently has views.
            var segments: List<Segment> = emptyList()
            var first = 0
            var last = 0
            var row: Row? = null
            val lead: View = spacer()    // stands in for everything before the built stretch
            val trail: View = spacer()   // ...and after it
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_epg_row, parent, false))

        // Rows currently on screen. Two weeks of programs is thousands of cells per row, so each row builds
        // only the part of the timeline near what's visible and extends it as you scroll sideways.
        private val attached = HashSet<VH>()
        private val screenW = resources.displayMetrics.widthPixels

        // Settings > Appearance > TV guide
        private val look = SettingsStore(this@EpgActivity)
        private val showNumbers = look.getBool("guide_show_numbers", false)
        private val showNames = look.getBool("guide_show_names", true)
        private val twoLineNames = look.getBool("guide_two_line_names", true)
        private val twoLineTitles = look.getBool("guide_two_line_titles", true)
        private val highlightCurrent = look.getBool("guide_highlight_channel", true)

        override fun onViewAttachedToWindow(holder: VH) {
            attached.add(holder)
            holder.scroll.controller = scrollSync
            extend(holder, scrollSync.scrollX)      // it may have been scrolled past while out of sight
            markRow(holder)                         // marks may have changed meanwhile
        }

        override fun onViewDetachedFromWindow(holder: VH) { attached.remove(holder) }

        /** Called as the grid scrolls sideways: build the cells that are about to come into view. */
        fun onScrolled(x: Int) {
            if (attached.none { needsMore(it, x) }) return
            epgGrid.post { attached.forEach { extend(it, scrollSync.scrollX) } }     // not during a layout pass
        }

        /** Re-colour the visible channel names so the one now playing is highlighted. */
        fun refreshPlaying() {
            for (i in 0 until epgGrid.childCount) {
                val h = epgGrid.getChildViewHolder(epgGrid.getChildAt(i)) as? VH ?: continue
                val pos = h.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) continue
                val playing = rows[pos].channel.streamUrl == currentUrl
                h.number.setTextColor(if (playing && highlightCurrent) palette.accent else palette.textDim)
                h.channelName.setTextColor(if (playing && highlightCurrent) palette.accent else palette.text)
            }
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = rows[position]
            val channel = row.channel
            val playing = channel.streamUrl == currentUrl
            holder.number.text = row.number.toString()
            holder.number.setTextColor(if (playing && highlightCurrent) palette.accent else palette.textDim)
            holder.channelName.setTextColor(if (playing && highlightCurrent) palette.accent else palette.text)
            // The channel column keeps its width either way, so the program times stay lined up with the header:
            // without numbers the name gets their space.
            holder.number.visibility = if (showNumbers) View.VISIBLE else View.GONE
            (holder.logo.layoutParams as LinearLayout.LayoutParams).marginStart = if (showNumbers) 0 else dp(8)
            holder.channelName.layoutParams.width = dp(if (showNumbers) 128 else 158)
            holder.channelName.text = channelLabel(channel)
            holder.channelName.visibility = if (showNames) View.VISIBLE else View.INVISIBLE
            holder.channelName.maxLines = if (twoLineNames) 2 else 1
            if (channel.logoUrl.isNullOrBlank()) { holder.logo.dispose(); holder.logo.setImageDrawable(null) }
            else holder.logo.load(channel.logoUrl)
            holder.scroll.controller = scrollSync       // keep this row in sync
            fillLane(holder, row, scrollSync.scrollX)
        }

        /**
         * Lay out one channel's whole timeline as segments, then make views only for the ones around the screen.
         * Two weeks of cells in every row is what made holding the Down button stutter.
         */
        private fun fillLane(holder: VH, row: Row, x: Int) {
            val lane = holder.programs
            // Hand the old cells back to the pool instead of throwing them away: constructing a TextView is the
            // expensive part of binding a row.
            for (i in 0 until lane.childCount) {
                val c = lane.getChildAt(i)
                if (c is ProgramCell && cellPool.size < 300) cellPool.addLast(c)
            }
            lane.removeAllViews()
            holder.row = row
            holder.segments = timeline(row.channel)
            lane.addView(holder.lead)
            lane.addView(holder.trail)
            val from = x - screenW / 2
            holder.first = (holder.segments.indexOfFirst { it.right > from } - SPARE).coerceAtLeast(0)
            holder.last = holder.first
            extend(holder, x)
        }

        /** The whole row, left to right with no holes: programs, and gaps cut into blocks the D-pad can step through. */
        private fun timeline(channel: Channel): List<Segment> {
            val now = System.currentTimeMillis()
            val programs = channel.tvgId?.let { guide.epg[it] }.orEmpty()
            val total = pxAt(gridEnd)
            val out = ArrayList<Segment>()
            // Empty stretches: 1-hour blocks for the next 12 hours, 3-hour blocks to 2 days out, then 12-hour blocks.
            val chunk = slotPx * 2
            val near = pxAt(gridStart + 12L * 60L * 60L * 1000L)
            val mid = pxAt(gridStart + 48L * 60L * 60L * 1000L)
            fun gap(a: Int, b: Int) {
                var l = a
                while (l < b) {
                    val step = when { l < near -> chunk; l < mid -> chunk * 3; else -> chunk * 12 }
                    val r = minOf(l + step, b)
                    out.add(Segment(l, r, null)); l = r
                }
            }

            var cursor = 0
            var first = true
            for (p in programs) {
                if (p.stopMillis <= now) continue          // already over: not shown, cannot be selected
                // What is on now fills from the left edge.
                val start = if (p.startMillis <= now) gridStart else p.startMillis
                val stop = p.stopMillis.coerceAtMost(gridEnd)
                if (stop <= gridStart || start >= gridEnd || stop <= start) continue
                val left = maxOf(pxAt(start), cursor)          // overlapping listings: don't double-count
                val right = pxAt(stop)
                if (right <= left) continue
                if (left > cursor) gap(cursor, left)
                out.add(Segment(left, right, p))
                cursor = right
                if (first) { nextEnd = minOf(nextEnd, p.stopMillis); first = false }
            }
            if (cursor < total) gap(cursor, total)
            return out
        }

        // Built stretch: half a screen behind to one screen ahead of the left edge, plus two spare cells each side so the D-pad
        // always finds its neighbour already there.
        private fun wantedFirst(h: VH, x: Int): Int {
            var i = h.first
            while (i > 0 && h.segments[i - 1].right > x - screenW / 2) i--
            return if (i < h.first) (i - SPARE).coerceAtLeast(0) else h.first
        }

        private fun wantedLast(h: VH, x: Int): Int {
            var i = h.last
            while (i < h.segments.size && h.segments[i].left < x + screenW) i++
            return if (i > h.last) (i + SPARE).coerceAtMost(h.segments.size) else h.last
        }

        private fun needsMore(h: VH, x: Int) = wantedFirst(h, x) < h.first || wantedLast(h, x) > h.last

        /** Only ever adds cells, so whichever one is highlighted stays put. */
        private fun extend(h: VH, x: Int) {
            val row = h.row ?: return
            val lane = h.programs
            val first = wantedFirst(h, x)
            val last = wantedLast(h, x)
            while (h.last < last) {
                lane.addView(cell(row, h.segments[h.last]), lane.childCount - 1)
                h.last++
            }
            while (h.first > first) {
                h.first--
                lane.addView(cell(row, h.segments[h.first]), 1)
            }
            resize(h.lead, h.segments.getOrNull(h.first)?.left ?: 0)
            val end = h.segments.lastOrNull()?.right ?: 0
            resize(h.trail, end - (h.segments.getOrNull(h.last - 1)?.right ?: end))
        }

        private fun resize(v: View, width: Int) {
            if (v.layoutParams.width == width) return
            v.layoutParams.width = width
            v.requestLayout()
        }

        private fun cellBackground(): StateListDrawable {
            fun box(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(6).toFloat() }
            val wash = if (palette.text == 0xFF16181D.toInt()) 0x22000000 else 0x33FFFFFF
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), box(palette.focusBg))
                addState(intArrayOf(), box(wash))
            }
        }

        private fun colors(normal: Int) = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(palette.focusText, normal))

        // Text colours are shared by every cell (they never change per cell), and cell views are pooled.
        private val colorsNormal by lazy { colors(palette.text) }
        private val colorsDim by lazy { colors(palette.textDim) }
        private val cellPool = ArrayDeque<ProgramCell>()

        private fun obtainCell(): ProgramCell = cellPool.removeLastOrNull() ?: ProgramCell(this@EpgActivity).apply {
            textSize = 13f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            background = cellBackground()
            isFocusable = true
            isFocusableInTouchMode = false
        }

        private fun cellParams(widthPx: Int) =
            // width + the 2dp gap = the cell's true span, so times stay aligned across hundreds of cells
            LinearLayout.LayoutParams((widthPx - dp(2)).coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginEnd = dp(2) }

        /**
         * Only as much of a title as could possibly show in the cell. Android's cost of shortening a title with "…"
         * grows steeply with its length, and that was a large part of the delay while scrolling.
         */
        private fun fitted(title: String, widthPx: Int, lines: Int): String {
            val perLine = ((widthPx / resources.displayMetrics.density - 16) / 5.5f).toInt()
            if (perLine < 2) return ""                       // too narrow to read anything
            val most = perLine * lines
            return if (title.length <= most) title else title.take(most).trimEnd() + "…"
        }

        private fun cell(row: Row, segment: Segment): TextView = obtainCell().apply {
            hideLeft(0)
            val program = segment.program
            if (program != null) {
                maxLines = if (twoLineTitles) 2 else 1
                text = fitted(withoutLiveTag(program.title), segment.right - segment.left, maxLines)
                setTextColor(colorsNormal)      // on-air programs look like the rest; the red time line shows "now"
            } else {
                maxLines = 2
                text = "No guide information"
                setTextColor(colorsDim)
            }
            tag = program                       // a pooled view may still carry a program from before
            setTag(R.id.tag_cell_left, segment.left)
            layoutParams = cellParams(segment.right - segment.left)
            setOnFocusChangeListener { _, has -> if (has) { queueDetail(row.channel, program) } }
            setOnClickListener { play(row.channel) }
            onHold { programMenu(row, program) }   // OK or a finger held → record / remind
            markCell(this, row.channel.streamUrl, segment.left, segment.right)
        }

        /** Re-draws the recording marks on the blocks already built. */
        fun markVisible() {
            for (i in 0 until epgGrid.childCount) markRow(epgGrid.getChildViewHolder(epgGrid.getChildAt(i)) as? VH ?: continue)
        }

        private fun markRow(holder: VH) {
            val url = holder.row?.channel?.streamUrl ?: return
            val lane = holder.programs
            for (i in 0 until lane.childCount) {
                val block = lane.getChildAt(i) as? ProgramCell ?: continue
                val left = block.getTag(R.id.tag_cell_left) as? Int ?: continue
                markCell(block, url, left, left + block.layoutParams.width + dp(2))
            }
        }

        override fun getItemCount() = rows.size
    }

    companion object {
        const val EXTRA_CURRENT_URL = "extra_current_url"
        const val EXTRA_PICK = "extra_pick"          // return the chosen channel instead of tuning it
        private const val SPARE = 2
    }
}
