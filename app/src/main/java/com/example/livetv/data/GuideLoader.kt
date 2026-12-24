package com.example.livetv.data

import android.content.Context
import com.example.livetv.auth.AccountType
import com.example.livetv.model.Program
import com.example.livetv.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Loads every enabled playlist (channels + up to two weeks of EPG, plus any extra EPG sources you added),
 * merges them into one guide and shares it through [GuideHolder]. Each playlist's download is kept, so
 * switching one on/off or editing a group name doesn't refetch the others.
 */
object GuideLoader {

    private val mutex = Mutex()

    /** Downloads run here, not in a screen's scope, so leaving Settings does not cancel them. */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

    fun refreshDetached(context: Context, ids: Set<String>?): kotlinx.coroutines.Deferred<Outcome> {
        val app = context.applicationContext
        return scope.async { refresh(app, ids) }
    }

    private var epgJob: kotlinx.coroutines.Deferred<String>? = null

    /** True while every playlist is being downloaded, whoever asked for it. */
    @Volatile private var fullDownload = false

    /** A full guide download is under way, so another press of Update EPG has nothing to add. */
    @Synchronized fun epgUpdateRunning(): Boolean = fullDownload || epgJob?.isActive == true

    /** "Update EPG", kept running when Settings is left. A second request joins the one already running. */
    @Synchronized fun refreshEpgDetached(context: Context): kotlinx.coroutines.Deferred<String> {
        epgJob?.takeIf { it.isActive }?.let { return it }
        val app = context.applicationContext
        return scope.async { refreshEpg(app) }.also { epgJob = it }
    }

    /** Shown under each playlist in Settings: when it last loaded and how many channels, or why it failed. */
    fun playlistStatus(ctx: Context, id: String): String = SettingsStore(ctx).getString("pld_status::$id", "")
    private fun setPlaylistStatus(ctx: Context, id: String, text: String) = SettingsStore(ctx).setString("pld_status::$id", text)
    private val cache = HashMap<String, PlaylistRepository.Guide>()
    private val fetchedAt = HashMap<String, Long>()
    private var mergedKey = ""

    data class Outcome(val updated: Int, val channels: Int, val failed: Map<String, String>)

    private fun key(list: List<Playlist>) = list.joinToString("|") { "${it.id}:${it.epgExtra.joinToString(",")}" }

    suspend fun load(context: Context, force: Boolean = false): PlaylistRepository.Guide? = mutex.withLock {
        appContext = context.applicationContext
        val enabled = PlaylistStore.enabled(context)
        if (enabled.isEmpty()) return@withLock null
        startClock(context.applicationContext)
        val loaded = GuideHolder.guide != null && GuideHolder.loadedAt > 0 && key(enabled) == mergedKey
        if (!force && loaded) { scheduleStaleRefresh(context, enabled); return@withLock GuideHolder.guide }
        // Cold start: playlists come from the copy saved on the device (instant); only a missing copy is downloaded.
        val g = rebuild(context, enabled, emptySet()).first
        scheduleStaleRefresh(context, enabled)
        g
    }

    private var clock: kotlinx.coroutines.Job? = null

    /** The update intervals are checked for as long as the app runs, not only when a screen asks for the guide. */
    private fun startClock(app: Context) {
        if (clock?.isActive == true) return
        clock = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(CHECK_EVERY_MS)
                runCatching { checkDue(app) }
            }
        }
    }
    private const val CHECK_EVERY_MS = 5 * 60_000L

    /** Starts any update that is due. Does nothing before the guide has been loaded or while one is being loaded. */
    suspend fun checkDue(context: Context) {
        if (!mutex.tryLock()) return
        try {
            val enabled = PlaylistStore.enabled(context)
            if (GuideHolder.guide != null && enabled.isNotEmpty()) scheduleStaleRefresh(context, enabled)
        } finally { mutex.unlock() }
    }

    /** [checkDue] for a screen coming back, for instance after the TV has slept. */
    fun checkDueDetached(context: Context) {
        val app = context.applicationContext
        scope.launch { runCatching { checkDue(app) } }
    }

    private var appContext: Context? = null
    private var refreshQueued = false
    private var lastAutoRefresh = 0L
    private var startChecked = false

    /**
     * Honour the update intervals (Settings > EPG and Playlist settings) without making anyone wait: the guide that is
     * already loaded is used right away, and playlists that are due are re-downloaded quietly a few seconds later.
     */
    private fun scheduleStaleRefresh(ctx: Context, enabled: List<Playlist>) {
        val now = System.currentTimeMillis()
        if (refreshQueued || now - lastAutoRefresh < 30 * 60_000L) return
        val settings = SettingsStore(ctx)
        val epgHours = settings.getString("epg_update_hours", "24").toLongOrNull() ?: 24
        // "Update on app start": everything, once, the first time the guide is used after the app starts.
        val atStart = !startChecked && settings.getBool("epg_update_on_start", false)
        startChecked = true
        val due = if (atStart || now - lastOk(ctx) >= epgHours * 3_600_000L) enabled.map { it.id }.toSet()
        else enabled.filter { p ->
            val h = settings.getString("pld_update_hours::${p.id}", "8").toLongOrNull() ?: 8
            now - (fetchedAt[p.id] ?: 0L) >= h * 3_600_000L
        }.map { it.id }.toSet()
        if (due.isEmpty()) return
        refreshQueued = true
        android.util.Log.i("SlothEPG", "automatic update due for ${due.size} of ${enabled.size} playlists")
        val app = ctx.applicationContext
        scope.launch {
            try { kotlinx.coroutines.delay(4000); lastAutoRefresh = System.currentTimeMillis(); refresh(app, due) }
            finally { refreshQueued = false }
        }
    }

    private fun saveToDisk(ctx: Context, id: String, g: PlaylistRepository.Guide) {
        scope.launch(Dispatchers.IO) { GuideCache.save(ctx.applicationContext, id, g) }
    }

    // ---- EPG status (shown in Settings > EPG) ----
    private fun lastOk(ctx: Context) = SettingsStore(ctx).getString("epg_last_ok", "0").toLongOrNull() ?: 0L
    private fun setStatus(ctx: Context, text: String, ok: Boolean = false) {
        val s = SettingsStore(ctx)
        s.setString("epg_status", java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.getDefault()).format(java.util.Date()) + "  -  " + text)
        if (ok) s.setString("epg_last_ok", System.currentTimeMillis().toString())
    }
    fun statusText(ctx: Context): String {
        val s = SettingsStore(ctx).getString("epg_status", "No update yet")
        // "Updating" left behind with nothing running: the app was closed part way through.
        return if (UPDATING in s && !mutex.isLocked) s.substringBefore(UPDATING) + "The last update did not finish" else s
    }
    private fun setProgress(ctx: Context, what: String) = setStatus(ctx, "$UPDATING $what. This can take a few minutes.")
    private const val UPDATING = "Updating guide:"

    private fun describe(g: PlaylistRepository.Guide?): String {
        if (g == null) return "no channels"
        val programs = g.epg.values.sumOf { it.size }
        val withGuide = g.channels.count { c -> c.tvgId != null && !g.epg[c.tvgId].isNullOrEmpty() }
        return "%,d programs for %,d of %,d channels".format(programs, withGuide, g.channels.size)
    }

    /** "Update EPG": re-download just the guide data for every enabled playlist (channels are kept). */
    suspend fun refreshEpg(context: Context): String = mutex.withLock {
        val enabled = PlaylistStore.enabled(context)
        if (enabled.isEmpty()) { setStatus(context, "No playlists"); return@withLock statusText(context) }
        val failed = LinkedHashMap<String, String>()
        for ((i, p) in enabled.withIndex()) {
            setProgress(context, "${p.name} (${i + 1} of ${enabled.size})")
            try {
                val old = cache[p.id]
                if (old == null) { cache[p.id] = fetchOne(context, p); fetchedAt[p.id] = System.currentTimeMillis(); continue }
                val fetched = fetchEpgFor(p, old.channels, old)
                val fresh = fetched.guide
                if (fresh.epg.isEmpty()) failed[p.name] = "no guide data received"
                else {
                    cache[p.id] = fresh; saveToDisk(context, p.id, fresh)
                    if (fetched.mainFailed) failed[p.name] = "the guide download failed, the saved guide was kept"
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { failed[p.name] = ErrorText.of(e) }
        }
        val g = rebuild(context, enabled, emptySet(), record = false).first
        val msg = if (failed.isEmpty()) "Updated: " + describe(g)
        else "Failed for " + failed.entries.joinToString { "${it.key} (${it.value})" } + (if (g != null) ". Kept: " + describe(g) else "")
        setStatus(context, msg, ok = failed.isEmpty())
        statusText(context)
    }

    /** "Clear EPG": drop all downloaded guide data (channels stay). */
    suspend fun clearEpg(context: Context): String = mutex.withLock {
        for (k in cache.keys.toList()) { cache[k] = PlaylistRepository.Guide(cache[k]!!.channels, emptyMap()); saveToDisk(context, k, cache[k]!!) }
        rebuild(context, PlaylistStore.enabled(context), emptySet(), record = false)
        setStatus(context, "EPG cleared")
        SettingsStore(context).setString("epg_last_ok", "0")
        statusText(context)
    }

    private class Fetched(val guide: PlaylistRepository.Guide, val mainFailed: Boolean)

    /** Downloads the guide data again. What a failed download would have given is filled from the saved [old] guide. */
    private suspend fun fetchEpgFor(p: Playlist, channels: List<com.example.livetv.model.Channel>, old: PlaylistRepository.Guide?): Fetched {
        val repo = PlaylistRepository()
        val a = p.account
        val url = if (a.type == AccountType.XTREAM) com.example.livetv.xtream.XtreamClient(a.host, a.username, a.password).epgUrl() else a.epgUrl
        val epg = HashMap<String, List<Program>>()
        if (url.isNotBlank()) epg.putAll(withContext(Dispatchers.IO) { repo.fetchEpg(url, channels) })
        val mainFailed = url.isNotBlank() && repo.epgFailed
        if (mainFailed) old?.epg?.forEach { (k, v) -> if (!k.startsWith("auto:")) epg.putIfAbsent(k, v) }
        val extraFailed = HashSet<String>()
        val matched = addExtraSources(p, channels, epg, extraFailed)
        if (extraFailed.isNotEmpty()) old?.epg?.forEach { (k, v) -> if (epg[k].isNullOrEmpty()) epg[k] = v }
        return Fetched(PlaylistRepository.Guide(matched, epg), mainFailed)
    }

    /**
     * Additional EPG sources fill in channels the main source doesn't cover: by channel id, and where the ids
     * differ by station call sign or name ([EpgNameMatch]). Returns the channels, with a listing id of their own
     * on those matched by name. Logs what each source adds.
     */
    private suspend fun addExtraSources(
        p: Playlist, original: List<com.example.livetv.model.Channel>, epg: HashMap<String, List<Program>>,
        failedOut: MutableSet<String> = HashSet()
    ): List<com.example.livetv.model.Channel> {
        val channels = ArrayList(original)
        val repo = PlaylistRepository()
        fun listed() = channels.count { c -> c.tvgId != null && !epg[c.tvgId].isNullOrEmpty() }
        android.util.Log.i("SlothEPG", "${p.name}: the playlist's own guide lists ${listed()} channels")
        for (url in p.epgExtra) {
            val before = listed()
            val need = channels.indices.filter { i -> channels[i].tvgId.let { it == null || epg[it].isNullOrEmpty() } }
            val byName = HashMap<Int, String>()          // channel position -> the source's id for it
            val country = if (Regex("""(?i)(^|[_./-])us([_./\d-]|$)""").containsMatchIn(url.substringBefore('?'))) "US" else null
            repo.epgFailed = false
            val extra = withContext(Dispatchers.IO) {
                repo.fetchEpg(url, channels) { sourceChannels ->
                    val match = EpgNameMatch(sourceChannels, country)
                    for (i in need) match.find(channels[i])?.let { byName[i] = it }
                    byName.values.toHashSet()
                }
            }
            if (repo.epgFailed) failedOut += url
            for ((k, v) in extra) if (epg[k].isNullOrEmpty()) epg[k] = v
            var named = 0
            for ((i, sourceId) in byName) {
                val c = channels[i]
                if (c.tvgId != null && !epg[c.tvgId].isNullOrEmpty()) continue          // the id matched after all
                val programs = extra[sourceId]?.takeIf { it.isNotEmpty() } ?: continue
                val key = "auto:$sourceId"
                if (epg[key].isNullOrEmpty()) epg[key] = programs.map { Program(key, it.title, it.description, it.startMillis, it.stopMillis) }
                channels[i] = c.copy(tvgId = key)
                named++
            }
            // Only the file name is logged: an address can carry a login.
            val file = url.substringBefore('?').substringAfterLast('/')
            android.util.Log.i("SlothEPG", "${p.name}: source $file adds ${listed() - before} channels ($named of them by name)")
        }
        return channels
    }

    /** Re-download the given playlists (null = all enabled ones) and rebuild the merged guide. */
    suspend fun refresh(context: Context, ids: Set<String>? = null): Outcome = mutex.withLock {
        val enabled = PlaylistStore.enabled(context)
        val targets = ids ?: enabled.map { it.id }.toSet()
        val (g, failed) = rebuild(context, enabled, targets)
        Outcome(targets.size - failed.size, g?.channels?.size ?: 0, failed)
    }

    /** Rebuilds the guide from what is already loaded (after hiding a channel or changing a time offset). */
    fun reapplyDetached(context: Context) {
        val app = context.applicationContext
        scope.launch { mutex.withLock { rebuild(app, PlaylistStore.enabled(app), emptySet(), record = false) } }
    }

    /** After a restore: drop everything held in memory (saved copies on disk are re-read). */
    fun reset() {
        cache.clear(); fetchedAt.clear(); mergedKey = ""; lastAutoRefresh = 0
        GuideHolder.guide = null; GuideHolder.loadedAt = 0L
    }

    fun invalidate(id: String) { cache.remove(id); appContext?.let { GuideCache.delete(it, id) } }

    /** Off the screen's thread: with two weeks of listings and thousands of channels this takes seconds. */
    private suspend fun rebuild(
        context: Context, enabled: List<Playlist>, refetch: Set<String>, record: Boolean = true
    ): Pair<PlaylistRepository.Guide?, Map<String, String>> =
        withContext(Dispatchers.Default) { assemble(context, enabled, refetch, record) }

    private suspend fun assemble(
        context: Context, enabled: List<Playlist>, refetch: Set<String>, record: Boolean
    ): Pair<PlaylistRepository.Guide?, Map<String, String>> {
        val failed = LinkedHashMap<String, String>()
        val channels = ArrayList<com.example.livetv.model.Channel>()
        val epg = HashMap<String, List<Program>>()
        var fetched = false
        val perPlaylist = ArrayList<Pair<Playlist, List<com.example.livetv.model.Channel>>>()
        // Download every playlist that needs it at the same time (two playlists no longer take twice as long).
        // Saved copies first (a cold start): no network needed for these.
        for (p in enabled) if (cache[p.id] == null && p.id !in refetch) {
            withContext(Dispatchers.IO) { GuideCache.load(context, p.id) }?.let { cache[p.id] = it.guide; fetchedAt[p.id] = it.savedAt }
        }
        val toFetch = enabled.filter { it.id in refetch || cache[it.id] == null }
        if (toFetch.isNotEmpty()) {
            fetched = true
            if (record) setProgress(context, toFetch.joinToString { it.name })
            fullDownload = toFetch.size == enabled.size
            val results = try {
                kotlinx.coroutines.coroutineScope {
                    toFetch.map { p -> p to async { runCatching { fetchOne(context, p) } } }.map { (p, d) -> p to d.await() }
                }
            } finally { fullDownload = false }
            for ((p, r) in results) {
                r.onSuccess {
                    cache[p.id] = it; fetchedAt[p.id] = System.currentTimeMillis(); saveToDisk(context, p.id, it)
                    setPlaylistStatus(context, p.id, "%,d channels, updated ".format(it.channels.size) +
                        java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.getDefault()).format(java.util.Date()))
                }.onFailure { e ->
                    failed[p.name] = ErrorText.of(e)
                    setPlaylistStatus(context, p.id, "Update failed: " + ErrorText.of(e, "error").take(60))
                }
            }
        }
        for (p in enabled) {
            val g = cache[p.id] ?: continue
            val shown = GroupOverrides.apply(context, p.id, g.channels)
            ChannelPrefs.rememberAdult(context, p.id, g.channels, shown)
            perPlaylist += p to shown
            for ((k, v) in g.epg) if (epg[k].isNullOrEmpty()) epg[k] = v
        }
        // Groups with the same name in different playlists stay separate: they get the playlist's name added.
        val owners = HashMap<String, MutableSet<String>>()
        for ((p, chs) in perPlaylist) for (c in chs) c.group?.let { owners.getOrPut(it) { HashSet() } += p.id }
        val store = SettingsStore(context)
        for ((p, chs) in perPlaylist) {
            // Groups this update added, when the user does not want new ones shown. Compared by the provider's names,
            // then hidden under the name the menus use.
            val raw = cache.getValue(p.id).channels
            val hide = NewGroups.toHide(context, p.id, raw.mapTo(HashSet()) { it.group ?: "Uncategorized" })
            if (hide.isNotEmpty()) for (i in raw.indices) {
                if ((raw[i].group ?: "Uncategorized") !in hide) continue
                val g = chs[i].group
                val name = if (g != null && perPlaylist.size > 1 && (owners[g]?.size ?: 0) > 1) "$g · ${p.name}" else g ?: "Uncategorized"
                store.setBool("grp_show::$name", false)
            }
            channels += if (perPlaylist.size < 2) chs else chs.map { c ->
                val g = c.group
                if (g != null && (owners[g]?.size ?: 0) > 1) c.copy(group = "$g · ${p.name}") else c
            }
        }
        if (channels.isEmpty()) {
            if (record && fetched) setStatus(context, "Update failed: no channels")
            return null to failed
        }
        // Hidden channels and per-channel guide time offsets; then logos for channels that came without one.
        val merged = PlaylistRepository.Guide(LogoLibrary.fill(context, ChannelPrefs.apply(context, channels, epg)), epg)
        // How much of each playlist has listings (counts only), to see where more guide data would help.
        for ((p, chs) in perPlaylist) {
            val listed = chs.count { c -> c.tvgId != null && !epg[c.tvgId].isNullOrEmpty() }
            val noId = chs.count { it.tvgId.isNullOrBlank() }
            android.util.Log.i("SlothEPG", "${p.name}: ${chs.size} channels, $listed with listings, " +
                "$noId without a guide id, ${chs.size - listed - noId} with an id the guide sources do not cover")
        }
        Catchup.forget()                       // playlists may have been added or removed
        GuideHolder.guide = merged
        GuideHolder.loadedAt = System.currentTimeMillis()
        mergedKey = key(enabled)
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { runCatching { com.example.livetv.recording.RecordingManager(app).scanSeries(merged) } }
        if (record && fetched) setStatus(context, (if (failed.isEmpty()) "Updated: " else "Partly updated: ") + describe(merged), ok = failed.isEmpty())
        return merged to failed
    }

    private suspend fun fetchOne(context: Context, p: Playlist): PlaylistRepository.Guide {
        val repo = PlaylistRepository()
        val a = p.account
        val base = when (a.type) {
            AccountType.XTREAM -> repo.loadXtream(a.host, a.username, a.password) { info ->
                PlaylistStore.setExpiry(context, p.id, PlaylistStore.expiryFrom(info))
            }
            AccountType.M3U -> repo.loadM3u(a.playlistUrl, a.epgUrl.ifBlank { null })
        }
        val channels = base.channels.map { it.copy(playlistId = p.id) }
        val epg = HashMap(base.epg)
        // The guide download failed: keep the guide we already had instead of replacing it with an empty one.
        val old = cache[p.id]
        if (repo.epgFailed) old?.let { epg.putAll(it.epg) }
        val extraFailed = HashSet<String>()
        val matched = addExtraSources(p, channels, epg, extraFailed)
        if (extraFailed.isNotEmpty()) old?.epg?.forEach { (k, v) -> if (epg[k].isNullOrEmpty()) epg[k] = v }
        return PlaylistRepository.Guide(matched, epg)
    }
}
