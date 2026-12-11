package com.batterysleuth

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager

/** Special keys used alongside app package names. */
object Keys {
    const val SCREEN_OFF = "#off"
    const val SCREEN_ON_OTHER = "#other"
    const val UNKNOWN = "#unknown"
}

/**
 * Works out, for a stretch of time, how long each app was on screen, how long the screen
 * was off, and which apps were running in the background while the screen was off.
 * Uses Android's usage events (needs "usage access").
 */
object Attributor {

    // UsageEvents.Event types, as numbers so they compile on every API level.
    private const val RESUMED = 1          // ACTIVITY_RESUMED / MOVE_TO_FOREGROUND
    private const val PAUSED = 2           // ACTIVITY_PAUSED / MOVE_TO_BACKGROUND
    private const val SCREEN_ON = 15       // SCREEN_INTERACTIVE
    private const val SCREEN_OFF = 16      // SCREEN_NON_INTERACTIVE
    private const val FGS_START = 19       // FOREGROUND_SERVICE_START (Android 10+)
    private const val FGS_STOP = 20        // FOREGROUND_SERVICE_STOP
    private const val STOPPED = 23         // ACTIVITY_STOPPED (Android 10+)

    /** How far back to look to find out what was already running when the stretch began. */
    private const val LOOKBACK = 12 * 60 * 60 * 1000L

    class Result(
        /** Time per app on screen, plus [Keys.SCREEN_OFF] and [Keys.SCREEN_ON_OTHER]. */
        val time: Map<String, Long>,
        /** Time each app ran a background (foreground-service) task while the screen was off. */
        val backgroundWhileOff: Map<String, Long>
    )

    private class Ev(val t: Long, val type: Int, val pkg: String)

    fun analyse(ctx: Context, start: Long, end: Long): Result? {
        if (end <= start || !hasUsageAccess(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val events = try {
            usm.queryEvents(start - LOOKBACK, end)
        } catch (e: Exception) {
            return null
        } ?: return null

        val list = ArrayList<Ev>()
        val e = android.app.usage.UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                RESUMED, PAUSED, STOPPED, SCREEN_ON, SCREEN_OFF, FGS_START, FGS_STOP ->
                    list += Ev(e.timeStamp, e.eventType, e.packageName ?: "")
            }
        }

        // Screen state at the start of the lookback: the opposite of the first screen event
        // we see, or (if there are none) whatever it is right now.
        val firstScreen = list.firstOrNull { it.type == SCREEN_ON || it.type == SCREEN_OFF }
        var screenOn = when (firstScreen?.type) {
            SCREEN_OFF -> true
            SCREEN_ON -> false
            else -> ctx.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        }
        var fg: String? = null
        val running = HashSet<String>()
        val self = ctx.packageName

        val time = HashMap<String, Long>()
        val bg = HashMap<String, Long>()

        fun account(a: Long, b: Long) {
            val d = minOf(b, end) - maxOf(a, start)
            if (d <= 0) return
            if (screenOn) {
                val key = fg ?: Keys.SCREEN_ON_OTHER
                time[key] = (time[key] ?: 0L) + d
            } else {
                time[Keys.SCREEN_OFF] = (time[Keys.SCREEN_OFF] ?: 0L) + d
                for (p in running) bg[p] = (bg[p] ?: 0L) + d
            }
        }

        var prev = start - LOOKBACK
        for (ev in list) {
            account(prev, ev.t)
            prev = ev.t
            when (ev.type) {
                RESUMED -> fg = ev.pkg
                PAUSED, STOPPED -> if (fg == ev.pkg) fg = null
                SCREEN_ON -> screenOn = true
                SCREEN_OFF -> screenOn = false
                FGS_START -> if (ev.pkg != self) running += ev.pkg
                FGS_STOP -> running -= ev.pkg
            }
        }
        account(prev, end)
        return Result(time, bg)
    }

    /** Splits a battery drop of [dropPct] between apps in proportion to their time. */
    fun split(result: Result?, start: Long, end: Long, dropPct: Double): List<Usage> {
        val time = result?.time?.filterValues { it > 0 }
        val total = time?.values?.sum() ?: 0L
        if (time == null || total <= 0) return listOf(Usage(Keys.UNKNOWN, end - start, dropPct))
        return time.map { (k, ms) -> Usage(k, ms, dropPct * ms / total) }
    }
}
