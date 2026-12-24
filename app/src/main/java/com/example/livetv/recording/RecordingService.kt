package com.example.livetv.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.example.livetv.R
import com.example.livetv.data.local.AppDatabase
import com.example.livetv.data.local.RecordingEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Foreground service that records live streams to disk (several at once, one per channel).
 *
 * Media3's DownloadHelper refuses live content, so we capture it ourselves into a .ts file that plays back in the
 * normal player:
 *   - HLS (.m3u8): poll the playlist and append each new segment. A busy or briefly unreachable server is retried
 *     instead of ending the recording; only several minutes without any data give up.
 *   - Raw TS: stream the bytes to the file and reconnect if the connection drops.
 * When a stream stops giving video, the recording carries on from a backup stream of the same channel if there is
 * one (Settings > Playback); what was already saved stays, and the rest goes into a "(part 2)" file.
 * It keeps the Shield awake while recording, stops cleanly if the drive fills up, and records to the folder chosen in
 * Settings > Other > Recordings (the USB drive when one is connected).
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** For playlists and pieces of video, which must arrive whole and in good time (the raw stream has no end). */
    private val limited = http.newBuilder().callTimeout(120, TimeUnit.SECONDS).build()

    /**
     * One recording. [key] is its own, so two shows on one channel can record side by side, each on its own
     * connection, while one runs late and the next starts early. [url] is the channel.
     */
    private class Rec(val key: String, val url: String, val title: String, val channel: String, ua: String?, val scheduleId: Long) {
        @Volatile var ua = ua                       // of the stream being captured
        @Volatile var source = url                  // the stream being captured: [url] or a backup of it
        @Volatile var giveUpMs = GIVE_UP_MS         // shorter while there is a backup to move to
        @Volatile var id: Long = -1
        @Volatile var call: Call? = null
        @Volatile var file: File? = null
        var job: Job? = null
        val begun = System.currentTimeMillis()
        @Volatile var answered: String? = null      // where the last playlist came from, after redirects
    }

    private class DiskError(message: String) : Exception(message)

    private val recs = ConcurrentHashMap<String, Rec>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val gate = Any()                        // a recording ending and another starting must not interleave
    @Volatile private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val url = intent.getStringExtra(EXTRA_URL)
            val key = intent.getStringExtra(EXTRA_KEY)
            val chosen = recs.values.filter { if (key != null) it.key == key else url == null || it.url == url }
            chosen.forEach { stopRec(it) }
            val app = applicationContext
            val schedules = chosen.map { it.scheduleId }.filter { it >= 0 }
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val manager = RecordingManager(app)
                    // one recording forgets its own schedule; a whole channel (or everything) forgets what is on now
                    if (key != null) schedules.forEach { manager.forget(it) } else manager.forgetCurrent(url)
                }
            }
            // The stop request is a start too: unless it is counted, stopSelf() after the last recording is refused
            // and the service stays running with nothing to do.
            synchronized(gate) { lastStartId = startId }
            if (recs.isEmpty()) { stopForegroundCompat(); stopSelf(startId) }      // not a start that came after this stop
            return START_NOT_STICKY
        }
        val url = intent?.getStringExtra(EXTRA_URL)
        val key = intent?.getStringExtra(EXTRA_KEY)
        if (url == null || key == null) { stopForegroundCompat(); stopSelf(startId); return START_NOT_STICKY }
        val rec = Rec(
            key, url, intent.getStringExtra(EXTRA_TITLE) ?: "Recording",
            intent.getStringExtra(EXTRA_CHANNEL) ?: "", intent.getStringExtra(EXTRA_USER_AGENT),
            intent.getLongExtra(EXTRA_SCHEDULE, -1)
        )
        startForegroundNotice(rec.title)
        synchronized(gate) {
            lastStartId = startId          // under the same lock the ending recording takes before it stops the service
            if (recs.putIfAbsent(key, rec) != null) { updateNotice(); return START_NOT_STICKY }
            active = true
            acquireLocks()
        }
        updateNotice()
        rec.job = scope.launch { run(rec) }
        return START_NOT_STICKY
    }

    private fun stopRec(rec: Rec) {
        rec.job?.cancel()
        rec.call?.cancel()
    }

    /** Takes a connection of the subscription [rec] streams from; false while other recordings hold them all. */
    private fun claim(rec: Rec): Boolean = synchronized(inUse) {
        val login = com.example.livetv.recording.Connections.logins(this)
        val key = login(rec.source)
        val others = inUse.filterKeys { it != rec.key }.values.count { key != null && login(it) == key }
        if (others >= Connections.limit(this, key)) return false
        inUse[rec.key] = rec.source
        true
    }

    // ---------------------------------------------------------------- one recording

    private suspend fun run(rec: Rec) {
        val db = AppDatabase.get(this)
        var problem: String? = null
        val tried = hashSetOf(rec.url)
        var gaveWay = false
        var part = 1
        var file = RecordingStorage.newFile(this, rec.title)
        val reserved = ArrayList<File>()
        file?.let { reserved += it }
        try {
            if (file == null) problem = "No storage with enough free space"
            // Only start within the subscription's connections. A recording just ending frees one within moments.
            var waited = 0
            while (problem == null && !claim(rec)) {
                // No spare connection for both: the earlier show on this channel gives up its late minutes.
                if (!gaveWay) {
                    gaveWay = true
                    recs.values.filter { it !== rec && it.url == rec.url && it.begun < rec.begun }.forEach {
                        android.util.Log.i("SlothRecord", "no spare connection: ending '${it.title}' to start '${rec.title}'")
                        stopRec(it)
                    }
                }
                if (waited >= 90) problem = "No free connection: other recordings are using them all" else { delay(3_000); waited += 3 }
            }
            if (problem == null) { changed(); delay(1_500) }          // let anything on screen let go first
            while (file != null && problem == null) {
                if (rec.id < 0) startEntry(rec, db, file, if (part == 1) rec.title else "${rec.title} (part $part)")
                // Scheduled recordings can start before anything else has loaded the channel list.
                if (com.example.livetv.data.GuideHolder.guide == null) {
                    runCatching { com.example.livetv.data.GuideLoader.load(this) }
                }
                rec.giveUpMs = if (backupFor(rec, tried) != null) BACKUP_AFTER_MS else GIVE_UP_MS
                var driveFailed = false
                problem = try {
                    if (rec.source.contains(".m3u8", ignoreCase = true)) captureHls(rec, file) else captureRaw(rec, file)
                } catch (e: DiskError) { driveFailed = true; "Could not write to the drive: ${e.message}" }
                catch (e: kotlinx.coroutines.CancellationException) { null }
                catch (e: Exception) { e.message ?: "Recording failed" }
                catch (e: OutOfMemoryError) { "The stream sent too much data" }

                if (problem == null || driveFailed || !currentCoroutineContext().isActive) break
                val next = backupFor(rec, tried) ?: break
                tried += next.streamUrl
                android.util.Log.i("SlothBackup", "recording '${rec.title}': $problem; continuing from '${next.name}'")
                rec.source = next.streamUrl
                rec.ua = next.userAgent
                inUse[rec.key] = next.streamUrl
                changed()
                if (file.length() >= MIN_USEFUL_BYTES) {
                    // Keep what was saved as it is; two sources in one file would not play back properly.
                    db.recordingDao().finish(rec.id, RecordingEntity.COMPLETED, System.currentTimeMillis())
                    rec.id = -1
                    part++
                    file = RecordingStorage.newFile(this, "${rec.title} part $part")
                    file?.let { reserved += it }
                    if (file == null) problem = "No storage with enough free space"
                }
                // Otherwise nothing worth keeping was written: the same file is started again.
            }
        } finally {
            withContext(NonCancellable) {
                val len = rec.file?.length() ?: 0L
                android.util.Log.i("SlothRecord", "ended '${rec.title}' after ${(System.currentTimeMillis() - rec.begun) / 1000} s, " +
                    "${len / 1_000_000} MB" + (problem?.let { ": $it" } ?: ""))
                if (rec.id >= 0) runCatching {
                    db.recordingDao().finish(
                        rec.id, if (len >= MIN_USEFUL_BYTES) RecordingEntity.COMPLETED else RecordingEntity.FAILED,
                        System.currentTimeMillis())
                }
                if (problem != null) postProblem(rec.title, problem!!)
                RecordingStorage.release(reserved)
                synchronized(gate) { recs.remove(rec.key) }
                running.remove(rec.key)
                inUse.remove(rec.key)
                listed.values.removeAll { it == rec.key }
                changed()
                // Stop only when nothing is left AND no newer start request is waiting: stopSelf(startId) refuses then.
                synchronized(gate) {
                    active = recs.isNotEmpty()
                    if (recs.isEmpty()) { releaseLocks(); stopForegroundCompat(); stopSelf(lastStartId) } else updateNotice()
                }
            }
        }
    }

    private fun backupFor(rec: Rec, tried: Set<String>) =
        com.example.livetv.data.BackupFinder.next(this, rec.url, rec.channel.ifBlank { rec.title }, tried, own = rec.key)

    /** Lists a new recording file. */
    private suspend fun startEntry(rec: Rec, db: AppDatabase, file: File, title: String) {
        rec.file = file
        listed[file.absolutePath] = rec.key
        rec.id = db.recordingDao().insert(
            RecordingEntity(
                title = title, channelName = rec.channel, filePath = file.absolutePath,
                startMillis = System.currentTimeMillis(), endMillis = null, status = RecordingEntity.RUNNING
            )
        )
        scope.launch {      // remember the description, logo and air time for playback
            runCatching { RecordingMeta.capture(this@RecordingService, file.absolutePath, rec.url, title, rec.channel) }
        }
    }

    private fun req(rec: Rec, url: String): Request {
        val b = Request.Builder().url(url)
        b.header("User-Agent", rec.ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)    // many providers reject OkHttp's own
        return b.build()
    }

    private suspend fun httpText(rec: Rec, url: String): String {
        val call = limited.newCall(req(rec, url)); rec.call = call
        return withContext(Dispatchers.IO) {
            call.execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                rec.answered = r.request.url.toString()
                com.example.livetv.playback.BoundedBody.text(r.body, com.example.livetv.playback.BoundedBody.PLAYLIST_MAX)
            }
        }
    }

    /** Playlist fetch that tolerates a few failures in a row. */
    private suspend fun httpTextRetry(rec: Rec, url: String, tries: Int): String? {
        repeat(tries) { i ->
            try { return httpText(rec, url) } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) return null
                delay(1000L * (i + 1))
            }
        }
        return null
    }

    // ---------------------------------------------------------------- HLS

    /** @return null when it ended normally (you stopped it, or the stream ended), else what went wrong. */
    private suspend fun captureHls(rec: Rec, file: File): String? {
        var mediaUrl = rec.source
        rec.answered = null
        val tries = if (rec.giveUpMs < GIVE_UP_MS) 3 else 6
        var text = httpTextRetry(rec, mediaUrl, tries) ?: return "Could not open the stream"
        if (text.contains("#EXT-X-STREAM-INF")) {
            bestVariant(mediaUrl, text)?.let { mediaUrl = it; text = httpTextRetry(rec, mediaUrl, 6) ?: return "Could not open the stream" }
        }
        if (Regex("#EXT-X-KEY:.*METHOD=(?!NONE)").containsMatchIn(text)) return "This stream is encrypted and cannot be recorded"

        val seen = LinkedHashSet<String>()
        val min = RecordingStorage.minFreeBytes(this)
        var lastData = System.currentTimeMillis()
        var lastDisk = 0L
        var lastSync = 0L
        var playlist: String? = text
        var firstPass = true
        val follower = com.example.livetv.playback.LineFollower(3)
        val firstUrl = mediaUrl
        FileOutputStream(file).use { out ->
            while (currentCoroutineContext().isActive) {
                val now = System.currentTimeMillis()
                if (now - lastDisk > 10_000) {
                    lastDisk = now
                    if (RecordingStorage.freeBytes(file) < min / 2) return "The drive is nearly full, so the recording was stopped"
                }
                if (playlist == null) playlist = try { httpText(rec, mediaUrl) } catch (e: IOException) { mediaUrl = firstUrl; null }
                // stay with the server that answered: asking the first address again can reach the other one
                if (playlist != null) rec.answered?.let { mediaUrl = it }
                if (playlist == null) {
                    if (now - lastData > rec.giveUpMs) return "The stream stopped responding"
                    delay(2000)
                    continue
                }
                val current: String = playlist!!
                var target = 6
                var got = 0
                var ended = false
                var mediaSeq = 0L
                var hasSeq = false
                val base = mediaUrl.toHttpUrl()
                val segs = ArrayList<String>()
                for (raw in current.lineSequence()) {
                    val line = raw.trim()
                    if (line.startsWith("#EXT-X-TARGETDURATION")) target = line.substringAfter(':').trim().toIntOrNull() ?: 6
                    if (line.startsWith("#EXT-X-MEDIA-SEQUENCE")) { mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L; hasSeq = true }
                    if (line.startsWith("#EXT-X-ENDLIST")) ended = true
                    if (line.isEmpty() || line.startsWith("#")) continue
                    base.resolve(line)?.toString()?.let { segs += it }
                }
                // Segments are told apart by their sequence number: some providers change a segment's web address (a
                // token in it) on every refresh, so comparing addresses re-downloads the same video again and again.
                // [follower] also copes with two servers numbering the same video differently.
                val from = if (!hasSeq || (ended && firstPass)) 0 else follower.pick(mediaSeq, segs.size).from
                if (firstPass) {
                    // Start at the live edge: a playlist can list minutes of older video, which is not part of this recording.
                    firstPass = false
                    if (!ended && !hasSeq) segs.dropLast(3).forEach { seen.add(it.substringBefore('?')) }
                }
                for ((i, segUrl) in segs.withIndex()) {
                    if (!currentCoroutineContext().isActive) break
                    if (hasSeq) {
                        if (i < from) continue
                    } else if (!seen.add(segUrl.substringBefore('?'))) continue
                    // a finished playlist lists every piece at once, so the space is checked before each one
                    if (RecordingStorage.freeBytes(file) < min / 2) return "The drive is nearly full, so the recording was stopped"
                    val bytes = downloadSegment(rec, segUrl)
                    if (bytes != null) {
                        try { out.write(bytes) } catch (e: IOException) { throw DiskError(e.message ?: "write error") }
                        got++; lastData = System.currentTimeMillis()
                    }
                }
                if (seen.size > 600) { val iter = seen.iterator(); repeat(300) { if (iter.hasNext()) { iter.next(); iter.remove() } } }
                try { out.flush() } catch (e: IOException) { throw DiskError(e.message ?: "write error") }
                if (System.currentTimeMillis() - lastSync > 30_000) { lastSync = System.currentTimeMillis(); runCatching { out.fd.sync() } }
                if (ended) return null
                if (System.currentTimeMillis() - lastData > rec.giveUpMs) return "No new video from the stream"
                playlist = null
                delay(if (got > 0) (target * 500L).coerceIn(1000L, 4000L) else 1000L)
            }
            runCatching { out.fd.sync() }
        }
        return null
    }

    /** A segment, with up to three attempts. Null = skipped (a small gap in the recording, but it carries on). */
    private suspend fun downloadSegment(rec: Rec, url: String): ByteArray? {
        repeat(3) { attempt ->
            try {
                val call = limited.newCall(req(rec, url)); rec.call = call
                return withContext(Dispatchers.IO) {
                    call.execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        com.example.livetv.playback.BoundedBody.bytes(r.body, com.example.livetv.playback.BoundedBody.PIECE_MAX)
                    }
                }
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) return null
                delay(400L * (attempt + 1))
            }
        }
        return null
    }

    /** Highest-bandwidth variant of a master playlist. */
    private fun bestVariant(masterUrl: String, masterText: String): String? {
        val base = masterUrl.toHttpUrl()
        val lines = masterText.lineSequence().map { it.trim() }.toList()
        var best: String? = null
        var bestBw = -1L
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val next = lines.getOrNull(i + 1)?.takeIf { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            if (bw > bestBw) { bestBw = bw; best = base.resolve(next)?.toString() }
        }
        return best
    }

    // ---------------------------------------------------------------- raw TS

    private suspend fun captureRaw(rec: Rec, file: File): String? {
        val min = RecordingStorage.minFreeBytes(this)
        var lastData = System.currentTimeMillis()
        var lastDisk = 0L
        FileOutputStream(file).use { out ->
            val buf = ByteArray(64 * 1024)
            while (currentCoroutineContext().isActive) {
                try {
                    val call = http.newCall(req(rec, rec.source)); rec.call = call
                    withContext(Dispatchers.IO) {
                        call.execute().use { resp ->
                            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                            val input = resp.body?.byteStream() ?: throw IOException("empty response")
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                try { out.write(buf, 0, n) } catch (e: IOException) { throw DiskError(e.message ?: "write error") }
                                val now = System.currentTimeMillis()
                                lastData = now
                                if (now - lastDisk > 10_000) {
                                    lastDisk = now
                                    if (RecordingStorage.freeBytes(file) < min / 2) throw DiskError("the drive is nearly full")
                                }
                            }
                        }
                    }
                } catch (e: DiskError) { throw e }
                catch (e: IOException) { /* connection dropped: reconnect below */ }
                if (!currentCoroutineContext().isActive) break
                if (System.currentTimeMillis() - lastData > rec.giveUpMs) return "The stream stopped responding"
                delay(2000)
            }
            runCatching { out.fd.sync() }
        }
        return null
    }

    // ---------------------------------------------------------------- keep awake

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SlothTV:recording").apply { acquire(25 * 60 * 60 * 1000L) }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SlothTV:recording")?.apply { acquire() }
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }; wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }; wifiLock = null
    }

    // ---------------------------------------------------------------- notifications

    private fun channelId(): String {
        val id = "recording"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(id, "Recording", NotificationManager.IMPORTANCE_LOW))
        }
        return id
    }

    private fun build(text: String): Notification = Notification.Builder(this).let { b ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setChannelId(channelId())
        b.setContentTitle("Recording").setContentText(text).setSmallIcon(R.drawable.app_banner).setOngoing(true).build()
    }

    private fun startForegroundNotice(title: String) {
        val n = build(title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
    }

    private fun updateNotice() {
        val titles = recs.values.map { it.title }
        val text = when (titles.size) { 0 -> return; 1 -> titles[0]; else -> "${titles.size} channels: " + titles.joinToString(", ") }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(text))
    }

    private fun postProblem(title: String, problem: String) {
        val n = Notification.Builder(this).let { b ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setChannelId(channelId())
            b.setContentTitle("Recording problem: $title").setContentText(problem)
                .setSmallIcon(R.drawable.app_banner).setAutoCancel(true).build()
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1 + (title.hashCode() and 0xFF), n)
        // Android TV does not pop up notifications, so say it on screen too.
        val app = applicationContext
        main.post { android.widget.Toast.makeText(app, "Recording problem: $title. $problem", android.widget.Toast.LENGTH_LONG).show() }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    override fun onDestroy() {
        // Anything still running when the system ends the service is marked finished, not left RUNNING forever.
        val pendingRecs = recs.values.toList()
        recs.values.forEach { stopRec(it) }
        scope.cancel()
        if (pendingRecs.isNotEmpty()) runBlocking {
            runCatching {
                val dao = AppDatabase.get(this@RecordingService).recordingDao()
                for (r in pendingRecs) if (r.id >= 0)
                    dao.finish(r.id, if ((r.file?.length() ?: 0) >= MIN_USEFUL_BYTES) RecordingEntity.COMPLETED else RecordingEntity.FAILED,
                        System.currentTimeMillis())
            }
        }
        active = false
        running.clear()
        inUse.clear()
        listed.clear()
        changed()
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.example.livetv.action.STOP_RECORDING"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CHANNEL = "extra_channel"
        const val EXTRA_USER_AGENT = "extra_user_agent"
        const val EXTRA_KEY = "extra_key"
        const val EXTRA_SCHEDULE = "extra_schedule"
        private const val NOTIF_ID = 42
        private const val DEFAULT_UA = "VLC/3.0.20 LibVLC/3.0.20"
        private const val GIVE_UP_MS = 5 * 60 * 1000L
        private const val BACKUP_AFTER_MS = 45_000L
        private const val MIN_USEFUL_BYTES = 256 * 1024L

        /** True while any recording is running (manual or scheduled): drives "Stop recording" in the menus. */
        @Volatile var active = false

        /** A recording under way: its own [key], the channel [url], and the schedule it belongs to (or -1). */
        class Live(val key: String, val url: String, val scheduleId: Long, val started: Long)

        private val running = ConcurrentHashMap<String, Live>()
        private val sequence = java.util.concurrent.atomic.AtomicLong()
        fun isRecording(url: String?) = url != null && running.values.any { it.url == url }
        fun liveNow(): List<Live> = running.values.toList()

        /** Told (on the main thread) whenever a recording starts or ends, so screens can move their red dot. */
        @Volatile var onChange: (() -> Unit)? = null
        private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        private fun changed() { main.post { onChange?.invoke(); listeners.forEach { it() } } }

        /** Recording -> the stream it is capturing right now (itself, or a backup). */
        private val inUse = ConcurrentHashMap<String, String>()
        private val listed = ConcurrentHashMap<String, String>()          // recording file -> its recording
        /** Told, on the main thread, whenever recordings start, move or stop. */
        val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        /** The streams recordings are capturing, one per connection in use. */
        fun sources(except: String? = null): List<String> = inUse.filterKeys { it != except }.values.toList()

        /** Stops the recording that is writing [filePath], leaving any others running. */
        fun stopFile(context: Context, filePath: String) { listed[filePath]?.let { stopOne(context, it) } }

        /**
         * Starts recording [streamUrl]. A scheduled show ([scheduleId]) records alongside whatever else the channel
         * is recording; asking again for the same show, or "record this channel" while it already is, does nothing.
         */
        fun start(
            context: Context, streamUrl: String, title: String, channel: String, userAgent: String? = null,
            scheduleId: Long = -1
        ) {
            if (running.values.any { it.url == streamUrl && (scheduleId < 0 || it.scheduleId == scheduleId) }) return
            val key = "${sequence.incrementAndGet()}|$streamUrl"
            running[key] = Live(key, streamUrl, scheduleId, System.currentTimeMillis())
            val i = Intent(context, RecordingService::class.java).apply {
                putExtra(EXTRA_KEY, key); putExtra(EXTRA_SCHEDULE, scheduleId)
                putExtra(EXTRA_URL, streamUrl); putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_CHANNEL, channel); putExtra(EXTRA_USER_AGENT, userAgent)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, i)
            changed()
        }

        /** Stops everything one channel is recording, or all recordings when [streamUrl] is null. */
        fun stop(context: Context, streamUrl: String? = null) {
            if (streamUrl == null) { running.clear(); inUse.clear() }
            else running.values.filter { it.url == streamUrl }.forEach { running.remove(it.key); inUse.remove(it.key) }
            changed()
            context.startService(Intent(context, RecordingService::class.java).apply {
                action = ACTION_STOP
                streamUrl?.let { putExtra(EXTRA_URL, it) }
            })
        }

        /** Stops the one recording [key]. */
        fun stopOne(context: Context, key: String) {
            if (running.remove(key) == null) return
            inUse.remove(key)
            changed()
            context.startService(Intent(context, RecordingService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_KEY, key)
            })
        }

        /** Stops the recording belonging to one schedule, if it is under way. */
        fun stopSchedule(context: Context, scheduleId: Long) {
            running.values.filter { it.scheduleId == scheduleId }.forEach { stopOne(context, it.key) }
        }
    }
}
