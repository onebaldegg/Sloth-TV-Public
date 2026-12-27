package com.example.livetv.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import coil.dispose
import coil.load
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.livetv.playback.LastChannelStore
import com.example.livetv.auth.Account
import com.example.livetv.auth.CredentialStore
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.ChannelEntity
import com.example.livetv.data.local.FavoriteEntity
import com.example.livetv.model.Channel
import com.example.livetv.recording.RecordingManager
import com.example.livetv.search.SearchIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Entry point. Routes to login when logged out; on a cold start opens straight
 * into the last-watched channel, then loads the guide behind it. The channel list
 * is filtered by the selected group chip AND the search box together.
 */
@UnstableApi
class MainActivity : OverlayActivity() {

    private lateinit var channelList: RecyclerView
    private lateinit var logout: Button
    private lateinit var guideButton: Button
    private lateinit var recordingsButton: Button
    private lateinit var settingsButton: Button
    private lateinit var status: TextView
    private lateinit var groupBar: LinearLayout
    private lateinit var search: EditText

    private val repo = PlaylistRepository()
    private val store by lazy { CredentialStore(this) }
    private val db by lazy { AppDatabase.get(this) }
    private val recordingManager by lazy { RecordingManager(this) }

    private var currentGuide: PlaylistRepository.Guide? = null
    private val favorites = mutableSetOf<String>()

    // Which playlist and group is listed (see GroupMenu).
    private val lastChannel by lazy { LastChannelStore(this) }
    private var selectedGroup: String = GroupMenu.DEFAULT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val account = store.load()
        if (account == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(com.example.livetv.R.layout.activity_main)
        channelList = findViewById(com.example.livetv.R.id.channelList)
        logout = findViewById(com.example.livetv.R.id.logout)
        guideButton = findViewById(com.example.livetv.R.id.guide)
        recordingsButton = findViewById(com.example.livetv.R.id.recordings)
        settingsButton = findViewById(com.example.livetv.R.id.settings)
        status = findViewById(com.example.livetv.R.id.status)
        groupBar = findViewById(com.example.livetv.R.id.groupBar)
        search = findViewById(com.example.livetv.R.id.search)

        channelList.layoutManager = LinearLayoutManager(this)
        logout.setOnClickListener { confirmLogout() }
        guideButton.setOnClickListener { openGuide() }
        recordingsButton.setOnClickListener {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }
        settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(com.example.livetv.R.id.searchButton).setOnClickListener {
            search.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(search, 0)
        }
        findViewById<Button>(com.example.livetv.R.id.movies).setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra(VodActivity.EXTRA_MODE, VodActivity.MODE_MOVIES))
        }
        findViewById<Button>(com.example.livetv.R.id.shows).setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra(VodActivity.EXTRA_MODE, VodActivity.MODE_SERIES))
        }
        // Menu order top→bottom; chained so Down always reaches Settings and Log out.
        findViewById<Button>(com.example.livetv.R.id.assistantButton).setOnClickListener {
            startActivity(Intent(this, AssistantActivity::class.java))
        }
        for ((id, view) in menuIds)
            findViewById<View>(view).setTag(com.example.livetv.R.id.tag_long_press, Runnable { mainMenu.arrange(id) })
        mainMenu.apply()
        wireSearch()
        applyTheme()

        loadGuide(account)
    }

    private val menuIds = mapOf("sloth" to com.example.livetv.R.id.assistantButton, "tv" to com.example.livetv.R.id.guide,
        "movies" to com.example.livetv.R.id.movies, "shows" to com.example.livetv.R.id.shows,
        "recordings" to com.example.livetv.R.id.recordings, "settings" to com.example.livetv.R.id.settings)
    private val mainMenu by lazy { MainMenu(this, menuIds, com.example.livetv.R.id.logout) }

    private val holdOk = HoldOk()

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        mainMenu.handleKey(event) || holdOk.handle(event, currentFocus) || super.dispatchKeyEvent(event)

    // --- theme + transparency ---
    private lateinit var palette: Palette
    private var initialFocusDone = false

    private fun applyTheme() {
        palette = Themes.current(this)
        val a = Themes.panelAlpha(this)
        val f = findViewById<View>(com.example.livetv.R.id.navPanel)
        f.setBackgroundColor(palette.navPanel(a))
        findViewById<View>(com.example.livetv.R.id.groupsPanel).setBackgroundColor(palette.groupsPanel(a))
        findViewById<View>(com.example.livetv.R.id.contentPanel).setBackgroundColor(palette.contentPanel(a))
        findViewById<TextView>(com.example.livetv.R.id.appTitle).setTextColor(palette.text)
        status.setTextColor(palette.text)
        search.setTextColor(palette.text)
        search.setHintTextColor(palette.textDim)
        listOf(findViewById(com.example.livetv.R.id.assistantButton), guideButton, findViewById(com.example.livetv.R.id.movies),
            findViewById(com.example.livetv.R.id.shows), recordingsButton, settingsButton, logout)
            .forEach { styleRow(it) }
    }


    /** Flat left-aligned menu/group row: highlight box + auto-contrasting text. */
    private fun styleRow(b: Button) {
        b.isAllCaps = false
        b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        b.textSize = 16f
        b.minHeight = 0
        b.minimumHeight = 0
        b.stateListAnimator = null
        b.setPadding(dp(14), dp(10), dp(14), dp(10))
        b.background = palette.rowBackground(dp(8).toFloat())
        b.setTextColor(palette.titleColors())
    }

    override fun onPause() {
        super.onPause()
        // Another translucent screen (Settings) is opening over us: hide our panels so the
        // two layers don't show through each other.
        findViewById<View?>(com.example.livetv.R.id.overlayRoot)?.visibility = View.INVISIBLE
    }

    /** Groups switched off in Settings → Playlist → Manage groups. */
    private val hiddenGroups: Set<String>
        get() {
            val s = com.example.livetv.settings.SettingsStore(this)
            return currentGuide?.channels.orEmpty().map { it.group ?: "Uncategorized" }.distinct()
                .filter { !s.getBool("grp_show::$it", true) }.toSet()
        }

    override fun onResume() {
        super.onResume()
        findViewById<View?>(com.example.livetv.R.id.overlayRoot)?.visibility = View.VISIBLE
        // Pick up theme/transparency changes and Manage groups changes.
        if (::palette.isInitialized) { applyTheme(); mainMenu.apply() }
        // Playlists or group names may have changed in Settings.
        GuideHolder.guide?.let { if (it !== currentGuide) currentGuide = it }
        val guide = currentGuide ?: return
        if (!GroupMenu.exists(this, guide, selectedGroup)) selectedGroup = GroupMenu.fallback(this, guide, favorites)
        buildGroupBar(guide)
        applyAndRender()
    }

    private fun loadGuide(account: Account) {
        setStatus(getString(com.example.livetv.R.string.loading))
        lifecycleScope.launch {
            favorites.clear()
            favorites.addAll(db.favoriteDao().allUrls())
            // The overlay opens on every OK press: reuse a recent guide instead of refetching.
            GuideHolder.guide?.let { g ->
                if (System.currentTimeMillis() - GuideHolder.loadedAt < 30 * 60 * 1000L) {
                    publishGuide(g); return@launch
                }
            }
            // Show saved channels instantly; the network refresh below replaces them.
            if (currentGuide == null) {
                val saved = withContext(Dispatchers.IO) { db.channelDao().forAccount(account.key) }
                    .map { it.toChannel() }
                if (saved.isNotEmpty()) publishGuide(PlaylistRepository.Guide(saved, emptyMap()))
            }
            try {
                val guide = com.example.livetv.data.GuideLoader.load(this@MainActivity, force = true)
                    ?: error("No playlist could be loaded")
                cacheChannels(account.key, guide.channels)
                publishGuide(guide)
            } catch (e: Exception) {
                val cached = db.channelDao().forAccount(account.key).map { it.toChannel() }
                if (cached.isNotEmpty()) {
                    publishGuide(PlaylistRepository.Guide(cached, emptyMap()))
                    toast("Offline — showing saved channels")
                } else {
                    setStatus(getString(com.example.livetv.R.string.load_failed, com.example.livetv.data.ErrorText.of(e, "")))
                }
            }
        }
    }

    private fun publishGuide(guide: PlaylistRepository.Guide) {
        currentGuide = guide
        GuideHolder.guide = guide
        status.visibility = View.GONE
        if (!GroupMenu.exists(this, guide, selectedGroup)) selectedGroup = GroupMenu.fallback(this, guide, favorites)
        buildGroupBar(guide)
        applyAndRender()
        if (!initialFocusDone) { initialFocusDone = true; GroupMenu.focusTarget(groupBar)?.requestFocus() }
        // Any series-record rules schedule their upcoming airings now.
        lifecycleScope.launch { runCatching { recordingManager.scanSeries(guide) } }
    }

    // --- groups column ---
    private fun buildGroupBar(guide: PlaylistRepository.Guide) {
        GroupMenu.render(groupBar, guide, palette, 16f, { selectedGroup }) {
            selectedGroup = it
            applyAndRender()
        }
    }

    /** Compose group filter + search into the displayed list. */
    private fun applyAndRender() {
        val guide = currentGuide ?: return
        val hidden = hiddenGroups
        var list = guide.channels.filter { GroupMenu.shows(selectedGroup, it, favorites, hidden) }

        val query = search.text?.toString().orEmpty()
        if (query.isNotBlank()) {
            val allowed = SearchIndex(guide).search(query).mapTo(HashSet()) { it.streamUrl }
            list = list.filter { it.streamUrl in allowed }
        }

        render(guide, list)
    }

    private fun render(guide: PlaylistRepository.Guide, channels: List<Channel>) {
        channels.forEach { it.isFavorite = it.streamUrl in favorites }
        val ordered = channels.sortedWith(
            compareByDescending<Channel> { it.isFavorite }
                .thenBy(com.example.livetv.data.NameOrder) { com.example.livetv.data.ChannelOverrides.get(this).name(it) }
        )
        // Your own order for this view, if you made one in the TV guide.
        val arranged = com.example.livetv.data.ViewOrder.apply(this, selectedGroup, ordered) { it.streamUrl }
        channelList.adapter = ChannelAdapter(
            guide, arranged, palette, com.example.livetv.data.ChannelOverrides.get(this),
            onClick = { openPlayer(it) },
            onToggleFavorite = { toggleFavorite(it) }
        )
    }

    private fun wireSearch() {
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = applyAndRender()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private suspend fun cacheChannels(accountKey: String, channels: List<Channel>) {
        val rows = channels.map {
            ChannelEntity(
                streamUrl = it.streamUrl, accountKey = accountKey, name = it.name,
                group = it.group, logoUrl = it.logoUrl, tvgId = it.tvgId, userAgent = it.userAgent
            )
        }
        withContext(Dispatchers.IO) { db.channelDao().replaceForAccount(accountKey, rows) }
    }

    private fun toggleFavorite(channel: Channel) {
        lifecycleScope.launch {
            if (channel.streamUrl in favorites) {
                favorites.remove(channel.streamUrl)
                db.favoriteDao().remove(channel.streamUrl)
                com.example.livetv.data.ViewOrder.forgetFavorite(this@MainActivity, channel.streamUrl)
                toast("Removed from favorites")
            } else {
                favorites.add(channel.streamUrl)
                db.favoriteDao().add(FavoriteEntity(channel.streamUrl))
                toast("Added to favorites")
            }
            applyAndRender()
            NameCleanup.offer(this@MainActivity) { applyAndRender() }
        }
    }

    private fun openGuide() = startActivity(
        Intent(this, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_CURRENT_URL, lastChannel.load()?.url)
    )

    private fun openPlayer(channel: Channel) {
        com.example.livetv.data.ZapScope.picked(this, selectedGroup)
        startActivity(Intent(this, WatchActivity::class.java).apply {
            putExtra(WatchActivity.EXTRA_URL, channel.streamUrl)
            putExtra(WatchActivity.EXTRA_TITLE, com.example.livetv.data.ChannelOverrides.get(this@MainActivity).name(channel))
            putExtra(WatchActivity.EXTRA_USER_AGENT, channel.userAgent)
        })
    }

    private fun confirmLogout() = LogoutDialog.confirm(this) { logoutNow() }

    private fun logoutNow() {
        store.logout()
        startActivity(Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun setStatus(text: String) {
        status.visibility = View.VISIBLE
        status.text = text
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun ChannelEntity.toChannel() = Channel(
        tvgId = tvgId, name = name, logoUrl = logoUrl, group = group,
        streamUrl = streamUrl, userAgent = userAgent
    )

    private class ChannelAdapter(
        private val guide: PlaylistRepository.Guide,
        private val items: List<Channel>,
        private val palette: Palette,
        private val overrides: com.example.livetv.data.ChannelOverrides,
        private val onClick: (Channel) -> Unit,
        private val onToggleFavorite: (Channel) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val logo: android.widget.ImageView = view.findViewById(com.example.livetv.R.id.channelLogo)
            val title: TextView = view.findViewById(com.example.livetv.R.id.channelName)
            val now: TextView = view.findViewById(com.example.livetv.R.id.nowPlaying)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(com.example.livetv.R.layout.item_channel, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val channel = items[position]
            val star = if (channel.isFavorite) "★ " else ""
            holder.title.text = star + overrides.name(channel)
            if (channel.logoUrl.isNullOrBlank()) { holder.logo.dispose(); holder.logo.setImageDrawable(null) }
            else holder.logo.load(channel.logoUrl)
            holder.now.text = guide.nowPlaying(channel)?.title ?: ""
            val r = 8f * holder.itemView.resources.displayMetrics.density
            holder.itemView.background = palette.rowBackground(r)
            holder.title.setTextColor(palette.titleColors())
            holder.now.setTextColor(palette.dimColors())
            holder.itemView.setOnClickListener { onClick(channel) }
            holder.itemView.setOnLongClickListener { onToggleFavorite(channel); true }
            holder.itemView.isFocusable = true
            holder.itemView.isFocusableInTouchMode = false
        }

        override fun getItemCount() = items.size
    }
}
