package com.example.livetv.data

import android.content.Context
import com.example.livetv.model.Channel
import com.example.livetv.model.Program
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The last downloaded guide of each playlist, kept on the device so a cold start shows channels and listings right
 * away instead of waiting for the download. Stored in the cache folder (not included in backups, since stream
 * addresses can contain your login) and compressed.
 */
object GuideCache {

    private const val MAGIC = 0x534C4731          // "SLG1"

    class Saved(val guide: PlaylistRepository.Guide, val savedAt: Long)

    private fun file(ctx: Context, id: String): File {
        val dir = File(ctx.applicationContext.cacheDir, "guide").apply { mkdirs() }
        return File(dir, "g_" + id.filter { it.isLetterOrDigit() } + ".bin")
    }

    fun delete(ctx: Context, id: String) { runCatching { file(ctx, id).delete() } }

    /** Rewrites every saved guide in the current format, keeping the time it was downloaded. */
    fun resave(ctx: Context) {
        val dir = File(ctx.applicationContext.cacheDir, "guide")
        dir.listFiles()?.filter { it.name.startsWith("g_") && it.name.endsWith(".bin") }?.forEach { f ->
            val id = f.name.removePrefix("g_").removeSuffix(".bin")
            val saved = load(ctx, id) ?: return@forEach
            save(ctx, id, saved.guide, saved.savedAt)
        }
    }

    @Synchronized
    fun save(ctx: Context, id: String, guide: PlaylistRepository.Guide, savedAt: Long = System.currentTimeMillis()) {
        val target = file(ctx, id)
        val tmp = File(target.parentFile, target.name + ".tmp")
        runCatching {
            DataOutputStream(BufferedOutputStream(GZIPOutputStream(tmp.outputStream(), 64 * 1024), 64 * 1024)).use { o ->
                o.writeInt(MAGIC)
                o.writeLong(savedAt)
                o.writeInt(guide.channels.size)
                for (c in guide.channels) {
                    str(o, c.tvgId); str(o, c.name); str(o, c.logoUrl); str(o, c.group)
                    str(o, UrlVault.seal(c.streamUrl)); str(o, c.userAgent); str(o, c.referer); str(o, c.playlistId)
                }
                o.writeInt(guide.epg.size)
                for ((key, list) in guide.epg) {
                    o.writeUTF(key)
                    o.writeInt(list.size)
                    for (p in list) { o.writeUTF(p.title); str(o, p.description); o.writeLong(p.startMillis); o.writeLong(p.stopMillis) }
                }
            }
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        }.onFailure { tmp.delete() }
    }

    fun load(ctx: Context, id: String): Saved? {
        val f = file(ctx, id)
        if (!f.exists()) return null
        return runCatching {
            DataInputStream(BufferedInputStream(GZIPInputStream(f.inputStream(), 64 * 1024), 64 * 1024)).use { i ->
                if (i.readInt() != MAGIC) return null
                val pool = HashMap<String, String>(1 shl 15)
                fun one(s: String?): String? = if (s == null) null else pool.getOrPut(s) { s }
                val savedAt = i.readLong()
                val n = i.readInt()
                require(n in 0..2_000_000)
                val channels = ArrayList<Channel>(n.coerceAtMost(100_000))
                repeat(n) {
                    channels += Channel(
                        tvgId = one(rd(i)), name = rd(i).orEmpty(), logoUrl = one(rd(i)), group = one(rd(i)),
                        streamUrl = UrlVault.open(rd(i).orEmpty()), userAgent = one(rd(i)), referer = one(rd(i)), playlistId = one(rd(i)).orEmpty()
                    )
                }
                val m = i.readInt()
                require(m in 0..2_000_000)
                val epg = HashMap<String, List<Program>>(m.coerceAtMost(100_000) * 2)
                repeat(m) {
                    val key = i.readUTF()
                    val k = i.readInt()
                    require(k in 0..2_000_000)
                    val list = ArrayList<Program>(k.coerceAtMost(100_000))
                    repeat(k) { list += Program(key, one(i.readUTF())!!, one(rd(i)), i.readLong(), i.readLong()) }
                    epg[key] = list
                }
                Saved(PlaylistRepository.Guide(channels, epg), savedAt)
            }
        }.getOrNull().also { if (it == null) f.delete() }
    }

    private fun str(o: DataOutputStream, s: String?) {
        if (s == null) o.writeBoolean(false) else { o.writeBoolean(true); o.writeUTF(s) }
    }

    private fun rd(i: DataInputStream): String? = if (i.readBoolean()) i.readUTF() else null
}
