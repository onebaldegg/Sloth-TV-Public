package com.example.livetv.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import android.widget.Button
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.content.Intent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.livetv.R
import com.example.livetv.settings.SettingNode
import com.example.livetv.settings.SettingsStore
import com.example.livetv.settings.SettingsTree

/**
 * The settings overlay. Renders the current screen of the settings tree as a
 * translucent right-hand panel over the live channel. OK drills into a category or
 * flips a toggle; Back pops one level (and closes the overlay at the root).
 */
class SettingsActivity : OverlayActivity() {

    private lateinit var titleView: TextView
    private lateinit var list: RecyclerView
    private val store by lazy { SettingsStore(this) }

    private data class Frame(val title: String, val items: List<SettingNode>, val rebuild: (() -> List<SettingNode>)? = null) {
        var focusAt = 0                  // the highlighted row, so Back and refreshes return to it
    }
    private val stack = ArrayDeque<Frame>()

    private val red = 0xFFE53935.toInt()
    private val grey = 0xFFBDBDBD.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        titleView = findViewById(R.id.settingsTitle)
        list = findViewById(R.id.settingsList)
        list.layoutManager = LinearLayoutManager(this)

        applyTransparency()
        // The first sign-in opens straight on the setup page: Back then leaves Settings.
        if (intent.getBooleanExtra(EXTRA_SETUP, false)) pushSetup() else push(Frame("Settings", SettingsTree.build()))
    }

    companion object { const val EXTRA_SETUP = "setup" }

    private lateinit var palette: Palette

    /** Theme colours + "User interface transparency, %" (0 = solid, 90 = nearly see-through). */
    private fun applyTransparency() {
        palette = Themes.current(this)
        findViewById<View>(R.id.settingsPanel)
            .setBackgroundColor(palette.groupsPanel(Themes.panelAlpha(this)))
        titleView.setTextColor(palette.text)
    }

    private fun rememberFocus() {
        val row = list.focusedChild ?: return
        val at = list.getChildAdapterPosition(row)
        if (at >= 0) stack.lastOrNull()?.focusAt = at
    }

    private fun push(frame: Frame) {
        rememberFocus()
        stack.addLast(frame)
        bindCurrent()
    }

    private fun pop() {
        stack.removeLast()
        if (stack.isEmpty()) finish() else bindCurrent()
    }

    override fun onBackPressed() {
        if (stack.size <= 1) { finish(); return }
        pop()
    }

    private fun bindCurrent() {
        val frame = stack.last()
        titleView.text = frame.title
        val adapter = Adapter(frame.rebuild?.invoke() ?: frame.items)
        list.adapter = adapter
        val want = frame.focusAt.coerceIn(0, (adapter.itemCount - 1).coerceAtLeast(0))
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset((want - 3).coerceAtLeast(0), 0)
        list.post { focusFrom(want, tries = 5) }
    }

    /** Highlights row [at], or the next one that can be highlighted (section headings cannot). */
    private fun focusFrom(at: Int, tries: Int) {
        val count = list.adapter?.itemCount ?: return
        for (i in at until count) {
            val view = list.findViewHolderForAdapterPosition(i)?.itemView ?: break
            if (view.isFocusable && view.requestFocus()) return
        }
        if (tries > 0) list.postDelayed({ focusFrom(at, tries - 1) }, 30)
    }

    /** "Manage groups • TV": one toggle per provider group, as a page in this same panel. */
    private fun pushGroups() {
        val counts = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty().filter { inPlaylist(it) }
            .groupingBy { it.group ?: "Uncategorized" }.eachCount()
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
        val items: List<SettingNode> =
            if (counts.isEmpty()) listOf(SettingNode.Header("Channels not loaded yet — open the channel list or TV guide once"))
            else buildList {
                add(SettingNode.Action("Show all groups", "groups_show_all"))
                add(SettingNode.Action("Hide all groups", "groups_hide_all"))
                curPl?.let { id ->
                    add(SettingNode.Toggle("Show newly added groups", com.example.livetv.data.NewGroups.setting(id), default = true,
                        subtitle = "Groups a playlist update adds"))
                }
                add(SettingNode.Header("All channels lists"))
                curPl?.let { id ->
                    add(SettingNode.Toggle("All channels (this playlist)", GroupMenu.allSetting(id), default = true,
                        subtitle = "${counts.values.sum()} channels"))
                }
                if (com.example.livetv.data.GuideHolder.guide?.channels.orEmpty().any { com.example.livetv.data.Catchup.has(it.streamUrl) })
                    add(SettingNode.Toggle("Catch-up", GroupMenu.CATCHUP_SETTING, default = true,
                        subtitle = "Channels whose past programs can be watched"))
                add(SettingNode.Toggle("All channels (all playlists)", GroupMenu.allSetting(""), default = true,
                    subtitle = "The shared list at the top of the groups"))
                add(SettingNode.Header("Groups"))
                counts.forEach { (name, n) ->
                    add(SettingNode.Toggle(name, "grp_show::$name", default = true, subtitle = "$n channels"))
                }
            }
        push(Frame("Manage groups  •  TV", items))
    }

    /** "Show all groups" and "Hide all groups": every group listed on the Manage groups page at once. */
    private fun setAllGroups(show: Boolean) {
        val names = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty().filter { inPlaylist(it) }
            .map { it.group ?: "Uncategorized" }.distinct()
        val verb = if (show) "Show" else "Hide"
        confirm("$verb all groups?", "This changes all ${names.size} groups. Your own choices for them are replaced." +
            if (show) "" else " Favorites stay visible.", "$verb all") {
            names.forEach { store.setBool("grp_show::$it", show) }
            refreshTop()
        }
    }

    // ---- Edit channels: pick a group, pick a channel, rename / renumber it ----
    private val overrides by lazy { com.example.livetv.data.ChannelOverrides.get(this) }
    private var editGroup: String? = null
    private val FAVORITES = "\u0001favorites"          // [editGroup] while the Favorites list is open

    private fun pushEditGroups() = lifecycleScope.launch {
        val starred = favoriteChannels()
        val g = com.example.livetv.data.GuideHolder.guide
        val counts = g?.channels.orEmpty().filter { inPlaylist(it) }.groupingBy { it.group ?: "Uncategorized" }.eachCount()
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
        val items: List<SettingNode> =
            if (counts.isEmpty()) listOf(SettingNode.Header("Channels not loaded yet — open the channel list or TV guide once"))
            else listOf<SettingNode>(SettingNode.Header("Choose a group"),
                SettingNode.Action("\u2605 Favorites", "editfav", subtitle = "${starred.size} channels")) +
                counts.map { (name, n) -> SettingNode.Action(name, "editgrp::$name", subtitle = "$n channels") }
        push(Frame("Edit channels", items))
    }.let { }

    private suspend fun favoriteChannels(): List<com.example.livetv.model.Channel> {
        val urls = com.example.livetv.data.local.AppDatabase.get(this).favoriteDao().allUrls().toSet()
        return com.example.livetv.data.GuideHolder.guide?.channels.orEmpty()
            .filter { it.streamUrl in urls && inPlaylist(it) }
            .distinctBy { it.streamUrl }
    }

    /** This playlist's favorites, by name, with the two whole-list actions on top. */
    private fun pushEditFavorites(replace: Boolean) = lifecycleScope.launch {
        editGroup = FAVORITES
        val all = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty()
        val position = HashMap<String, Int>().also { m -> all.forEachIndexed { i, c -> m.putIfAbsent(c.streamUrl, i + 1) } }
        val rows = favoriteChannels().sortedWith(compareBy(com.example.livetv.data.NameOrder) { overrides.name(it) })
        val top = listOf<SettingNode>(
            SettingNode.Action("Clean up these names", "tidyfav",
                subtitle = "Drops SPORTS:, US:, KIDS:, MOV:, LBW:, NBA:, HD, EAST, WEST. Keeps WEST to tell twins apart"),
            SettingNode.Action("Restore the original names", "restorefav", subtitle = "For these favorites"),
            SettingNode.Header("Or select a channel to edit"))
        val items = top + rows.map { c ->
            val edited = if (overrides.isEdited(c)) "  \u2022  edited" else ""
            SettingNode.Action(overrides.name(c), "editch::${c.streamUrl}",
                subtitle = "Number ${overrides.number(c, position[c.streamUrl] ?: 0)}$edited")
        }
        if (replace && stack.size > 1) stack.removeLast()
        push(Frame("Favorites", items))
    }.let { }

    private fun tidyFavorites() = lifecycleScope.launch {
        val changes = NameCleanup.pending(this@SettingsActivity, includeDeclined = true, playlist = curPl)
        if (changes.isEmpty()) {
            Toast.makeText(this@SettingsActivity, "These names are already tidy", Toast.LENGTH_LONG).show()
            return@launch
        }
        confirm("Rename ${changes.size} channels?", NameCleanup.describe(changes), "Rename") {
            NameCleanup.apply(this@SettingsActivity, changes)
            Toast.makeText(this@SettingsActivity, "${changes.size} channels renamed", Toast.LENGTH_LONG).show()
            pushEditFavorites(replace = true)
        }
    }.let { }

    private fun restoreFavoriteNames() = lifecycleScope.launch {
        val edited = favoriteChannels().filter { overrides.nameIsEdited(it) }
        if (edited.isEmpty()) {
            Toast.makeText(this@SettingsActivity, "These already have their original names", Toast.LENGTH_LONG).show()
            return@launch
        }
        confirm("Restore ${edited.size} names?",
            "The provider's names come back, including for channels you renamed yourself.", "Restore") {
            edited.forEach { overrides.setName(it.streamUrl, null) }
            pushEditFavorites(replace = true)
        }
    }.let { }

    private fun pushEditChannels(group: String, replace: Boolean) {
        editGroup = group
        val all = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty()
        val rows = all.mapIndexed { i, c -> i + 1 to c }.filter { (_, c) -> (c.group ?: "Uncategorized") == group && inPlaylist(c) }
        val items: List<SettingNode> = listOf<SettingNode>(SettingNode.Header("Select a channel to edit")) +
            rows.map { (idx, c) ->
                val edited = if (overrides.isEdited(c)) "  •  edited" else ""
                SettingNode.Action(overrides.name(c), "editch::${c.streamUrl}",
                    subtitle = "Number ${overrides.number(c, idx)}$edited")
            }
        if (replace && stack.size > 1) stack.removeLast()
        push(Frame(group, items))
    }

    private fun editChannel(url: String) {
        val all = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty()
        val idx = all.indexOfFirst { it.streamUrl == url }
        if (idx < 0) return
        overrides.showEditDialog(this, all[idx], idx + 1) {
            // Refresh the list with the new values.
            editGroup?.let { if (it == FAVORITES) pushEditFavorites(replace = true) else pushEditChannels(it, replace = true) }
        }
    }

    // ---- Backup / restore: you choose a folder; the file name is automatic and the file is always encrypted ----
    private var restoreUri: android.net.Uri? = null
    private val creds by lazy { com.example.livetv.auth.CredentialStore(this) }

    private val restoreLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) { restoreUri = uri; confirmRestore() } }

    private fun startBackup() {
        if (creds.backupPassphrase == null) { newPassphrase(then = { chooseFolder() }); return }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Back up data")
            .setMessage("The backup file is encrypted with your saved backup passphrase. You need that passphrase to restore it on another device or after a fresh install. This is not your PIN.")
            .setPositiveButton("Continue") { _, _ -> chooseFolder() }
            .setNeutralButton("Use a different passphrase") { _, _ -> newPassphrase(then = { chooseFolder() }) }
            .setNegativeButton("Cancel", null)
            .show().getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).requestFocus()
    }

    /** Asks for a new backup passphrase and keeps it on this device for the next backups. */
    private fun newPassphrase(then: () -> Unit) = askPassphrase("Backup passphrase",
        "Choose a passphrase for backup files (at least 6 characters). It is not your PIN. Write it down: it is needed to restore a backup on another device. Older backups still need the passphrase they were made with.") {
        creds.backupPassphrase = it; then()
    }

    private fun showPassphrase() {
        val pass = creds.backupPassphrase
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Backup passphrase")
            .setMessage(if (pass == null) "No passphrase is saved yet. You choose one the first time you back up."
                else pass + "\n\nWrite it down. Anyone who has it and a backup file can read your login and playlists.")
            .setPositiveButton("OK", null).show()
    }

    /**
     * Where to save. The Shield's own folder picker has no way to confirm a folder, so the choice is made here:
     * the Shield's Download/Sloth folder, or a Backups folder on a connected USB drive.
     */
    private fun chooseFolder() {
        val usb = com.example.livetv.recording.RecordingStorage.volumes(this).filter { it.removable }
        val places = listOf("Shield:  Download / Sloth") + usb.map { "USB drive:  " + it.label }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Save backup to")
            .setItems(places.toTypedArray()) { _, i -> saveBackupTo(if (i == 0) null else usb[i - 1]) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun usbBackupDir(v: com.example.livetv.recording.RecordingStorage.Vol) = BackupUi.usbBackupDir(v)

    private fun saveBackupTo(usb: com.example.livetv.recording.RecordingStorage.Vol?) {
        lifecycleScope.launch {
            val r = runCatching {
                val name = com.example.livetv.data.BackupManager.suggestedName()
                var made: android.net.Uri? = null
                val target: android.net.Uri = if (usb != null) {
                    val dir = usbBackupDir(usb).apply { mkdirs() }
                    var f = java.io.File(dir, name)
                    var n = 2
                    while (f.exists()) f = java.io.File(dir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.')).also { n++ }
                    android.net.Uri.fromFile(f)
                } else if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                        put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Sloth")
                    }
                    (contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Could not create the file in Download")).also { made = it }
                } else {
                    android.net.Uri.fromFile(java.io.File(getExternalFilesDir(null), name))
                }
                val result = com.example.livetv.data.BackupManager.write(this@SettingsActivity, target, true, creds.backupPassphrase)
                if (result.isFailure) made?.let { contentResolver.delete(it, null, null) }
                result.getOrThrow() + ".\n\nSaved to " + (if (usb != null) usb.label + ", folder Backups" else "Shield, Download/Sloth")
            }
            showResult(if (r.isSuccess) "Backup saved" else "Backup failed", r.getOrElse { it.message ?: "Unknown error" })
        }
    }

    /** Backups this app can find by itself (newest first), plus the file picker for anything else. */
    private fun chooseRestore() = BackupUi.chooseBackup(this,
        pick = { restoreUri = it; confirmRestore() }, browse = { restoreLauncher.launch(arrayOf("*/*")) })

    private fun confirmRestore() = confirm("Restore backup?",
        "Your settings, channel edits, favorites and playlists are replaced with what is in the file.", "Restore") {
        doRestore(creds.backupPassphrase)
    }

    private fun doRestore(pass: String?) {
        val uri = restoreUri ?: return
        lifecycleScope.launch {
            val r = com.example.livetv.data.BackupManager.restore(this@SettingsActivity, uri, pass)
            r.onSuccess {
                if (pass != null) creds.backupPassphrase = pass
                Toast.makeText(this@SettingsActivity, "$it. Restarting...", Toast.LENGTH_LONG).show()
                restartApp()
            }.onFailure { e ->
                val wrong = e.message == "Wrong passphrase"
                if (e is com.example.livetv.data.BackupManager.NeedsPassphrase || wrong)
                    askPassphrase("Backup passphrase", if (wrong) "Wrong passphrase, try again." else "This backup is encrypted.") { doRestore(it) }
                else Toast.makeText(this@SettingsActivity, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun askPassphrase(title: String, message: String, onDone: (String) -> Unit) =
        BackupUi.askPassphrase(this, title, message, onDone)

    /** Settings are cached in memory in a few places: forget them and start again from the player. */
    private fun restartApp() {
        window.decorView.postDelayed({
            com.example.livetv.data.ChannelOverrides.reset()
            com.example.livetv.data.GuideLoader.reset()
            WatchActivity.forgetGuide()
            // A TV app has no "phone" launcher entry, so open the player screen directly.
            startActivity(Intent(this, WatchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }, 1200)
    }

    // ---------------------------------------------------------------- Playlists

    private var curPl: String? = null

    private fun plList() = com.example.livetv.data.PlaylistOrder.arrange(this, com.example.livetv.data.PlaylistStore.all(this))

    private fun inPlaylist(c: com.example.livetv.model.Channel) = curPl == null || c.playlistId == curPl || c.playlistId.isEmpty()

    /** Re-draws the current screen from its rebuild function (keeps the scroll position). */
    // ---- moving a playlist (Playlists sorting = Manual): hold OK on it, Up/Down, OK; Back cancels ----

    private var movingPlaylist: String? = null
    private var orderBefore = ""
    private var placing = false
    private var holdHandled = false

    /** The playlist id of the highlighted row, if it is a playlist. */
    private fun focusedPlaylist(): String? {
        val row = list.focusedChild ?: return null
        val node = (list.adapter as? Adapter)?.items?.getOrNull(list.getChildAdapterPosition(row)) as? SettingNode.Action
        return node?.id?.takeIf { it.startsWith("pl::") }?.removePrefix("pl::")
    }

    private fun playlistHeld(id: String) {
        val name = com.example.livetv.data.PlaylistStore.get(this, id)?.name ?: return
        if (!com.example.livetv.data.PlaylistOrder.isManual(this)) {
            Toast.makeText(this, "To move playlists, set Playlists sorting to Manual", Toast.LENGTH_LONG).show()
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle(name)
            .setItems(arrayOf("Move playlist")) { _, _ ->
                movingPlaylist = id
                placing = false
                orderBefore = com.example.livetv.data.PlaylistOrder.saved(this)
                showMoving()
                MoveBar.show(this, moving = { movingPlaylist != null }) {
                    list.findViewHolderForAdapterPosition(plList().indexOfFirst { it.id == id } + 1)?.itemView
                }
            }
            .show()
    }

    /** Redraws with the moving playlist highlighted and the instructions as the title. */
    private fun showMoving() {
        val id = movingPlaylist
        val at = plList().indexOfFirst { it.id == id }
        stack.last().focusAt = at + 1                    // row 0 is the heading
        bindCurrent()
        titleView.text = "Up / Down, then OK  (Back cancels)"
    }

    private fun movePlaylistKey(event: android.view.KeyEvent) {
        val id = movingPlaylist ?: return
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        fun finishMove() {
            movingPlaylist = null
            val at = plList().indexOfFirst { it.id == id }
            stack.last().focusAt = at + 1
            bindCurrent()
        }
        when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                val ids = plList().map { it.id }.toMutableList()
                val from = ids.indexOf(id)
                if (from < 0 || ids.size < 2) return
                val step = if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                ids.add((from + step).mod(ids.size), ids.removeAt(from))
                com.example.livetv.data.PlaylistOrder.save(this, ids.joinToString(","))
                showMoving()
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER ->
                if (down) { if (event.repeatCount == 0) placing = true }
                else if (placing) { finishMove(); Toast.makeText(this, "Moved", Toast.LENGTH_SHORT).show() }
            android.view.KeyEvent.KEYCODE_BACK -> if (!down) {
                com.example.livetv.data.PlaylistOrder.save(this, orderBefore)
                finishMove()
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (movingPlaylist != null) { movePlaylistKey(event); return true }
        val k = event.keyCode
        if (k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER) {
            val down = event.action == android.view.KeyEvent.ACTION_DOWN
            if (down && event.repeatCount == 0) holdHandled = false
            if (down && event.repeatCount >= 1 && !holdHandled) {
                focusedPlaylist()?.let { holdHandled = true; playlistHeld(it); return true }
            }
            if (!down && holdHandled) { holdHandled = false; return true }   // the release must not also open it
            if (holdHandled) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun refreshTop() {
        rememberFocus()
        bindCurrent()
    }

    private fun pushPlaylists() {
        curPl = null
        push(Frame("Playlists", emptyList()) {
            val l = plList()
            buildList {
                val canMove = l.size > 1 && com.example.livetv.data.PlaylistOrder.isManual(this@SettingsActivity)
                add(SettingNode.Header("Your playlists (${l.size} of ${com.example.livetv.data.PlaylistStore.MAX})" +
                    if (canMove) "  \u2022  hold OK (or press and hold) to move one" else ""))
                l.forEach { p ->
                    add(SettingNode.Action(p.name, "pl::${p.id}",
                        subtitle = listOf(p.typeLabel, if (p.enabled) "" else "disabled",
                            com.example.livetv.data.GuideLoader.playlistStatus(this@SettingsActivity, p.id)).filter { it.isNotBlank() }.joinToString("  -  ")))
                }
                add(SettingNode.Choice("Guide sorting", "guide_sorting", "name",
                    listOf("name" to "By name", "number" to "By channel number", "playlist" to "By order in playlist")))
                add(SettingNode.Choice("Playlists sorting", "pl_sorting", "manual", listOf("manual" to "Manual", "name" to "By name")))
                add(SettingNode.Action("Add playlist", "pl_add",
                    subtitle = if (l.size >= com.example.livetv.data.PlaylistStore.MAX) "Limit reached (${com.example.livetv.data.PlaylistStore.MAX})" else null))
                add(SettingNode.Action("Update all playlists", "pl_update_all"))
            }
        })
    }

    /** EPG settings page: the "Latest update status" row is live, and Update EPG / Clear EPG run for real. */
    private fun pushEpgSettings(node: SettingNode.Category) {
        push(Frame("EPG", emptyList()) {
            node.children.map { n ->
                when {
                    n is SettingNode.Info && n.title == "Latest update status" ->
                        SettingNode.Info(n.title, com.example.livetv.data.GuideLoader.statusText(this))
                    n is SettingNode.Info && n.title == "EPG sources" -> {
                        val pl = com.example.livetv.data.PlaylistStore.all(this)
                        val extra = pl.sumOf { it.epgExtra.size }
                        SettingNode.Info(n.title, "From ${pl.size} playlist" + (if (pl.size == 1) "" else "s") +
                            if (extra > 0) " + $extra added" else "")
                    }
                    else -> n
                }
            }
        })
    }

    private fun epgBusy(label: String, run: suspend () -> String) {
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            // Keep the status row current while the work goes on.
            val watch = launch {
                var shown = ""
                while (true) {
                    val now = com.example.livetv.data.GuideLoader.statusText(this@SettingsActivity)
                    if (now != shown && stack.lastOrNull()?.title == "EPG") { refreshTop(); shown = now }
                    kotlinx.coroutines.delay(2000)
                }
            }
            val r = try { run() } finally { watch.cancel() }
            Toast.makeText(this@SettingsActivity, r, Toast.LENGTH_LONG).show()
            if (stack.lastOrNull()?.title == "EPG") refreshTop()
        }
    }

    // ---------------------------------------------------------------- Setup guide

    private val SETUP_TITLE = "Set up Sloth TV"

    /** The first-time choices as one more settings page: every row is optional and shows how it stands. */
    private fun pushSetup() {
        push(Frame(SETUP_TITLE, emptyList()) {
            val drive = com.example.livetv.recording.RecordingStorage.chosen(this)
            listOf(
                SettingNode.Action("Colors and look", "setup_look", subtitle = "Pick a color theme"),
                SettingNode.Action("Parental PIN", "setup_pin", subtitle =
                    if (com.example.livetv.data.ChannelPrefs.hasPin(this)) "A PIN is set" else "Not set. Needed to block channels"),
                SettingNode.Toggle("Start when the TV turns on", com.example.livetv.BootReceiver.KEY, default = false),
                SettingNode.Action("Where recordings are saved", "setup_rec", subtitle =
                    drive?.let { "${it.label}, ${com.example.livetv.recording.RecordingStorage.gb(it.free)} free" }
                        ?: "Plug in a drive, or choose a folder"),
                SettingNode.Action("SLOTH assistant (optional)", "setup_ai", subtitle =
                    if (com.example.livetv.ai.AiProviders.configured(this)) "Ready" else "Add your own AI key. Google Gemini has a free one"),
                SettingNode.Action("Done", "setup_done", subtitle = "You can come back here from Settings > General")
            )
        })
    }

    /** Rows open their settings page in this same panel, so Back returns to the setup list. */
    private fun setupAction(id: String) {
        fun category(title: String, nodes: List<SettingNode> = SettingsTree.build()): SettingNode.Category? =
            nodes.filterIsInstance<SettingNode.Category>()
                .firstNotNullOfOrNull { if (it.title == title) it else category(title, it.children) }
        when (id) {
            "setup_look" -> category("Appearance")?.let { push(Frame(it.title, it.children)) }
            "setup_pin" ->
                if (com.example.livetv.data.ChannelPrefs.hasPin(this))
                    Toast.makeText(this, "Change it in Settings > Parental controls", Toast.LENGTH_LONG).show()
                else PinDialog.create(this) { refreshTop() }
            "setup_rec" -> category("Recordings")?.let { pushRecordingSettings(it) }
            "setup_ai" -> pushAiSettings()
            "setup_done" -> if (stack.size > 1) pop() else finish()
        }
    }

    // ---------------------------------------------------------------- AI assistant

    private fun pushAiSettings() {
        push(Frame("AI assistant", emptyList()) {
            val id = com.example.livetv.ai.AiSettings.provider(this)
            val model = com.example.livetv.ai.AiSettings.model(this, id)
            buildList {
                add(SettingNode.Header("Service"))
                add(SettingNode.Action("Provider", "ai_provider", subtitle = com.example.livetv.ai.AiProviders.label(id)))
                if (id == "ollama") {
                    val url = com.example.livetv.ai.AiSettings.url(this@SettingsActivity)
                    add(SettingNode.Action("Server address", "ai_url",
                        subtitle = url.ifBlank { "Not set. Example: http://192.168.1.50:11434" }))
                } else {
                    val key = com.example.livetv.ai.AiSettings.maskedKey(this@SettingsActivity, id)
                    add(SettingNode.Action("API key", "ai_key",
                        subtitle = key.ifBlank { "Not set. " + com.example.livetv.ai.AiProviders.keyHelp(id) }))
                }
                add(SettingNode.Action("Model", "ai_model", subtitle = model.ifBlank { "Automatic" }))
                add(SettingNode.Action("Test connection", "ai_test", subtitle = "Check that the service and model work"))
                add(SettingNode.Header("Privacy"))
                add(SettingNode.Info("What is sent", com.example.livetv.ai.AiProviders.privacy(id)))
                add(SettingNode.Info("In backups", "Keys are stored encrypted on this device. Backup files include them, encrypted with your backup passphrase."))
            }
        })
    }

    private fun aiAction(id: String): Boolean {
        val ctx = this
        val prov = com.example.livetv.ai.AiSettings.provider(ctx)
        when (id) {
            "ai_provider" -> {
                val ids = com.example.livetv.ai.AiProviders.ids
                androidx.appcompat.app.AlertDialog.Builder(this).setTitle("AI provider")
                    .setItems(ids.map { com.example.livetv.ai.AiProviders.label(it) }.toTypedArray()) { _, i ->
                        com.example.livetv.ai.AiSettings.setProvider(ctx, ids[i]); refreshTop()
                    }.show()
            }
            "ai_key" -> promptText(com.example.livetv.ai.AiProviders.label(prov) + " API key", "", "Paste or type your API key", password = true) { v ->
                com.example.livetv.ai.AiSettings.setKey(ctx, v, prov); refreshTop()
                Toast.makeText(ctx, "Key saved. Use Test connection to check it.", Toast.LENGTH_LONG).show()
            }
            "ai_url" -> promptText("Ollama server address", com.example.livetv.ai.AiSettings.url(ctx), "http://192.168.1.50:11434") { v ->
                com.example.livetv.ai.AiSettings.setUrl(ctx, v); refreshTop()
                Toast.makeText(ctx, "Saved. Use Test connection to check it.", Toast.LENGTH_LONG).show()
            }
            "ai_model" -> {
                if (!com.example.livetv.ai.AiProviders.configured(ctx)) { Toast.makeText(ctx, "Set up the provider first", Toast.LENGTH_LONG).show(); return true }
                Toast.makeText(ctx, "Loading models...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    try {
                        val models = com.example.livetv.ai.AiProviders.create(ctx).listModels()
                        if (models.isEmpty()) { Toast.makeText(ctx, "No models found", Toast.LENGTH_LONG).show(); return@launch }
                        androidx.appcompat.app.AlertDialog.Builder(ctx).setTitle("Choose a model")
                            .setItems(models.toTypedArray()) { _, i ->
                                com.example.livetv.ai.AiSettings.setModel(ctx, models[i], prov); refreshTop()
                            }.show()
                    } catch (e: Exception) { Toast.makeText(ctx, e.message ?: "Failed", Toast.LENGTH_LONG).show() }
                }
            }
            "ai_test" -> {
                if (!com.example.livetv.ai.AiProviders.configured(ctx)) { Toast.makeText(ctx, "Set up the provider first", Toast.LENGTH_LONG).show(); return true }
                Toast.makeText(ctx, "Testing...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    try {
                        val ai = com.example.livetv.ai.AiProviders.create(ctx)
                        val model = com.example.livetv.ai.AiProviders.ensureModel(ctx, ai)
                        val reply = ai.ping()
                        Toast.makeText(ctx, "Connected to $model. Reply: $reply", Toast.LENGTH_LONG).show()
                        refreshTop()
                    } catch (e: Exception) { Toast.makeText(ctx, e.message ?: "Failed", Toast.LENGTH_LONG).show() }
                }
            }
            else -> return false
        }
        return true
    }

    // ---------------------------------------------------------------- Recordings

    private fun pushRecordingSettings(node: SettingNode.Category) {
        push(Frame("Recordings", emptyList()) {
            val ctx = this@SettingsActivity
            val vols = com.example.livetv.recording.RecordingStorage.volumes(ctx)
            val chosen = com.example.livetv.recording.RecordingStorage.chosen(ctx)
            val mode = com.example.livetv.recording.RecordingStorage.selectedKey(ctx)
            val folder = when {
                chosen == null -> "No storage available"
                else -> (if (mode == "auto") "Automatic: " else "") + chosen.label + "  -  " +
                    com.example.livetv.recording.RecordingStorage.gb(chosen.free) + " free"
            }
            val rows = listOf<SettingNode>(
                SettingNode.Action("Recording folder", "rec_folder", subtitle = folder),
                SettingNode.Info("Saved in", chosen?.recordings?.path?.replace("/storage/", "") ?: "-"),
                SettingNode.Action("Check drive", "rec_check",
                    subtitle = if (vols.any { it.removable }) "Test writing, speed and large files" else "No USB drive connected")
            )
            node.children.take(1) + rows + node.children.drop(1)
        })
    }

    private fun recAction(id: String): Boolean {
        val ctx = this
        when (id) {
            "rec_folder" -> {
                val vols = com.example.livetv.recording.RecordingStorage.volumes(ctx)
                val names = listOf("Automatic (USB drive when connected, otherwise the Shield)") +
                    vols.map { it.label + "  -  " + com.example.livetv.recording.RecordingStorage.gb(it.free) + " free" }
                androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Recording folder")
                    .setItems(names.toTypedArray()) { _, i ->
                        com.example.livetv.settings.SettingsStore(ctx).setString("rec_storage", if (i == 0) "auto" else vols[i - 1].key)
                        refreshTop()
                    }.show()
            }
            "rec_check" -> {
                val vol = com.example.livetv.recording.RecordingStorage.chosen(ctx)
                if (vol == null) { showResult("Check drive", "No storage is available for recordings."); return true }
                val busy = showBusy("Testing ${vol.label}...")
                lifecycleScope.launch {
                    val r = withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.livetv.recording.RecordingStorage.check(ctx, vol) }
                    busy.dismiss()
                    showResult(if (r.ok) "Drive is ready for recording" else "Problem found", r.lines.joinToString("\n"))
                }
            }
            else -> return false
        }
        return true
    }

    private fun channelAction(id: String): Boolean {
        val ctx = this
        when {
            id == "pc_pin" -> {
                if (com.example.livetv.data.ChannelPrefs.hasPin(ctx))
                    PinDialog.require(ctx, "Enter your current PIN.") { PinDialog.create(ctx) {} }
                else PinDialog.create(ctx) {}
            }
            id == "hidden_channels" -> push(Frame("Hidden channels", emptyList()) {
                val list = com.example.livetv.data.ChannelPrefs.hidden(ctx)
                if (list.isEmpty()) listOf<SettingNode>(SettingNode.Header("No channels are hidden"))
                else listOf<SettingNode>(SettingNode.Header("Select a channel to show it again")) +
                    list.map { (url, name) -> SettingNode.Action(name, "unhide::$url") }
            })
            id.startsWith("unhide::") -> {
                com.example.livetv.data.ChannelPrefs.unhide(ctx, id.removePrefix("unhide::"))
                com.example.livetv.data.GuideLoader.reapplyDetached(ctx)
                Toast.makeText(ctx, "Channel is visible again", Toast.LENGTH_SHORT).show()
                refreshTop()
            }
            else -> return false
        }
        return true
    }

    private fun pushPlaylist(id: String) {
        curPl = id
        val first = com.example.livetv.data.PlaylistStore.get(this, id) ?: return
        push(Frame(first.name, emptyList()) {
            val p = com.example.livetv.data.PlaylistStore.get(this, id) ?: first
            buildList {
                add(SettingNode.Toggle("Enable playlist", "pld_enabled::$id", default = true))
                add(SettingNode.Action("Playlist name", "pld_name", subtitle = p.name))
                add(SettingNode.Action("Manage groups", "manage_groups", subtitle = "Show or hide channel groups"))
                add(SettingNode.Action("Edit group names", "edit_group_names", subtitle = "Rename channel groups"))
                add(SettingNode.Action("Edit channels", "edit_channels", subtitle = "Rename channels and change their numbers"))
                val hiddenCount = com.example.livetv.data.ChannelPrefs.hidden(this@SettingsActivity).size
                add(SettingNode.Action("Hidden channels", "hidden_channels", subtitle = if (hiddenCount == 0) "None" else "$hiddenCount hidden"))
                val sources = (if (p.account.type == com.example.livetv.auth.AccountType.XTREAM || p.account.epgUrl.isNotBlank()) 1 else 0) + p.epgExtra.size
                add(SettingNode.Action("EPG sources", "pld_epg", subtitle = "$sources source" + if (sources == 1) "" else "s"))
                if (p.account.type == com.example.livetv.auth.AccountType.XTREAM)
                    add(SettingNode.Action("Xtream Codes parameters", "pld_xc", subtitle = "Server, login, expiration date"))
                else
                    add(SettingNode.Action("Playlist address", "pld_m3u_url", subtitle = com.example.livetv.data.Masking.address(p.account.playlistUrl).ifBlank { "Not set" }))
                add(SettingNode.Header("Update options"))
                add(SettingNode.Choice("Update interval, hours", "pld_update_hours::$id", "8", listOf("2" to "2", "4" to "4", "8" to "8", "24" to "24", "48" to "48", "72" to "72")))
                add(SettingNode.Action("Update playlist", "pld_update"))
                add(SettingNode.Action("Delete playlist", "pld_delete"))
            }
        })
    }

    private fun pushXtream(id: String) {
        push(Frame("Xtream Codes parameters", emptyList()) {
            val p = com.example.livetv.data.PlaylistStore.get(this, id)
            buildList {
                if (p != null) {
                    add(SettingNode.Action("Server address", "xc_host", subtitle = com.example.livetv.data.Masking.address(p.account.host)))
                    add(SettingNode.Action("Username", "xc_user", subtitle = com.example.livetv.data.Masking.username(p.account.username)))
                    add(SettingNode.Action("Password", "xc_pass", subtitle = "*".repeat(minOf(p.account.password.length, 12))))
                }
                add(SettingNode.Action("Apply changes", "xc_apply", subtitle = "Reload this playlist with these settings"))
                add(SettingNode.Info("Expiration date", p?.let { com.example.livetv.data.PlaylistStore.expiryText(it) } ?: "Unknown"))
            }
        })
        // Ask the server for the real expiration date and refresh this page when it answers.
        lifecycleScope.launch {
            val p = com.example.livetv.data.PlaylistStore.get(this@SettingsActivity, id) ?: return@launch
            if (com.example.livetv.data.PlaylistStore.checkExpiry(this@SettingsActivity, p) &&
                stack.lastOrNull()?.title == "Xtream Codes parameters") refreshTop()
        }
    }

    private fun pushEpgSources(id: String) {
        push(Frame("EPG sources", emptyList()) {
            val p = com.example.livetv.data.PlaylistStore.get(this, id)
            buildList {
                add(SettingNode.Header("Built-in"))
                add(SettingNode.Info("Playlist EPG", when {
                    p == null -> "-"
                    p.account.type == com.example.livetv.auth.AccountType.XTREAM -> "Included with your Xtream account"
                    p.account.epgUrl.isNotBlank() -> com.example.livetv.data.Masking.address(p.account.epgUrl)
                    else -> "None"
                }))
                add(SettingNode.Header("Additional sources (fill in channels the playlist EPG lacks)"))
                p?.epgExtra.orEmpty().forEachIndexed { i, u -> add(SettingNode.Action(com.example.livetv.data.Masking.address(u), "epgx::$i", subtitle = "Select to remove")) }
                val missing = com.example.livetv.data.SuggestedEpgs.missingFor(p?.epgExtra.orEmpty())
                add(SettingNode.Action("Add suggested sources", "epg_suggested",
                    subtitle = if (missing.isEmpty()) "All added" else "Public guides that fill in more channels: " + missing.joinToString { it.name }))
                add(SettingNode.Action("Add EPG source", "epg_add",
                    subtitle = if ((p?.epgExtra?.size ?: 0) >= 5) "Limit reached (5)" else "XMLTV address (.xml or .xml.gz)"))
            }
        })
    }

    private fun pushEditGroupNames() {
        push(Frame("Edit group names", emptyList()) {
            val counts = com.example.livetv.data.GuideHolder.guide?.channels.orEmpty().filter { inPlaylist(it) }
                .groupingBy { it.group ?: "Uncategorized" }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER)
            if (counts.isEmpty()) listOf(SettingNode.Header("Channels not loaded yet - update the playlist first"))
            else listOf<SettingNode>(SettingNode.Header("Select a group to rename")) +
                counts.map { (n, c) -> SettingNode.Action(n, "grpname::$n", subtitle = "$c channels") }
        })
    }

    private fun renameGroup(current: String) {
        val pid = curPl ?: return
        val plName = com.example.livetv.data.PlaylistStore.get(this, pid)?.name.orEmpty()
        val suffix = " · $plName"
        val base = current.removeSuffix(suffix)
        val hasSuffix = base != current
        promptText("Group name", base, "Group name") { name ->
            val n = name.trim()
            if (n.isNotEmpty() && n != base) {
                com.example.livetv.data.GroupOverrides.rename(this, pid, base, n)
                val shown = if (hasSuffix) n + suffix else n
                com.example.livetv.data.GuideHolder.guide?.let { g ->
                    com.example.livetv.data.GuideHolder.guide = g.copy(channels = g.channels.map { c ->
                        if (c.playlistId == pid && (c.group ?: "Uncategorized") == current) c.copy(group = shown) else c })
                }
                refreshTop()
            }
        }
    }

    /** One-line text prompt. The on-screen keyboard only appears when you press OK on the field. */
    private fun promptText(title: String, initial: String, hint: String, password: Boolean = false, onOk: (String) -> Unit) =
        form(title, listOf(Field(hint, initial, password)), "Save") { onOk(it[0]) }

    private data class Field(val hint: String, val initial: String = "", val password: Boolean = false, val optional: Boolean = false)

    private fun form(title: String, fields: List<Field>, ok: String, onOk: (List<String>) -> Unit) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val boxes = fields.map { f ->
            android.widget.EditText(this).apply {
                hint = f.hint; setText(f.initial); setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    (if (f.password) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_VARIATION_URI)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            }
        }
        // A visible message inside the dialog (a toast at the screen edge is easy to miss).
        val errorLine = TextView(this).apply {
            setTextColor(0xFFE53935.toInt()); textSize = 15f; visibility = View.GONE
            setPadding(0, pad / 2, 0, 0)
        }
        val body = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            boxes.forEach { addView(it) }
            addView(errorLine)
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title)
            .setView(android.widget.ScrollView(this).apply { addView(body) })
            .setPositiveButton(ok, null).setNegativeButton("Cancel", null).create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dlg.show()
        dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val v = boxes.map { it.text.toString().trim() }
            val missing = fields.indices.filter { v[it].isEmpty() && !fields[it].optional }
            if (missing.isNotEmpty()) {
                errorLine.text = "Still empty: " + missing.joinToString(", ") { fields[it].hint.substringBefore(" (") }
                errorLine.visibility = View.VISIBLE
                boxes[missing.first()].requestFocus()          // take you straight to the first empty field
            } else { dlg.dismiss(); onOk(v) }
        }
        // Enter on the on-screen keyboard closes it and moves to the NEXT field (or to the button after the last one).
        boxes.forEachIndexed { i, b ->
            b.setOnEditorActionListener { v, _, _ ->
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                errorLine.visibility = View.GONE
                if (i < boxes.size - 1) boxes[i + 1].requestFocus()
                else dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).requestFocus()
                true
            }
        }
        boxes.firstOrNull()?.requestFocus()           // start on the first field (the keyboard stays hidden until OK)
    }

    private fun confirm(title: String, message: String, ok: String, onOk: () -> Unit) {
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(ok) { _, _ -> onOk() }.setNegativeButton("Cancel", null).show()
            .getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).requestFocus()      // the safe choice first
    }

    // ---- add a playlist ----
    private fun addPlaylist() {
        if (com.example.livetv.data.PlaylistStore.all(this).size >= com.example.livetv.data.PlaylistStore.MAX) {
            Toast.makeText(this, "You can add up to ${com.example.livetv.data.PlaylistStore.MAX} playlists", Toast.LENGTH_LONG).show(); return
        }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Add playlist")
            .setItems(arrayOf("Xtream Codes login", "M3U playlist address")) { _, which ->
                if (which == 0) form("Xtream Codes", listOf(Field("Playlist name"), Field("Server (http://host:port)"),
                    Field("Username"), Field("Password", password = true)), "Add") { v ->
                    val host = runCatching { com.example.livetv.xtream.XtreamClient.normalizeHost(v[1]) }.getOrNull()
                    if (host == null) Toast.makeText(this, "Server address looks invalid", Toast.LENGTH_LONG).show()
                    else finishAdd(v[0], com.example.livetv.auth.Account(com.example.livetv.auth.AccountType.XTREAM,
                        host = host, username = v[2], password = v[3]))
                } else form("M3U playlist", listOf(Field("Playlist name"), Field("Playlist address (URL)"),
                    Field("EPG address (optional)", optional = true)), "Add") { v ->
                    finishAdd(v[0], com.example.livetv.auth.Account(com.example.livetv.auth.AccountType.M3U,
                        playlistUrl = v[1], epgUrl = v[2]))
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** A dialog that stays up while something slow runs, so it is clear the app is working. */
    private class Busy(val dialog: androidx.appcompat.app.AlertDialog, val label: TextView) {
        fun dismiss() = dialog.dismiss()
        var text: String
            get() = label.text.toString()
            set(v) { label.text = v }
    }

    private fun showBusy(message: String): Busy {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val label = TextView(this).apply { text = message; textSize = 17f; setPadding(pad, 0, 0, 0) }
        val body = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(android.widget.ProgressBar(this@SettingsActivity))
            addView(label)
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this).setView(body).setCancelable(false).create()
        dlg.show()
        return Busy(dlg, label)
    }

    private fun showResult(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("OK", null).show()
        dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).requestFocus()   // one press of OK closes it
    }

    private fun finishAdd(name: String, account: com.example.livetv.auth.Account) {
        val busy = showBusy("Checking the login...")
        lifecycleScope.launch {
            // 1) A quick check first, so a wrong address or password is reported right away.
            val problem: String? = try {
                if (account.type == com.example.livetv.auth.AccountType.XTREAM)
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.example.livetv.xtream.XtreamClient(account.host, account.username, account.password).authenticate()
                    }
                else if (account.playlistUrl.toHttpUrlOrNull() == null) error("That playlist address is not a valid web address")
                null
            } catch (e: Exception) { com.example.livetv.data.ErrorText.of(e, "The server did not accept the login") }
            if (problem != null) { busy.dismiss(); showResult("Could not add \"$name\"", problem); return@launch }

            val p = com.example.livetv.data.PlaylistStore.add(this@SettingsActivity, name, account)
            if (p == null) { busy.dismiss(); showResult("Playlist limit reached", "You can have up to ${com.example.livetv.data.PlaylistStore.MAX} playlists."); return@launch }
            refreshTop()

            // 2) Loading the channels and the guide can take a minute. It carries on even if you leave this screen.
            busy.text = "Login accepted. Loading channels and guide...\nThis can take a minute."
            val r = com.example.livetv.data.GuideLoader.refreshDetached(this@SettingsActivity, setOf(p.id)).await()
            busy.dismiss()
            val err = r.failed[p.name]
            if (err != null) {
                com.example.livetv.data.PlaylistStore.remove(this@SettingsActivity, p.id)
                com.example.livetv.data.GuideLoader.invalidate(p.id)
                showResult("Could not add \"$name\"", err)
            } else showResult("Playlist added", "\"$name\" is ready. You now have ${r.channels} channels in total.")
            refreshTop()
        }
    }

    private fun updatePlaylists(ids: Set<String>?) {
        val busy = showBusy("Updating... This can take a minute.")
        lifecycleScope.launch {
            val r = com.example.livetv.data.GuideLoader.refreshDetached(this@SettingsActivity, ids).await()
            busy.dismiss()
            val msg = if (r.failed.isEmpty()) "Updated ${r.updated} playlist${if (r.updated == 1) "" else "s"}. ${r.channels} channels in total."
            else "Updated ${r.updated}. Problems:\n" + r.failed.entries.joinToString("\n") { "${it.key}: ${it.value}" }
            showResult("Update finished", msg)
            refreshTop()
        }
    }

    private fun editPlaylist(reload: Boolean = false, change: (com.example.livetv.data.Playlist) -> com.example.livetv.data.Playlist) {
        val id = curPl ?: return
        val p = com.example.livetv.data.PlaylistStore.get(this, id) ?: return
        com.example.livetv.data.PlaylistStore.save(this, change(p))
        if (reload) com.example.livetv.data.GuideLoader.invalidate(id)
        refreshTop()
    }

    /** Handles every playlist-related row; returns false for rows that belong elsewhere. */
    /** Runs [action] after the PIN when one exists; without a PIN there is nothing to protect. */
    private fun withPinIfSet(reason: String, action: () -> Unit) {
        if (com.example.livetv.data.ChannelPrefs.hasPin(this)) PinDialog.require(this, reason, onOk = action) else action()
    }

    /** Connection details decide the channels' addresses, which blocks are kept by: changing them needs the PIN. */
    private fun editConnection(edit: () -> Unit) = withPinIfSet("Enter your PIN to change this playlist's sign-in.", edit)

    private fun playlistAction(id: String): Boolean {
        if (aiAction(id)) return true
        if (recAction(id)) return true
        if (channelAction(id)) return true
        val pid = curPl
        val p = pid?.let { com.example.livetv.data.PlaylistStore.get(this, it) }
        when {
            id.startsWith("pl::") -> pushPlaylist(id.removePrefix("pl::"))
            id == "epg_update" -> {
                val loader = com.example.livetv.data.GuideLoader
                if (loader.epgUpdateRunning()) Toast.makeText(this, "A guide update is already running", Toast.LENGTH_LONG).show()
                else {
                    val job = loader.refreshEpgDetached(this)
                    epgBusy("Updating EPG. This can take a few minutes; you can leave Settings.") { job.await() }
                }
            }
            id == "epg_clear" -> confirm("Clear EPG", "Remove all downloaded guide data? Channels stay; use Update EPG to download it again.", "Clear") {
                epgBusy("Clearing EPG...") { com.example.livetv.data.GuideLoader.clearEpg(this) }
            }
            id == "pl_add" -> withPinIfSet("Enter your PIN to add a playlist.") { addPlaylist() }
            id == "pl_update_all" -> updatePlaylists(null)
            id == "pld_update" || id == "xc_apply" -> pid?.let { updatePlaylists(setOf(it)) }
            id == "pld_name" -> p?.let { promptText("Playlist name", it.name, "Playlist name") { n -> editPlaylist { pl -> pl.copy(name = n) } } }
            id == "pld_delete" -> p?.let {
                withPinIfSet("Enter your PIN to delete this playlist.") {
                    val last = com.example.livetv.data.PlaylistStore.all(this).size == 1
                    confirm("Delete playlist",
                        "Delete \"${it.name}\" and its channels from Sloth TV?\n\nRecordings and reminders planned on its channels are cancelled, and its channels leave your recent list." +
                            if (last) "\n\nThis is your only playlist. You will go back to the start screen to add a new one." else "",
                        "Delete") {
                        val removed = it
                        lifecycleScope.launch {
                            runCatching { com.example.livetv.data.PlaylistPurge.run(this@SettingsActivity, removed) }
                            com.example.livetv.data.PlaylistStore.remove(this@SettingsActivity, removed.id)
                            com.example.livetv.data.GuideLoader.invalidate(removed.id)
                            if (last) {
                                com.example.livetv.data.GuideHolder.guide = null
                                com.example.livetv.data.GuideHolder.loadedAt = 0L
                                com.example.livetv.playback.LastChannelStore(this@SettingsActivity).clear()
                                startActivity(Intent(this@SettingsActivity, LoginActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                })
                                finish()
                            } else {
                                launch { runCatching { com.example.livetv.data.GuideLoader.load(this@SettingsActivity, force = true) } }
                                pop()
                                refreshTop()
                            }
                        }
                    }
                }
            }
            id == "pld_xc" -> pid?.let { pushXtream(it) }
            id == "xc_host" -> p?.let { editConnection { promptText("Server address", it.account.host, "http://host:port") { v ->
                val h = runCatching { com.example.livetv.xtream.XtreamClient.normalizeHost(v) }.getOrNull()
                if (h == null) Toast.makeText(this, "Server address looks invalid", Toast.LENGTH_LONG).show()
                else editPlaylist(reload = true) { pl -> pl.copy(account = pl.account.copy(host = h), expiry = 0) }
            } } }
            id == "xc_user" -> p?.let { editConnection { promptText("Username", it.account.username, "Username") { v ->
                editPlaylist(reload = true) { pl -> pl.copy(account = pl.account.copy(username = v), expiry = 0) } } } }
            id == "xc_pass" -> p?.let { editConnection { promptText("Password", it.account.password, "Password", password = true) { v ->
                editPlaylist(reload = true) { pl -> pl.copy(account = pl.account.copy(password = v), expiry = 0) } } } }
            id == "pld_m3u_url" -> p?.let { editConnection { promptText("Playlist address", it.account.playlistUrl, "Playlist address (URL)") { v ->
                editPlaylist(reload = true) { pl -> pl.copy(account = pl.account.copy(playlistUrl = v)) } } } }
            id == "pld_epg" -> pid?.let { pushEpgSources(it) }
            id == "epg_suggested" -> p?.let {
                val missing = com.example.livetv.data.SuggestedEpgs.missingFor(it.epgExtra)
                val room = com.example.livetv.data.SuggestedEpgs.MAX_EXTRA - it.epgExtra.size
                if (missing.isEmpty()) Toast.makeText(this, "They are all added", Toast.LENGTH_LONG).show()
                else if (room <= 0) Toast.makeText(this, "Up to 5 additional EPG sources. Remove one first.", Toast.LENGTH_LONG).show()
                else {
                    val add = missing.take(room).map { s -> s.url }
                    editPlaylist(reload = true) { pl -> pl.copy(epgExtra = pl.epgExtra + add) }
                    Toast.makeText(this, "Added. Choose Update playlist to download them.", Toast.LENGTH_LONG).show()
                }
            }
            id == "epg_add" -> p?.let {
                if (it.epgExtra.size >= 5) Toast.makeText(this, "Up to 5 additional EPG sources", Toast.LENGTH_LONG).show()
                else promptText("Add EPG source", "", "http://.../epg.xml or .xml.gz") { u ->
                    editPlaylist(reload = true) { pl -> pl.copy(epgExtra = pl.epgExtra + u) }
                    Toast.makeText(this, "Added. Choose Update playlist to download it.", Toast.LENGTH_LONG).show()
                }
            }
            id.startsWith("epgx::") -> p?.let {
                val i = id.removePrefix("epgx::").toInt()
                it.epgExtra.getOrNull(i)?.let { u ->
                    confirm("Remove EPG source", com.example.livetv.data.Masking.address(u), "Remove") {
                        editPlaylist(reload = true) { pl -> pl.copy(epgExtra = pl.epgExtra.filterIndexed { j, _ -> j != i }) }
                    }
                }
            }
            id == "edit_group_names" -> pushEditGroupNames()
            id.startsWith("grpname::") -> renameGroup(id.removePrefix("grpname::"))
            else -> return false
        }
        return true
    }

    private fun onRowClick(node: SettingNode, position: Int) {
        when (node) {
            is SettingNode.Category -> when (node.title) {
                "Playlists" -> pushPlaylists()
                "EPG" -> pushEpgSettings(node)
                "AI assistant" -> pushAiSettings()
                "Recordings" -> pushRecordingSettings(node)
                else -> push(Frame(node.title, node.children))
            }
            is SettingNode.Choice -> {
                val radios = node.options.map { (value, label) ->
                    SettingNode.Radio(label, node.key, value)
                }
                push(Frame(node.title, radios))
            }
            is SettingNode.Toggle -> if (node.key == "pc_lock_adult") {
                PinDialog.require(this, "Enter your PIN to change the adult lock.") {
                    store.toggle(node.key, node.default)
                    list.adapter?.notifyItemChanged(position)
                }
            } else {
                val on = store.toggle(node.key, node.default)
                list.adapter?.notifyItemChanged(position)
                if (node.key == com.example.livetv.BootReceiver.KEY && on) askToShowOnBoot()
                if (node.key.startsWith("pld_enabled::"))     // a playlist switched on/off: rebuild the channel list
                    lifecycleScope.launch { runCatching { com.example.livetv.data.GuideLoader.load(this@SettingsActivity) } }
            }
            is SettingNode.Radio -> {
                val order = com.example.livetv.data.ViewOrder
                // A new sort order starts every list afresh, so ask before forgetting channels the user moved.
                if (node.key == "guide_sorting" && node.value != store.getString("guide_sorting", "name") && order.hasChannelOrders(this)) {
                    confirm("Sort again?", "Channels you moved go back into the new order.", "Sort") {
                        order.clearChannels(this)
                        store.setString(node.key, node.value)
                        pop()
                    }
                    return
                }
                // A new group order starts afresh, moved groups included.
                if (node.key == "app_groups_sorting" && node.value != store.getString(node.key, "name")) order.clearGroups(this)
                store.setString(node.key, node.value)
                if (node.key == "app_color_theme") store.setString("app_accent_color", "theme")      // the theme's own accent
                if (node.key == "app_ui_transparency" || node.key == "app_color_theme") applyTransparency()
                pop()
            }
            is SettingNode.Action -> if (playlistAction(node.id)) {
            } else if (node.id == "layout_reset") {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setMessage("Put all menu buttons back where they started?")
                    .setPositiveButton("Reset") { _, _ ->
                        com.example.livetv.data.MenuLayouts.reset(this)
                        Toast.makeText(this, "Button layout reset", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else if (node.id == "gen_setup") {
                pushSetup()
            } else if (node.id.startsWith("setup_")) {
                setupAction(node.id)
            } else if (node.id == "gen_passphrase") {
                withPinIfSet("Enter your PIN to change the backup passphrase.") {
                    newPassphrase(then = { Toast.makeText(this, "Backup passphrase saved", Toast.LENGTH_LONG).show() })
                }
            } else if (node.id == "gen_passphrase_show") {
                withPinIfSet("Enter your PIN to see the backup passphrase.") { showPassphrase() }
            } else if (node.id == "gen_backup") {
                // A backup holds the login, playlists and AI keys, and "different passphrase" replaces the saved one.
                withPinIfSet("Enter your PIN to back up data.") { startBackup() }
            } else if (node.id == "gen_restore") {
                // A restore replaces the PIN and channel blocks, so it needs the current PIN.
                withPinIfSet("Enter your PIN to restore a backup.") { chooseRestore() }
            } else if (node.id == "groups_show_all" || node.id == "groups_hide_all") {
                setAllGroups(node.id == "groups_show_all")
            } else if (node.id == "gen_update") {
                UpdateUi.checkNow(this)
            } else if (node.id == "manage_groups") {
                pushGroups()
            } else if (node.id == "edit_channels") {
                pushEditGroups()
            } else if (node.id == "editfav") {
                pushEditFavorites(replace = false)
            } else if (node.id == "tidyfav") {
                tidyFavorites()
            } else if (node.id == "restorefav") {
                restoreFavoriteNames()
            } else if (node.id.startsWith("editgrp::")) {
                pushEditChannels(node.id.removePrefix("editgrp::"), replace = false)
            } else if (node.id.startsWith("editch::")) {
                editChannel(node.id.removePrefix("editch::"))
            } else Toast.makeText(
                this, "${node.title} — coming soon", Toast.LENGTH_SHORT
            ).show()
            else -> {}
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from the permission screen: the auto start row says whether it can work.
        if (stack.lastOrNull()?.title.let { it == "General" || it == SETUP_TITLE }) refreshTop()
    }

    /** Android only lets an app open itself after a restart if it may display over other apps. */
    private fun askToShowOnBoot() {
        if (android.provider.Settings.canDrawOverlays(this)) return
        val byHand = "On the TV, open Settings > Apps > Special app access > Display over other apps, and allow Sloth TV."
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("One permission needed")
            .setMessage("To start by itself after a restart, Sloth TV needs permission to display over other apps.\n\n$byHand")
            .setPositiveButton("Open permission") { _, _ ->
                runCatching {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")))
                }.onFailure { Toast.makeText(this, byHand, Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    /** Current display value for a node's subtitle line. */
    private fun subtitleFor(node: SettingNode): String? = when (node) {
        is SettingNode.Category -> node.subtitle
        is SettingNode.Toggle ->
            if (node.key == com.example.livetv.BootReceiver.KEY && store.getBool(node.key, node.default) &&
                !android.provider.Settings.canDrawOverlays(this))
                "Not working yet: allow Sloth TV to display over other apps"
            else node.subtitle
        is SettingNode.Info -> node.subtitle
        is SettingNode.Action -> node.subtitle
        is SettingNode.Choice -> {
            val current = store.getString(node.key, node.default)
            node.options.firstOrNull { it.first == current }?.second
        }
        is SettingNode.Radio ->
            if (store.getString(node.key, "") == node.value) "Selected" else null
        else -> null
    }

    private inner class Adapter(
        val items: List<SettingNode>
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_ROW = 1

        override fun getItemViewType(position: Int) =
            if (items[position] is SettingNode.Header) TYPE_HEADER else TYPE_ROW

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderVH(inflater.inflate(R.layout.item_setting_header, parent, false))
            } else {
                RowVH(inflater.inflate(R.layout.item_setting, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val node = items[position]
            if (holder is HeaderVH) {
                holder.text.text = node.title
                holder.text.setTextColor(palette.accent)
                return
            }
            holder as RowVH
            holder.title.text = node.title
            holder.itemView.background = palette.rowBackground(8f * resources.displayMetrics.density)
            holder.title.setTextColor(palette.titleColors())
            holder.subtitle.setTextColor(palette.dimColors())
            val sub = subtitleFor(node)
            holder.subtitle.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
            holder.subtitle.text = sub ?: ""

            if (node is SettingNode.Toggle) {
                holder.toggle.visibility = View.VISIBLE
                val on = store.getBool(node.key, node.default)
                holder.toggle.isChecked = on
                val tint = ColorStateList.valueOf(if (on) palette.accent else grey)
                holder.toggle.thumbTintList = tint
            } else {
                holder.toggle.visibility = View.GONE
            }

            // Rows are reused, so a row that is not a playlist must lose an earlier one's hold.
            val held = (node as? SettingNode.Action)?.id?.takeIf { it.startsWith("pl::") }?.removePrefix("pl::")
            if (held != null) holder.itemView.onHold { playlistHeld(held) }
            else {
                holder.itemView.setTag(com.example.livetv.R.id.tag_long_press, null)
                holder.itemView.setOnLongClickListener(null)
                holder.itemView.isLongClickable = false
            }
            holder.itemView.setOnClickListener { onRowClick(node, holder.bindingAdapterPosition) }
            holder.itemView.isFocusable = true
            holder.itemView.isFocusableInTouchMode = false
        }

        override fun getItemCount() = items.size
    }

    private class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.settingHeader)
    }

    private class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.settingTitle)
        val subtitle: TextView = v.findViewById(R.id.settingSubtitle)
        val toggle: SwitchCompat = v.findViewById(R.id.settingToggle)
    }
}
