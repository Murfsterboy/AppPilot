package com.batterysleuth

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager

/** Special keys used alongside app package names. */
object Keys {
    const val SCREEN_OFF = "#off"
    const val SCREEN_ON_OTHER = "#other"
    const val UNKNOWN = "#unknown"
}

/** A stretch of time with one thing on screen (an app, or one of the [Keys]). */
class Segment(val start: Long, val end: Long, val key: String)

class Timeline(
    val segments: List<Segment>,
    /** Time each app ran a background (foreground-service) task while the screen was off. */
    val backgroundWhileOff: Map<String, Long>
) {
    /** Total time per key. */
    val time: Map<String, Long> by lazy {
        val m = HashMap<String, Long>()
        for (s in segments) m[s.key] = (m[s.key] ?: 0L) + (s.end - s.start)
        m
    }

    fun at(t: Long): Segment? {
        var lo = 0
        var hi = segments.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val s = segments[mid]
            when {
                t < s.start -> hi = mid - 1
                t >= s.end -> lo = mid + 1
                else -> return s
            }
        }
        return null
    }
}

// UsageEvents.Event types, as numbers so they compile on every API level.
internal const val EV_RESUMED = 1          // ACTIVITY_RESUMED / MOVE_TO_FOREGROUND
internal const val EV_PAUSED = 2           // ACTIVITY_PAUSED / MOVE_TO_BACKGROUND
internal const val EV_SCREEN_ON = 15       // SCREEN_INTERACTIVE
internal const val EV_SCREEN_OFF = 16      // SCREEN_NON_INTERACTIVE
internal const val EV_FGS_START = 19       // FOREGROUND_SERVICE_START (Android 10+)
internal const val EV_FGS_STOP = 20        // FOREGROUND_SERVICE_STOP
internal const val EV_STOPPED = 23         // ACTIVITY_STOPPED (Android 10+)

/**
 * Works out, for a stretch of time, what was on screen when, when the screen was off, and
 * which apps ran in the background while it was off. Uses Android's usage events (needs
 * "usage access").
 */
object Attributor {

    /** How far back to look to find out what was already running when the stretch began. */
    private const val LOOKBACK = 12 * HOUR

    private class Ev(val t: Long, val type: Int, val pkg: String)

    fun timeline(ctx: Context, start: Long, end: Long): Timeline? {
        if (end <= start || !hasUsageAccess(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val events = try {
            usm.queryEvents(start - LOOKBACK, end)
        } catch (e: Exception) {
            null
        } ?: return null

        val list = ArrayList<Ev>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                EV_RESUMED, EV_PAUSED, EV_STOPPED, EV_SCREEN_ON, EV_SCREEN_OFF, EV_FGS_START, EV_FGS_STOP ->
                    list += Ev(e.timeStamp, e.eventType, e.packageName ?: "")
            }
        }

        // Screen state at the start of the lookback: the opposite of the first screen event
        // we see, or (if there are none) whatever it is right now.
        val firstScreen = list.firstOrNull { it.type == EV_SCREEN_ON || it.type == EV_SCREEN_OFF }
        var screenOn = when (firstScreen?.type) {
            EV_SCREEN_OFF -> true
            EV_SCREEN_ON -> false
            else -> ctx.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        }
        var fg: String? = null
        val running = HashSet<String>()
        val self = ctx.packageName

        val segments = ArrayList<Segment>()
        val bg = HashMap<String, Long>()

        fun account(a: Long, b: Long) {
            val from = maxOf(a, start)
            val to = minOf(b, end)
            if (to <= from) return
            val key = if (screenOn) fg ?: Keys.SCREEN_ON_OTHER else Keys.SCREEN_OFF
            val last = segments.lastOrNull()
            if (last != null && last.key == key && last.end == from) {
                segments[segments.size - 1] = Segment(last.start, to, key)
            } else {
                segments += Segment(from, to, key)
            }
            if (!screenOn) for (p in running) bg[p] = (bg[p] ?: 0L) + (to - from)
        }

        var prev = start - LOOKBACK
        for (ev in list) {
            account(prev, ev.t)
            prev = maxOf(prev, ev.t)
            when (ev.type) {
                EV_RESUMED -> fg = ev.pkg
                EV_PAUSED, EV_STOPPED -> if (fg == ev.pkg) fg = null
                EV_SCREEN_ON -> screenOn = true
                EV_SCREEN_OFF -> screenOn = false
                EV_FGS_START -> if (ev.pkg != self) running += ev.pkg
                EV_FGS_STOP -> running -= ev.pkg
            }
        }
        account(prev, end)
        return Timeline(segments, bg)
    }

    /** Splits a battery drop of [dropPct] between keys in proportion to their time. */
    fun split(timeline: Timeline?, start: Long, end: Long, dropPct: Double): List<Usage> {
        val time = timeline?.time?.filterValues { it > 0 }
        val total = time?.values?.sum() ?: 0L
        if (time == null || total <= 0) return listOf(Usage(Keys.UNKNOWN, end - start, dropPct))
        return time.map { (k, ms) -> Usage(k, ms, dropPct * ms / total) }
    }
}

/**
 * Keeps track of the app on screen by reading only the usage events since the last call,
 * so calling it every 30 seconds is cheap. Not thread-safe: use from one thread.
 */
class ForegroundTracker(private val ctx: Context) {
    private var last = 0L
    private var fg: String? = null

    fun current(now: Long = System.currentTimeMillis()): String? {
        if (!hasUsageAccess(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val fresh = last == 0L || now - last > 6 * HOUR
        if (fresh) fg = null
        val from = if (fresh) now - 6 * HOUR else last
        val events = try { usm.queryEvents(from, now) } catch (e: Exception) { null } ?: return fg
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                EV_RESUMED -> fg = e.packageName
                EV_PAUSED, EV_STOPPED -> if (fg == e.packageName) fg = null
            }
        }
        last = now
        return fg
    }
}
