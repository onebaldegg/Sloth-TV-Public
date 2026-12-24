package com.example.livetv.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Wrong PIN tries are limited: after 5 in a row, each further wrong try makes you wait longer (30 seconds, then
 * 1, 2, 4, 8 minutes, at most 15). A right PIN starts the count again. The count survives restarting the app.
 */
object PinGuard {
    private const val FREE_TRIES = 5
    private const val FIRST_WAIT_MS = 30_000L
    const val MAX_WAIT_MS = 15 * 60_000L

    /** How long to wait after [failures] wrong tries in a row. */
    fun waitAfter(failures: Int): Long =
        if (failures < FREE_TRIES) 0L else minOf(FIRST_WAIT_MS shl minOf(failures - FREE_TRIES, 10), MAX_WAIT_MS)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("pin_guard", Context.MODE_PRIVATE)

    private fun boot(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /**
     * What is left of a [wait] that began [startedAt] ms after start-up number [startedBoot]. Timed by how long the
     * device has been running, so changing its date does not shorten it. After a restart it is counted again from
     * the restart.
     */
    fun left(wait: Long, startedAt: Long, startedBoot: Int, now: Long, boot: Int): Long =
        (if (boot == startedBoot) wait - (now - startedAt) else wait - now).coerceIn(0L, wait.coerceAtLeast(0L))

    /** Milliseconds left before another try is allowed (0 when you may try). */
    fun remainingMs(ctx: Context): Long {
        val p = prefs(ctx)
        val wait = p.getLong("wait", 0L)
        if (wait <= 0L) return 0L
        val left = left(wait, p.getLong("at", 0L), p.getInt("boot", 0), SystemClock.elapsedRealtime(), boot(ctx))
        if (left == 0L) p.edit().remove("wait").apply()          // served: a later restart must not bring it back
        return left
    }

    /** Notes a wrong try; returns how long to wait before the next one. */
    fun failed(ctx: Context): Long {
        val count = prefs(ctx).getInt("fails", 0) + 1
        val wait = waitAfter(count)
        prefs(ctx).edit().putInt("fails", count).putLong("wait", wait)
            .putLong("at", SystemClock.elapsedRealtime()).putInt("boot", boot(ctx)).commit()
        return wait
    }

    fun reset(ctx: Context) { prefs(ctx).edit().clear().apply() }

    fun describe(ms: Long): String = if (ms >= 60_000L) "${(ms + 59_999L) / 60_000L} min" else "${(ms + 999L) / 1000L} s"
}
