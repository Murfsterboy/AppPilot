package com.batterysleuth

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.Calendar
import kotlin.math.roundToInt

/** Notifications: unusual drain, heat, charge limit and the morning report. */
object Alerts {
    const val CH_MONITOR = "monitor"
    private const val CH_ALERTS = "alerts"
    private const val CH_REPORT = "report"
    private const val CH_CHARGE = "charge"
    private const val CH_CHARGE_QUIET = "charge_quiet"

    private const val ID_DRAIN = 10
    private const val ID_HEAT = 11
    const val ID_CHARGE = 12
    private const val ID_REPORT = 13
    private const val ID_SMART = 14

    private const val ALERT_GAP = 2 * HOUR

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        fun ch(id: String, name: String, importance: Int, desc: String) =
            NotificationChannel(id, name, importance).apply { description = desc; setShowBadge(false) }
        nm.createNotificationChannels(listOf(
            ch(CH_MONITOR, "Battery monitor", NotificationManager.IMPORTANCE_MIN,
                "Shows that Battery Sleuth is watching, and today's biggest drain"),
            ch(CH_ALERTS, "Drain and heat alerts", NotificationManager.IMPORTANCE_HIGH,
                "Unusually fast battery drain, or a hot battery"),
            ch(CH_REPORT, "Morning report", NotificationManager.IMPORTANCE_DEFAULT,
                "How your battery did overnight"),
            ch(CH_CHARGE, "Charge limit: unplug now", NotificationManager.IMPORTANCE_HIGH,
                "When your phone reaches the charge limit and needs unplugging by hand"),
            ch(CH_CHARGE_QUIET, "Charge limit: charger switched", NotificationManager.IMPORTANCE_LOW,
                "When Home Assistant switched the charger off or on for you"),
        ))
    }

    private fun post(ctx: Context, id: Int, channel: String, title: String, text: String,
                     open: Intent? = null, action: Notification.Action? = null) {
        val tap = PendingIntent.getActivity(ctx, id, open ?: Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setAutoCancel(true)
        if (action != null) b.addAction(action)
        try {
            ctx.getSystemService(NotificationManager::class.java)?.notify(id, b.build())
        } catch (_: SecurityException) {
            // Notifications not allowed.
        }
    }

    private fun appIntent(ctx: Context, pkg: String) =
        Intent(ctx, AppActivity::class.java).putExtra(AppActivity.EXTRA_PKG, pkg)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("alerts", Context.MODE_PRIVATE)

    private fun allowed(ctx: Context, key: String, now: Long): Boolean {
        val p = prefs(ctx)
        if (now - p.getLong(key, 0L) < ALERT_GAP) return false
        p.edit().putLong(key, now).apply()
        return true
    }

    private fun rate(pct: Double, ms: Long) = pct / (ms.toDouble() / HOUR)

    // ---- charge limit ----

    fun charge(ctx: Context, title: String, text: String, loud: Boolean, offerFull: Boolean) {
        val action = if (!offerFull) null else Notification.Action.Builder(null, "Charge to 100% this time",
            PendingIntent.getForegroundService(ctx, 2,
                Intent(ctx, MonitorService::class.java).setAction(MonitorService.ACTION_CHARGE_FULL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        post(ctx, ID_CHARGE, if (loud) CH_CHARGE else CH_CHARGE_QUIET, title, text, action = action)
    }

    fun smart(ctx: Context, title: String, text: String, loud: Boolean, offerChargeNow: Boolean) {
        val action = if (!offerChargeNow) null else Notification.Action.Builder(null, "Charge now",
            PendingIntent.getForegroundService(ctx, 3,
                Intent(ctx, MonitorService::class.java).setAction(MonitorService.ACTION_CHARGE_NOW),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        post(ctx, ID_SMART, if (loud) CH_CHARGE else CH_CHARGE_QUIET, title, text, action = action)
    }

    fun cancelCharge(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(ID_CHARGE)
    }

    // ---- heat ----

    /** [tempTenths] is the battery temperature in tenths of a degree, as Android reports it. */
    fun checkHeat(ctx: Context, tempTenths: Int, plugged: Boolean, now: Long, tracker: ForegroundTracker) {
        if (tempTenths == Int.MIN_VALUE || tempTenths < HOT_TENTHS) return
        if (!Settings(ctx).heatAlerts || !allowed(ctx, "heat", now)) return
        val c = (tempTenths / 10.0).roundToInt()
        if (plugged) {
            post(ctx, ID_HEAT, CH_ALERTS, "Battery is hot while charging ($c°C)",
                "Heat wears a battery out fastest while it charges. Take the case off, stop " +
                    "gaming or streaming, or unplug for a while to let it cool.")
        } else {
            val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
            val app = if (interactive) tracker.current(now) else null
            val name = app?.let { Labels.name(ctx, it) }
            post(ctx, ID_HEAT, CH_ALERTS, "Battery is hot ($c°C)",
                (if (name != null) "$name is open. " else "") +
                    "Give the phone a break, and keep it out of the sun and off soft surfaces.",
                open = app?.let { appIntent(ctx, it) })
        }
    }

    // ---- unusual drain ----

    fun checkDrain(ctx: Context, now: Long) {
        if (!Settings(ctx).drainAlerts) return
        val db = Db.get(ctx)
        val window = db.drain(now - 45 * MINUTE, now)
        val ms = window.sumOf { it.ms }
        val pct = window.sumOf { it.pct }
        if (ms < 30 * MINUTE || pct < 3) return
        val r = rate(pct, ms)
        val offMs = window.filter { it.key == Keys.SCREEN_OFF }.sumOf { it.ms }

        val week = db.drain(now - 7 * DAY, now - 45 * MINUTE)
        if (offMs > ms * 0.8) {
            val off = week.firstOrNull { it.key == Keys.SCREEN_OFF }
            val usual = if (off != null && off.ms >= 5 * HOUR) rate(off.pct, off.ms) else 1.0
            if (r < maxOf(3.0, usual * 2.5) || !allowed(ctx, "drainOff", now)) return
            val busy = db.background(now - 45 * MINUTE, now).entries.sortedByDescending { it.value }
                .take(3).map { Labels.name(ctx, it.key) }
            post(ctx, ID_DRAIN, CH_ALERTS, "Draining fast while asleep: ${fmtRate(r)}",
                "Usually about ${fmtRate(usual)} with the screen off. " +
                    (if (busy.isNotEmpty()) "Busy in the background: ${busy.joinToString(", ")}."
                    else "No app was running a visible background task, so it may be a weak signal or a sync."))
        } else if (offMs < ms * 0.2) {
            val on = week.filter { it.key != Keys.SCREEN_OFF && it.key != Keys.UNKNOWN }
            val onMs = on.sumOf { it.ms }
            val usual = if (onMs >= 3 * HOUR) rate(on.sumOf { it.pct }, onMs) else 15.0
            if (r < maxOf(20.0, usual * 1.8) || !allowed(ctx, "drainOn", now)) return
            val top = window.filter { !it.key.startsWith("#") }.maxByOrNull { it.ms }
            post(ctx, ID_DRAIN, CH_ALERTS, "Draining fast: ${fmtRate(r)}",
                "About ${(r / usual).roundToInt().coerceAtLeast(2)}× your usual ${fmtRate(usual)}. " +
                    (if (top != null) "${Labels.name(ctx, top.key)} has been open ${formatDuration(top.ms)}." else ""),
                open = top?.let { appIntent(ctx, it.key) })
        }
    }

    // ---- morning report ----

    fun scheduleMorningReport(ctx: Context) {
        val s = Settings(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, 10, Intent(ctx, ReportReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        if (!s.morningReport) return
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, s.reportHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + MINUTE) add(Calendar.DAY_OF_YEAR, 1)
        }
        am.setWindow(AlarmManager.RTC_WAKEUP, cal.timeInMillis, 15 * MINUTE, pi)
    }

    fun sendMorningReport(ctx: Context) {
        val now = System.currentTimeMillis()
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val p = prefs(ctx)
        if (p.getInt("reportDay", -1) == day) return
        p.edit().putInt("reportDay", day).apply()

        val db = Db.get(ctx)
        val since = now - 10 * HOUR
        val levels = db.levels(since)
        var chargingMs = 0L
        var fullMs = 0L
        for (i in levels.indices) {
            val pt = levels[i]
            val d = (if (i + 1 < levels.size) levels[i + 1].t else now) - pt.t
            if (pt.charging) {
                chargingMs += d
                if (pt.level >= 100) fullMs += d
            }
        }
        val off = db.drain(since, now).firstOrNull { it.key == Keys.SCREEN_OFF }

        val title: String
        val text = StringBuilder()
        if (chargingMs >= 3 * HOUR) {
            title = "Charged overnight"
            if (fullMs >= HOUR) {
                text.append("It sat at 100% for ${formatDuration(fullMs)}, which wears the battery. ")
                if (!Settings(ctx).limitOn) text.append("The charge limit in Settings can stop at 80% instead. ")
            } else {
                text.append("It didn't sit at 100% for long. Nice. ")
            }
        } else if (off != null && off.ms >= 3 * HOUR) {
            val r = rate(off.pct, off.ms)
            title = "Overnight: ${formatPct(off.pct)} used in ${formatDuration(off.ms)} asleep"
            text.append("That's ${fmtRate(r)}: ")
            text.append(when {
                r <= 1.0 -> "healthy. "
                r <= 2.0 -> "a little high. "
                else -> "high; something kept your phone awake. "
            })
            val busy = db.background(since, now).entries.filter { it.value >= 30 * MINUTE }
                .sortedByDescending { it.value }.take(3)
            if (busy.isNotEmpty()) text.append("Busy in the background: " +
                busy.joinToString(", ") { "${Labels.name(ctx, it.key)} (${formatDuration(it.value)})" } + ". ")
        } else {
            return
        }
        val top = db.drain(now - DAY, now).filter { !it.key.startsWith("#") }.maxByOrNull { it.pct }
        if (top != null && top.pct >= 2) {
            text.append("Biggest drain in the last 24 hours: ${Labels.name(ctx, top.key)} (${formatPct(top.pct)}).")
        }
        post(ctx, ID_REPORT, CH_REPORT, title, text.toString().trim())
    }

    private const val HOT_TENTHS = 410
}

fun fmtRate(r: Double) = if (r >= 10) "${r.roundToInt()}% an hour" else "%.1f%% an hour".format(r)

class ReportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                Alerts.sendMorningReport(context)
            } finally {
                Alerts.scheduleMorningReport(context)
                pending.finish()
            }
        }.start()
    }
}
