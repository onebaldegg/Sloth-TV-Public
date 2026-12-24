package com.example.livetv.recording

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import com.example.livetv.settings.SettingsStore
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where recordings are written. The app itself always stays on the Shield; only the recordings can live on a USB
 * drive. The folder is Sloth TV's own folder on the drive (Android/data/<app>/files/Recordings), which the app can
 * write to without any extra permission. Note that Android removes it if the app is uninstalled.
 */
object RecordingStorage {

    data class Vol(
        val key: String,          // "internal" or the drive's id
        val label: String,        // what the user sees
        val dir: File,            // the app's folder on that storage
        val removable: Boolean,
        val total: Long,
        val free: Long
    ) {
        val recordings: File get() = File(dir, "Recordings")
    }

    fun gb(bytes: Long) = if (bytes >= 100L shl 30) "%d GB".format(bytes shr 30) else "%.1f GB".format(bytes / 1073741824.0)

    /** Every storage the app can record to that is connected and writable right now. */
    fun volumes(ctx: Context): List<Vol> {
        val app = ctx.applicationContext
        val sm = app.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val out = ArrayList<Vol>()
        app.getExternalFilesDirs(null).forEachIndexed { i, dir ->
            if (dir == null) return@forEachIndexed
            if (Environment.getExternalStorageState(dir) != Environment.MEDIA_MOUNTED) return@forEachIndexed
            val removable = i > 0 && runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(true)
            val sv = runCatching { sm.getStorageVolume(dir) }.getOrNull()
            val id = if (!removable) "internal" else (sv?.uuid ?: dir.absolutePath.substringAfter("/storage/").substringBefore('/'))
            val name = if (!removable) "Shield internal storage"
            else (sv?.getDescription(app)?.takeIf { it.isNotBlank() } ?: "USB drive") + " (" + id + ")"
            val st = runCatching { StatFs(dir.path) }.getOrNull()
            out += Vol(id, name, dir, removable, st?.totalBytes ?: 0, st?.availableBytes ?: 0)
        }
        return out
    }

    fun selectedKey(ctx: Context) = SettingsStore(ctx).getString("rec_storage", "auto")

    /** The storage recordings go to: your choice, else the USB drive when connected, else the Shield. */
    fun chosen(ctx: Context): Vol? {
        val all = volumes(ctx)
        val key = selectedKey(ctx)
        if (key != "auto") all.firstOrNull { it.key == key }?.let { return it }
        return all.firstOrNull { it.removable } ?: all.firstOrNull()
    }

    fun minFreeBytes(ctx: Context): Long =
        (SettingsStore(ctx).getString("rec_min_free_gb", "2").toLongOrNull() ?: 2L) shl 30

    /** A new file for a recording, on the chosen storage if it has room, else on any storage that does. */
    fun newFile(ctx: Context, title: String, reserve: Boolean = true): File? = synchronized(claimed) {
        val min = minFreeBytes(ctx)
        val all = volumes(ctx)
        val first = chosen(ctx)
        val order = listOfNotNull(first) + all.filter { it.key != first?.key }
        val vol = order.firstOrNull { it.free > min } ?: return@synchronized null
        val dir = vol.recordings
        if (!dir.exists() && !dir.mkdirs()) return@synchronized null
        // The file is named after the program. A date is added only when that name is already taken.
        val safe = fileName(title)
        fun taken(f: File) = f.exists() || f.path in claimed
        var f = File(dir, "$safe.ts")
        if (taken(f)) {
            val stamp = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date())
            f = File(dir, "$safe - $stamp.ts")
            var n = 2
            while (taken(f)) f = File(dir, "$safe - $stamp ($n).ts").also { n++ }
        }
        // The file is created a little later (after a connection is claimed), so two recordings that start together
        // must not be given the same name meanwhile.
        if (reserve) claimed += f.path
        f
    }

    private val claimed = HashSet<String>()

    /** A recording is over: its names no longer need holding back (the files exist now, or never will). */
    fun release(files: Collection<File>) = synchronized(claimed) { files.forEach { claimed -= it.path } }

    /** The program title as a file name: only the characters drives do not allow are changed. */
    fun fileName(title: String): String = title.replace(": ", " - ").replace(':', '-')
        .replace(Regex("""[\\/*?"<>|\p{Cntrl}]"""), "").replace(Regex("\\s+"), " ").trim().trim('.')
        .take(100).let { cutBytes(it, 150) }.trim().ifEmpty { "Recording" }

    /** At most [max] bytes as UTF-8, cut between letters: drives allow 255 bytes in a name, and a date and ".ts" follow. */
    private fun cutBytes(text: String, max: Int): String {
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val cp = text.codePointAt(end)
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + n > max) break
            bytes += n
            end += Character.charCount(cp)
        }
        return text.substring(0, end)
    }

    fun freeBytes(file: File): Long = runCatching { StatFs(file.parentFile?.path ?: file.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    // ---------------------------------------------------------------- drive check

    class Check(val ok: Boolean, val lines: List<String>)

    /** Tests a storage the way a recording uses it: can we write, are big files allowed, is it fast enough? */
    fun check(ctx: Context, vol: Vol): Check {
        val lines = ArrayList<String>()
        var ok = true
        lines += vol.label
        lines += "Space: ${gb(vol.free)} free of ${gb(vol.total)}"
        val dir = vol.recordings
        if (!dir.exists() && !dir.mkdirs()) return Check(false, lines + "Cannot create the Recordings folder here")
        lines += "Folder: " + dir.path.replace("/storage/", "")
        val probe = File(dir, ".check.tmp")
        try {
            // 1) Writing, and speed (an HD recording needs about 1 to 3 MB/s).
            val chunk = ByteArray(1 shl 20)
            val t0 = System.nanoTime()
            RandomAccessFile(probe, "rw").use { f ->
                repeat(48) { f.write(chunk) }
                f.fd.sync()
            }
            val secs = (System.nanoTime() - t0) / 1e9
            val speed = 48 / secs.coerceAtLeast(0.001)
            lines += "Write speed: %.0f MB/s %s".format(speed, if (speed >= 8) "(plenty)" else if (speed >= 3) "(enough)" else "(TOO SLOW for HD)")
            if (speed < 3) ok = false
            // 2) Large files: FAT32 cannot hold a file over 4 GB, which would stop long recordings.
            val big = runCatching {
                RandomAccessFile(probe, "rw").use { f -> f.setLength(4_500_000_000L); f.seek(4_400_000_000L); f.write(1) }
                true
            }.getOrDefault(false)
            lines += if (big) "Large files (over 4 GB): supported" else "Large files (over 4 GB): NOT supported. This drive looks like FAT32. Reformat it as exFAT or NTFS."
            if (!big) ok = false
        } catch (e: Exception) {
            ok = false
            lines += "Write test failed: " + (e.message ?: e.javaClass.simpleName)
        } finally { runCatching { probe.delete() } }
        if (vol.free < minFreeBytes(ctx) * 2) { ok = false; lines += "Low space: free up room, or lower the \"Keep free space\" setting" }
        return Check(ok, lines)
    }
}
