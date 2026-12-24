package com.example.livetv.data

import android.content.Context
import java.security.MessageDigest

/**
 * The user's own order for a list: the channels of one view (a Favorites list, a group, a playlist's channels),
 * or the groups of one playlist. A list starts in the order chosen in Settings; moving something saves its order
 * here, and anything added later is sorted into it. Only fingerprints are stored, never stream addresses.
 */
object ViewOrder {

    /** Goes up with every change, so an open screen knows to arrange itself again. */
    var version = 0
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("view_order", Context.MODE_PRIVATE)

    private fun print(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private const val GROUPS = "groups_"
    private const val FAVORITES = "fav_"
    private fun name(view: String) = when {
        view.startsWith("groups") -> GROUPS
        view.contains("\u0001favorites") -> FAVORITES
        else -> ""
    } + print(view)

    /** The saved order of [view], moving one saved by an earlier version to its present name. */
    private fun saved(context: Context, view: String): String? {
        val p = prefs(context)
        p.getString(name(view), null)?.let { return it }
        val old = p.getString(print(view), null) ?: return null
        p.edit().putString(name(view), old).remove(print(view)).apply()
        return old
    }

    /**
     * A channel that left the favorites loses its place there, so adding it again sorts it in like a new one.
     */
    fun forgetFavorite(context: Context, url: String) {
        val gone = print(url)
        val p = prefs(context)
        val edit = p.edit()
        for ((key, value) in p.all) if (key.startsWith(FAVORITES)) {
            edit.putString(key, value.toString().split(',').filter { it != gone }.joinToString(","))
        }
        edit.apply()
        version++
    }

    private fun channelOrders(context: Context) =
        prefs(context).all.filterKeys { !it.startsWith(GROUPS) }.mapValues { it.value.toString() }

    /** Forgets every moved group. */
    fun clearGroups(context: Context) {
        val keys = prefs(context).all.keys.filter { it.startsWith(GROUPS) }
        prefs(context).edit().apply { keys.forEach { remove(it) } }.apply()
        version++
    }

    /** True when the user has moved channels in any list. */
    fun hasChannelOrders(context: Context) = channelOrders(context).isNotEmpty()

    /** Forgets every moved channel (the groups' order stays). Returns how to put them back. */
    fun clearChannels(context: Context): () -> Unit {
        val before = channelOrders(context)
        prefs(context).edit().apply { before.keys.forEach { remove(it) } }.apply()
        version++
        return {
            prefs(context).edit().apply { before.forEach { (k, v) -> putString(k, v) } }.apply()
            version++
        }
    }

    fun has(context: Context, view: String) = saved(context, view) != null

    /** True when [item] has a place in the user's saved order for [view]. */
    fun isPlaced(context: Context, view: String, item: String) =
        saved(context, view)?.split(',')?.contains(print(item)) == true

    /** [items] (given in the usual, sorted order) arranged as saved for [view]. */
    fun <T> apply(context: Context, view: String, items: List<T>, id: (T) -> String): List<T> {
        val order = saved(context, view) ?: return items
        return arrange(order.split(','), items) { print(id(it)) }
    }

    /**
     * The saved items in their saved order, with each other item sorted in: before the first channel the user did
     * not move that comes later in the usual order. "Not moved" is the longest run still in the usual order, so
     * one that was moved does not drag newcomers along with it.
     */
    fun <T> arrange(saved: List<String>, items: List<T>, id: (T) -> String): List<T> {
        val place = HashMap<String, Int>()
        saved.forEachIndexed { i, s -> place.putIfAbsent(s, i) }
        val ids = items.map(id)
        val kept = items.indices.filter { ids[it] in place }.sortedBy { place[ids[it]] }     // usual positions
        if (kept.isEmpty()) return items

        // Longest increasing run of usual positions within the saved order.
        val tails = ArrayList<Int>()                    // index into kept of the best run end, per length
        val before = IntArray(kept.size) { -1 }
        for (i in kept.indices) {
            var low = 0
            var high = tails.size
            while (low < high) { val mid = (low + high) / 2; if (kept[tails[mid]] < kept[i]) low = mid + 1 else high = mid }
            if (low > 0) before[i] = tails[low - 1]
            if (low == tails.size) tails.add(i) else tails[low] = i
        }
        val anchors = HashSet<Int>()
        var at = tails.lastOrNull() ?: -1
        while (at >= 0) { anchors.add(kept[at]); at = before[at] }

        // Newcomers, in usual order, go just before the next anchor; after the last anchor if there is none.
        val newcomers = items.indices.filter { ids[it] !in place }
        val ahead = HashMap<Int, MutableList<Int>>()    // anchor -> newcomers placed before it
        val sortedAnchors = anchors.sorted()
        val tail = ArrayList<Int>()
        var next = 0
        for (n in newcomers) {
            while (next < sortedAnchors.size && sortedAnchors[next] < n) next++
            if (next < sortedAnchors.size) ahead.getOrPut(sortedAnchors[next]) { ArrayList() }.add(n) else tail.add(n)
        }
        val out = ArrayList<Int>(items.size)
        val lastAnchor = sortedAnchors.lastOrNull()
        for (k in kept) {
            ahead[k]?.let { out.addAll(it) }
            out.add(k)
            if (k == lastAnchor) out.addAll(tail)
        }
        return out.map { items[it] }
    }

    fun save(context: Context, view: String, ids: List<String>) {
        prefs(context).edit().putString(name(view), ids.joinToString(",") { print(it) }).apply()
        version++
    }

    fun snapshot(context: Context, view: String): String? = saved(context, view)

    fun restore(context: Context, view: String, saved: String?) {
        if (saved == null) clear(context, view)
        else { prefs(context).edit().putString(name(view), saved).apply(); version++ }
    }

    /** Back to the usual order. */
    fun clear(context: Context, view: String) {
        prefs(context).edit().remove(name(view)).remove(print(view)).apply()
        version++
    }
}
