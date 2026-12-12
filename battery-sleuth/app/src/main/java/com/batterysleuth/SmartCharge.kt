package com.batterysleuth

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Overnight charging timed to your alarm: when you plug in at night, keep the smart plug off
 * and switch it on just in time to reach the charge limit about 30 minutes before your next
 * alarm. Less time spent full and warm overnight is kinder to the battery.
 */
object SmartCharge {
    private const val BUFFER = 30 * MINUTE          // be ready this long before the alarm
    private const val MIN_DELAY = 20 * MINUTE       // not worth waiting for less than this
    private const val MAX_AHEAD = 14 * HOUR         // ignore alarms further away than this
    private const val RETRY = 5 * MINUTE
    private const val MAX_ATTEMPTS = 4
    private const val FAILSAFE_LEVEL = 10

    class Plan(val alarm: Long, val readyBy: Long, val start: Long, val ratePerMin: Double)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("charge", Context.MODE_PRIVATE)

    fun isWaiting(ctx: Context) = prefs(ctx).getBoolean("smartWaiting", false)
    fun startAt(ctx: Context) = prefs(ctx).getLong("smartStart", 0L)
    fun alarmAt(ctx: Context) = prefs(ctx).getLong("smartAlarm", 0L)

    fun nextAlarm(ctx: Context): Long? =
        ctx.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime

    private fun inWindow(s: Settings, now: Long): Boolean {
        val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return hour >= s.smartFromHour || hour < 4
    }

    /** Typical charging speed in % per minute below 80%, from the last two weeks; 1.0 until known. */
    fun chargeRate(ctx: Context, now: Long): Double {
        val levels = Db.get(ctx).levels(now - 14 * DAY)
        val rates = ArrayList<Double>()
        for (i in 1 until levels.size) {
            val a = levels[i - 1]
            val b = levels[i]
            val dt = b.t - a.t
            if (a.charging && b.charging && b.level > a.level && b.level <= 80 && dt in 30_000L..30 * MINUTE) {
                rates += (b.level - a.level) / (dt.toDouble() / MINUTE)
            }
        }
        if (rates.size < 5) return 1.0
        rates.sort()
        return rates[rates.size / 2].coerceIn(0.3, 3.0)
    }

    fun plan(ctx: Context, level: Int, now: Long): Plan? {
        val s = Settings(ctx)
        if (!(s.smartOvernight && s.limitOn && s.haConfigured) || level >= s.limit) return null
        if (!inWindow(s, now)) return null
        val alarm = nextAlarm(ctx) ?: return null
        if (alarm <= now || alarm - now > MAX_AHEAD) return null
        val rate = chargeRate(ctx, now)
        // Allow 15% extra plus 10 minutes, as charging slows near the top and phones vary.
        val need = ((s.limit - level) / rate * 1.15 * MINUTE).toLong() + 10 * MINUTE
        val readyBy = alarm - BUFFER
        val start = readyBy - need
        if (start - now < MIN_DELAY) return null
        return Plan(alarm, readyBy, start, rate)
    }

    /** Called when the phone is plugged in. Returns true if charging was put off until later. */
    fun maybeDefer(ctx: Context, level: Int, now: Long): Boolean {
        val plan = plan(ctx, level, now) ?: return false
        val s = Settings(ctx)
        if (HomeAssistant.turn(s, false) != null) return false   // can't reach HA: just charge now
        prefs(ctx).edit()
            .putBoolean("smartWaiting", true)
            .putLong("smartStart", plan.start)
            .putLong("smartAlarm", plan.alarm)
            .putInt("smartAttempts", 0)
            .apply()
        schedule(ctx, plan.start)
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        Alerts.smart(ctx, "Charging will start at ${fmt.format(Date(plan.start))}",
            "So it reaches ${s.limit}% by ${fmt.format(Date(plan.readyBy))}, half an hour before your " +
                "${fmt.format(Date(plan.alarm))} alarm. Less time full and warm overnight is better for the battery.",
            loud = false, offerChargeNow = true)
        return true
    }

    /** Start charging now: the planned time came, "Charge now" was tapped, or the battery got low. */
    fun start(ctx: Context, now: Long, reason: String) {
        if (!isWaiting(ctx)) return
        val s = Settings(ctx)
        val p = prefs(ctx)
        val err = HomeAssistant.turn(s, true)
        if (err == null) {
            p.edit().putBoolean("smartWaiting", false)
                .putLong("skipPlanUntil", now + 30 * MINUTE)
                .putBoolean("weTurnedOff", false)
                .apply()
            cancelSchedule(ctx)
            val alarm = p.getLong("smartAlarm", 0L)
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            Alerts.smart(ctx, "Charging started",
                when (reason) {
                    "low" -> "The battery got low while waiting, so charging started early."
                    "now" -> "Charging now, as you asked. It'll stop at ${s.limit}%."
                    else -> "It'll reach ${s.limit}% in time for your ${fmt.format(Date(alarm))} alarm."
                }, loud = false, offerChargeNow = false)
        } else {
            val attempts = p.getInt("smartAttempts", 0) + 1
            p.edit().putInt("smartAttempts", attempts).apply()
            if (attempts < MAX_ATTEMPTS) {
                schedule(ctx, now + RETRY)
            } else {
                p.edit().putBoolean("smartWaiting", false).apply()
                Alerts.smart(ctx, "Couldn't switch the charger on",
                    "Home Assistant didn't respond ($err). Switch the plug on yourself, or use another " +
                        "charger, if you need your phone charged.", loud = true, offerChargeNow = false)
            }
        }
    }

    /** Low-battery safety net while waiting. */
    fun checkFailsafe(ctx: Context, level: Int, now: Long) {
        if (isWaiting(ctx) && level <= FAILSAFE_LEVEL) start(ctx, now, "low")
    }

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(ctx, 20,
        Intent(ctx, SmartChargeReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(ctx: Context, at: Long) {
        // Allowed to fire while the phone is dozing overnight; may run a few minutes late,
        // which the 30-minute buffer covers.
        ctx.getSystemService(AlarmManager::class.java)
            ?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
    }

    private fun cancelSchedule(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx))
    }

    /** One line for Settings: the next alarm and the learned charging speed. */
    fun describe(ctx: Context, now: Long): String {
        val alarm = nextAlarm(ctx)
        val rate = chargeRate(ctx, now)
        val speed = "Your phone charges at about ${if (rate >= 1) "%.1f".format(rate) else "%.2f".format(rate)}% a minute " +
            "(${(100 / rate / 60 * 10).roundToInt() / 10.0} hours for a full charge)."
        val next = if (alarm == null) "No alarm is set in your Clock app, so it will charge straight away."
        else "Next alarm: " + SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(alarm)) + "."
        return "$next $speed"
    }
}

class SmartChargeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                SmartCharge.start(context, System.currentTimeMillis(), "time")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
