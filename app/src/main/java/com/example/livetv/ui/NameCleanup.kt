package com.example.livetv.ui

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.NameTidy
import com.example.livetv.data.PlaylistRepository
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.model.Channel
import com.example.livetv.settings.SettingsStore
import kotlinx.coroutines.launch

/**
 * Suggests shorter names for favorite channels ([NameTidy]). It is offered whenever a favorite is added or
 * removed; nothing is renamed until the user says so. "Keep as is" leaves that channel alone for good: it is
 * only brought up again if its name changes.
 */
object NameCleanup {

    class Change(val channel: Channel, val from: String, val to: String)

    private var categoryGuide: PlaylistRepository.Guide? = null
    private var categoryMap: Map<String, Set<String>> = emptyMap()

    private fun categories(guide: PlaylistRepository.Guide): Map<String, Set<String>> {
        if (categoryGuide !== guide) {
            categoryMap = guide.channels.groupBy { it.playlistId }
                .mapValues { (_, channels) -> NameTidy.categories(channels.map { it.name }) }
            categoryGuide = guide
        }
        return categoryMap
    }

    private fun declined(context: Context) = context.getSharedPreferences("name_cleanup", Context.MODE_PRIVATE)
    private fun key(c: Channel) = "kept:" + c.streamUrl.hashCode()           // value: the name that was kept

    /** True when the user chose to keep this channel's name and it still is that name. */
    private fun isKept(context: Context, c: Channel, shown: String): Boolean {
        val saved = declined(context)
        // Earlier versions remembered the suggestion that was turned down: turn that into "this name is kept".
        val old = "keep:" + c.streamUrl.hashCode()
        if (saved.contains(old)) saved.edit().remove(old).putString(key(c), shown).apply()
        return saved.getString(key(c), null) == shown
    }

    /**
     * What could be renamed among the favorites. Names are compared across every playlist's favorites; with
     * [playlist] only its channels are listed (plus a West feed elsewhere that now needs telling apart).
     */
    suspend fun pending(context: Context, includeDeclined: Boolean = false, playlist: String? = null): List<Change> =
        compute(context, AppDatabase.get(context).favoriteDao().allUrls().toSet(), includeDeclined, playlist)

    /** [keep]: prefixes the user wants left alone; [alsoRemove]: further prefixes or end words to drop. */
    fun compute(
        context: Context, starred: Set<String>, includeDeclined: Boolean, playlist: String? = null,
        keep: Set<String> = emptySet(), alsoRemove: Set<String> = emptySet()
    ): List<Change> {
        val guide = GuideHolder.guide ?: return emptyList()
        val channels = guide.channels.filter { it.streamUrl in starred }.distinctBy { it.streamUrl }
        val overrides = ChannelOverrides.get(context)
        val found = categories(guide)
        val kept = keep.map { it.uppercase() }.toSet()
        val more = alsoRemove.map { it.uppercase() }.toSet()
        val names = NameTidy.tidyAll(channels.map {
            NameTidy.Named(overrides.name(it), it.name, (found[it.playlistId] ?: NameTidy.KNOWN) - kept + more, alsoRemove)
        })
        return channels.indices.mapNotNull { i ->
            val c = channels[i]
            val now = overrides.name(c)
            val short = names[i]
            when {
                short == now -> null
                playlist != null && c.playlistId != playlist && !short.endsWith(" WEST") -> null
                isKept(context, c, now) && !includeDeclined -> null
                else -> Change(c, now, short)
            }
        }
    }

    fun apply(context: Context, changes: List<Change>) {
        val overrides = ChannelOverrides.get(context)
        changes.forEach { overrides.setName(it.channel.streamUrl, it.to.takeIf { name -> name != it.channel.name }) }
        SettingsStore(context).setBool("names_editor", true)
    }

    fun describe(changes: List<Change>, limit: Int = 8): String =
        changes.take(limit).joinToString("\n") { "${it.from}  →  ${it.to}" } +
            if (changes.size > limit) "\n...and ${changes.size - limit} more" else ""

    /** After a favorite was added or removed: offer whatever clean-up that leaves to do. */
    fun offer(activity: AppCompatActivity, after: () -> Unit = {}) {
        activity.lifecycleScope.launch {
            val changes = pending(activity)
            if (changes.isEmpty() || activity.isFinishing) return@launch
            AlertDialog.Builder(activity)
                .setTitle(if (changes.size == 1) "Clean up this name?" else "Clean up ${changes.size} favorite names?")
                .setMessage(describe(changes))
                .setPositiveButton("Rename") { _, _ ->
                    apply(activity, changes)
                    Toast.makeText(activity, if (changes.size == 1) "Renamed" else "${changes.size} renamed", Toast.LENGTH_SHORT).show()
                    after()
                }
                .setNegativeButton("Keep as is") { _, _ ->
                    declined(activity).edit().apply { changes.forEach { putString(key(it.channel), it.from) } }.apply()
                }
                .show()
                .getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
        }
    }
}
