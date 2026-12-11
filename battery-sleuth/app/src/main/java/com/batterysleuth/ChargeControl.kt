package com.batterysleuth

import android.content.Context
import android.content.SharedPreferences

/**
 * Charge limit: when the phone reaches the limit while charging, asks Home Assistant to
 * switch off the charger's smart plug (or, without Home Assistant, tells you to unplug).
 * Optionally switches it back on when the battery falls to a set level.
 * Also estimates battery capacity from each long-enough charge.
 */
object ChargeControl {

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("charge", Context.MODE_PRIVATE)

    /** Called on the monitor's worker thread for every battery update. */
    fun onBattery(ctx: Context, level: Int, plugged: Boolean, now: Long) {
        val s = Settings(ctx)
        val p = prefs(ctx)
        val active = p.getBoolean("active", false)
        if (plugged) {
            if (!active) {
                val counter = chargeCounter(ctx)
                p.edit().putBoolean("active", true)
                    .putInt("startLevel", level).putLong("startCounter", counter)
                    .putInt("lastLevel", level).putLong("lastCounter", counter)
                    .putBoolean("done", false).putBoolean("warned", false)
                    .apply()
            } else if (level != p.getInt("lastLevel", -1)) {
                p.edit().putInt("lastLevel", level).putLong("lastCounter", chargeCounter(ctx)).apply()
            }
            if (s.limitOn && level >= s.limit && !p.getBoolean("done", false) && !p.getBoolean("full", false)) {
                reachLimit(ctx, s, p, level, now)
            }
        } else {
            if (active) endSession(ctx, p, now)
            if (s.limitOn && s.resumeOn && s.haConfigured && p.getBoolean("weTurnedOff", false) &&
                level <= s.resumeLevel && now - p.getLong("offAt", 0L) < DAY &&
                now - p.getLong("lastResumeTry", 0L) > 5 * MINUTE) {
                p.edit().putLong("lastResumeTry", now).apply()
                if (HomeAssistant.turn(s, true) == null) {
                    p.edit().putBoolean("weTurnedOff", false).apply()
                    Alerts.charge(ctx, "Charger switched back on at $level%",
                        "Home Assistant switched the charger on. It'll switch off again at ${s.limit}%.",
                        loud = false, offerFull = false)
                }
            }
        }
    }

    private fun reachLimit(ctx: Context, s: Settings, p: SharedPreferences, level: Int, now: Long) {
        if (!s.haConfigured) {
            p.edit().putBoolean("done", true).apply()
            Alerts.charge(ctx, "Charged to $level%: unplug now",
                "Stopping at ${s.limit}% helps your battery last longer.", loud = true, offerFull = true)
            return
        }
        if (now - p.getLong("lastTry", 0L) < MINUTE) return
        p.edit().putLong("lastTry", now).apply()
        val err = HomeAssistant.turn(s, false)
        if (err == null) {
            p.edit().putBoolean("done", true).putBoolean("weTurnedOff", true).putLong("offAt", now).apply()
            Alerts.charge(ctx, "Charged to $level%: charger switched off",
                "Home Assistant switched off the smart plug.", loud = false, offerFull = true)
        } else if (!p.getBoolean("warned", false)) {
            // Keep retrying once a minute, but only warn once.
            p.edit().putBoolean("warned", true).apply()
            Alerts.charge(ctx, "Charged to $level%: unplug now",
                "Couldn't reach Home Assistant ($err). Still trying.", loud = true, offerFull = true)
        }
    }

    private fun endSession(ctx: Context, p: SharedPreferences, now: Long) {
        val startLevel = p.getInt("startLevel", -1)
        val startCounter = p.getLong("startCounter", 0L)
        val endLevel = p.getInt("lastLevel", -1)
        val endCounter = p.getLong("lastCounter", 0L)
        if (startCounter > 0 && endCounter > startCounter && endLevel - startLevel >= 30) {
            val mah = (endCounter - startCounter) / 1000.0 / ((endLevel - startLevel) / 100.0)
            if (mah in 1000.0..15000.0) Db.get(ctx).addHealth(now, mah.toInt())
        }
        p.edit().putBoolean("active", false).putBoolean("full", false).apply()
    }

    /** "Charge to 100% this time": skips the limit until the phone is next unplugged. */
    fun chargeToFull(ctx: Context) {
        val s = Settings(ctx)
        val p = prefs(ctx)
        p.edit().putBoolean("full", true).apply()
        Alerts.cancelCharge(ctx)
        if (s.haConfigured && p.getBoolean("weTurnedOff", false)) {
            if (HomeAssistant.turn(s, true) == null) p.edit().putBoolean("weTurnedOff", false).apply()
        }
    }
}
