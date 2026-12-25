package com.example.livetv.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.example.livetv.recording.RecordingManager
import com.example.livetv.recording.RecordingService
import com.example.livetv.settings.SettingsStore
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Updates from GitHub releases. A release is tagged `build-<versionCode>` and holds `SlothTV-<app id>.apk`.
 *
 * Which releases a copy reads goes by the key it is signed with. A copy someone built themselves is signed with
 * another key, could not be updated by these files, and so never checks. To give your own version updates, put your
 * repository and your key's SHA-256 here (`keytool -list -v -keystore ...`).
 *
 * Installing over the same app with the same key keeps everything on the TV.
 */
object Updater {

    /** [needsKey]: the repository is private, so reading it takes an access key entered on the TV. */
    class Source(val repo: String, val needsKey: Boolean)

    private val SOURCES = mapOf(
        // the installer anyone may download
        "de374b723b8026bb10bacadee74c0a09a180292c07475d2d9621d627a700f296" to Source("onebaldegg/Sloth-TV-Public", false),
        // the owner's own app
        "f251aff8622d0953880a9d86adc8f54d96966d55865f3e53be6f51f9ab2ae520" to Source("onebaldegg/Sloth-TV", true)
    )

    private const val API = "https://api.github.com/repos/"
    private const val MAX_BYTES = 100L * 1024 * 1024

    class Update(val build: Long, val name: String, val notes: String, val url: String)

    /** The access key was missing or refused. */
    class KeyRefused : IOException("The access key was not accepted")

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .followSslRedirects(false).build()          // never from a secure address to a plain one
    }

    fun source(context: Context): Source? = signers(installed(context)).singleOrNull()?.let { SOURCES[it] }

    fun versionName(context: Context): String = installed(context).versionName ?: ""

    fun buildOfTag(tag: String): Long? = Regex("build-(\\d{1,12})").matchEntire(tag)?.groupValues?.get(1)?.toLong()

    /** The newer version on offer, or null when this one is the latest. Blocking. */
    fun check(context: Context, source: Source, key: String?): Update? {
        http.newCall(request(API + source.repo + "/releases/latest", source, key, "application/vnd.github+json")).execute().use { r ->
            if (r.code == 401 || r.code == 403 && source.needsKey) throw KeyRefused()
            if (r.code == 404) {
                // A private repository also answers 404 to a key that cannot see it.
                if (source.needsKey && !canSee(source, key)) throw KeyRefused()
                return null                              // nothing released yet
            }
            if (!r.isSuccessful) throw IOException("GitHub answered ${r.code}")
            val json = JSONObject(r.body?.string().orEmpty())
            val build = buildOfTag(json.optString("tag_name")) ?: return null
            if (build <= code(installed(context))) return null
            val wanted = "SlothTV-${context.packageName}.apk"
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val url = a.optString("url")
                if (a.optString("name") == wanted && url.startsWith(API)) {
                    return Update(build, json.optString("name").ifBlank { "build $build" }.take(80),
                        json.optString("body").trim().take(600), url)
                }
            }
            return null
        }
    }

    private fun canSee(source: Source, key: String?) =
        http.newCall(request(API + source.repo, source, key, "application/vnd.github+json")).execute().use { it.isSuccessful }

    private fun request(url: String, source: Source, key: String?, accept: String): Request {
        val b = Request.Builder().url(url).header("Accept", accept).header("User-Agent", "SlothTV")
        // The key goes to GitHub only: it is not passed on when a download is redirected elsewhere.
        if (source.needsKey) {
            if (key.isNullOrBlank() || key.any { it.code !in 33..126 }) throw KeyRefused()
            b.header("Authorization", "Bearer $key")
        }
        return b.build()
    }

    /** Downloads [update] and checks it is this app, signed with the same key, and newer. Blocking. */
    fun download(context: Context, source: Source, key: String?, update: Update, progress: (Int) -> Unit): File {
        val file = File(context.cacheDir, "update.apk")
        try {
            http.newCall(request(update.url, source, key, "application/octet-stream")).execute().use { r ->
                if (!r.isSuccessful) throw IOException("The download failed (${r.code})")
                val body = r.body ?: throw IOException("The download was empty")
                val total = body.contentLength()
                var done = 0L
                var shown = -1
                body.byteStream().use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > MAX_BYTES) throw IOException("The download is too large")
                            out.write(buf, 0, n)
                            val percent = if (total > 0) (done * 100 / total).toInt() else 0
                            if (percent != shown) { shown = percent; progress(percent) }
                        }
                    }
                }
            }
            @Suppress("DEPRECATION")
            val apk = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)
                ?: throw IOException("The downloaded file is not an app")
            val mine = installed(context)
            if (apk.packageName != context.packageName || signers(apk) != signers(mine))
                throw IOException("The downloaded file is not a genuine update of this app")
            if (code(apk) <= code(mine)) throw IOException("The downloaded file is not newer than this app")
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** True while installing would cut off a recording: one is running, or one starts within 10 minutes. */
    suspend fun recordingInTheWay(context: Context): Boolean {
        if (RecordingService.liveNow().isNotEmpty()) return true
        val soon = System.currentTimeMillis() + 10 * 60_000
        return RecordingManager(context).upcoming().any { it.startMillis < soon }
    }

    /** Hands the file to Android, which asks the user to confirm. Blocking. */
    fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = Intent(context, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0   // Android fills in the result
                SettingsStore(context).setBool(UpdateReceiver.REOPEN, true)
                session.commit(PendingIntent.getBroadcast(context, id, status, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        } finally {
            file.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun installed(context: Context): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> = info.signatures.orEmpty().mapTo(HashSet()) { s ->
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun code(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}
