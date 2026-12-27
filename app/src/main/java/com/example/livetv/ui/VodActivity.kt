package com.example.livetv.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.example.livetv.R
import com.example.livetv.auth.AccountType
import com.example.livetv.auth.CredentialStore
import com.example.livetv.xtream.XtreamClient
import kotlinx.coroutines.launch

/**
 * Movies and TV Shows on demand, straight from the provider's Xtream catalog.
 * Left: categories. Right: titles; for shows, OK opens the episode list; OK on a movie or an
 * episode plays it. Back goes episodes → titles → close.
 */
@UnstableApi
class VodActivity : OverlayActivity() {

    private data class Row(
        val title: String, val meta: String?, val plot: String?, val image: String?, val onClick: () -> Unit
    )

    private lateinit var palette: Palette
    private lateinit var categoryList: LinearLayout
    private lateinit var list: RecyclerView
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private var client: XtreamClient? = null

    private lateinit var mode: String                 // MODE_MOVIES or MODE_SERIES
    private val isMovies get() = mode == MODE_MOVIES
    private var categoryName = ""
    private var titlesRows: List<Row> = emptyList()   // kept so Back from episodes restores them
    private var showingEpisodes = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vod)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_MOVIES
        categoryList = findViewById(R.id.vodCategoryList)
        list = findViewById(R.id.vodList)
        titleView = findViewById(R.id.vodTitle)
        status = findViewById(R.id.vodStatus)
        list.layoutManager = LinearLayoutManager(this)

        palette = Themes.current(this)
        val a = Themes.panelAlpha(this)
        findViewById<View>(R.id.vodCategoriesPanel).setBackgroundColor(palette.groupsPanel(a))
        findViewById<View>(R.id.vodContentPanel).setBackgroundColor(palette.contentPanel(a))
        titleView.setTextColor(palette.text)
        status.setTextColor(palette.textDim)
        titleView.text = if (isMovies) "Movies" else "TV Shows"

        val acct = com.example.livetv.data.PlaylistStore.enabled(this).firstOrNull { it.account.type == AccountType.XTREAM }?.account
            ?: CredentialStore(this).load()
        if (acct == null || acct.type != AccountType.XTREAM) {
            status.text = "Movies and TV shows need an Xtream Codes login.\n(M3U playlists only carry live channels.)"
            return
        }
        client = XtreamClient(acct.host, acct.username, acct.password)
        loadCategories()
    }

    private fun loadCategories() {
        val c = client ?: return
        status.text = "Loading…"
        lifecycleScope.launch {
            val cats = runCatching { if (isMovies) c.movieCategories() else c.seriesCategories() }
            cats.onFailure { status.text = "Couldn't load the catalog: ${com.example.livetv.data.ErrorText.of(it)}"; return@launch }
            val list = cats.getOrThrow().sortedBy { it.name.lowercase() }
            if (list.isEmpty()) {
                status.text = if (isMovies) "No movies on this account" else "No TV shows on this account"
                return@launch
            }
            status.text = ""
            categoryList.removeAllViews()
            list.forEachIndexed { i, cat -> addCategory(cat, focus = i == 0) }
            (0 until categoryList.childCount).map { categoryList.getChildAt(it) }.chainVertically()
            // Open the first category so the right side isn't empty (not one that needs the PIN).
            list.firstOrNull { !com.example.livetv.data.ChannelPrefs.lockedCategory(this@VodActivity, it.name) }?.let { showCategory(it) }
        }
    }

    private fun addCategory(cat: XtreamClient.Category, focus: Boolean) {
        val b = Button(this).apply {
            text = cat.name
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            textSize = 15f
            minHeight = 0; minimumHeight = 0
            stateListAnimator = null
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = palette.rowBackground(dp(8).toFloat())
            setTextColor(palette.titleColors())
            tag = cat.id
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) }
            setOnClickListener { showCategory(cat) }
        }
        categoryList.addView(b)
        if (focus) b.requestFocus()
    }

    private val unlockedCategories = HashSet<String>()      // asked once per visit

    private fun showCategory(cat: XtreamClient.Category) {
        if (cat.id !in unlockedCategories && com.example.livetv.data.ChannelPrefs.lockedCategory(this, cat.name)) {
            PinDialog.require(this, "This category is locked. Enter your PIN to open it.") {
                unlockedCategories += cat.id
                showCategory(cat)
            }
            return
        }
        val c = client ?: return
        categoryName = cat.name
        showingEpisodes = false
        for (i in 0 until categoryList.childCount)
            categoryList.getChildAt(i).isSelected = categoryList.getChildAt(i).tag == cat.id
        titleView.text = (if (isMovies) "Movies" else "TV Shows") + "  •  " + cat.name
        list.adapter = null
        status.text = "Loading…"
        lifecycleScope.launch {
            val items = runCatching { if (isMovies) c.movies(cat.id) else c.series(cat.id) }
            items.onFailure { status.text = "Couldn't load: ${com.example.livetv.data.ErrorText.of(it)}"; return@launch }
            val rows = items.getOrThrow().map { v ->
                Row(
                    title = v.name,
                    meta = listOfNotNull(v.year?.take(4), v.rating?.takeIf { it != "0" }?.let { "★ $it" })
                        .joinToString("   ").ifBlank { null },
                    plot = v.plot, image = v.poster,
                    onClick = { if (isMovies) playMovie(c, v) else openSeries(c, v) }
                )
            }
            titlesRows = rows
            status.text = if (rows.isEmpty()) "Nothing in this category" else ""
            list.adapter = RowAdapter(rows)
        }
    }

    private fun openSeries(c: XtreamClient, show: XtreamClient.VodItem) {
        titleView.text = show.name
        list.adapter = null
        status.text = "Loading episodes…"
        lifecycleScope.launch {
            val eps = runCatching { c.episodes(show.id) }
            eps.onFailure { status.text = "Couldn't load episodes: ${com.example.livetv.data.ErrorText.of(it)}"; return@launch }
            episodeQueue = eps.getOrThrow().map { e -> c.episodeUrl(e) to "${show.name} — S${e.season}E${e.number}" }
            val rows = eps.getOrThrow().map { e ->
                // Providers often prefix the title with "<Show> - S01E01 - "; the S/E label already says it.
                val clean = e.title.replace(Regex("^.*?[-–]\\s*S\\d+\\s*E\\d+\\s*[-–]\\s*", RegexOption.IGNORE_CASE), "")
                    .ifBlank { e.title }
                Row(
                    title = "S${e.season} · E${e.number}   $clean",
                    meta = e.duration, plot = e.plot, image = e.image ?: show.poster,
                    onClick = { play(c.episodeUrl(e), "${show.name} — S${e.season}E${e.number}") }
                )
            }
            showingEpisodes = true
            status.text = if (rows.isEmpty()) "No episodes found" else ""
            list.adapter = RowAdapter(rows)
            list.post { list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun playMovie(c: XtreamClient, m: XtreamClient.VodItem) = play(c.movieUrl(m), m.name)

    private fun play(url: String, title: String) {
        startActivity(Intent(this, WatchActivity::class.java).apply {
            putExtra(WatchActivity.EXTRA_URL, url)
            putExtra(WatchActivity.EXTRA_TITLE, title)
            putExtra(WatchActivity.EXTRA_IS_VOD, true)
            putExtra(WatchActivity.EXTRA_VOD_MODE, mode)
        })
    }

    /** Like a channel, an adult category relocks when the screen is left (Home, standby, another app). */
    override fun onStop() {
        super.onStop()
        unlockedCategories.clear()
        if (com.example.livetv.data.ChannelPrefs.lockedCategory(this, categoryName)) {
            list.adapter = null
            titlesRows = emptyList()
            showingEpisodes = false
            status.text = "Locked. Choose the category and enter your PIN."
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingEpisodes) {            // episodes → back to the titles in this category
            showingEpisodes = false
            titleView.text = (if (isMovies) "Movies" else "TV Shows") + "  •  " + categoryName
            status.text = ""
            list.adapter = RowAdapter(titlesRows)
            return
        }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private inner class RowAdapter(private val rows: List<Row>) : RecyclerView.Adapter<RowAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val poster: ImageView = v.findViewById(R.id.vodPoster)
            val title: TextView = v.findViewById(R.id.vodItemTitle)
            val meta: TextView = v.findViewById(R.id.vodItemMeta)
            val plot: TextView = v.findViewById(R.id.vodItemPlot)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_vod, parent, false))

        override fun onBindViewHolder(h: VH, position: Int) {
            val r = rows[position]
            h.itemView.background = palette.rowBackground(dp(8).toFloat())
            h.title.setTextColor(palette.titleColors())
            h.meta.setTextColor(palette.dimColors())
            h.plot.setTextColor(palette.dimColors())
            h.title.text = r.title
            h.meta.text = r.meta.orEmpty(); h.meta.visibility = if (r.meta == null) View.GONE else View.VISIBLE
            h.plot.text = r.plot.orEmpty(); h.plot.visibility = if (r.plot.isNullOrBlank()) View.GONE else View.VISIBLE
            if (r.image.isNullOrBlank()) { h.poster.dispose(); h.poster.setImageDrawable(null) } else h.poster.load(r.image)
            h.itemView.isFocusable = true
            h.itemView.isFocusableInTouchMode = false
            h.itemView.setOnClickListener { r.onClick() }
        }

        override fun getItemCount() = rows.size
    }

    companion object {
        const val EXTRA_MODE = "vod_mode"
        const val MODE_MOVIES = "movies"
        const val MODE_SERIES = "series"
        /** The episodes of the show last opened, in order (address to title): used to play the next one. */
        var episodeQueue: List<Pair<String, String>> = emptyList()
    }
}
