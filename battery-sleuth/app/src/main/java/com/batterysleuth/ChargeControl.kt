package com.batterysleuth

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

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
                // Overnight with an alarm set? Then wait and charge just in time.
                if (!p.getBoolean("full", false) && !SmartCharge.isWaiting(ctx) &&
                    now >= p.getLong("skipPlanUntil", 0L) && SmartCharge.maybeDefer(ctx, level, now)) return
            } else if (level != p.getInt("lastLevel", -1)) {
                p.edit().putInt("lastLevel", level).putLong("lastCounter", chargeCounter(ctx)).apply()
            }
            if (s.limitOn && level >= s.limit && !p.getBoolean("done", false) && !p.getBoolean("full", false)) {
                reachLimit(ctx, s, p, level, now)
            }
        } else {
            if (active) endSession(ctx, p, now)
            if (SmartCharge.isWaiting(ctx)) {
                // Waiting to charge just in time for the alarm: only step in if the battery gets low.
                SmartCharge.checkFailsafe(ctx, level, now)
                return
            }
            if (s.limitOn && s.resumeOn && s.haConfigured && level <= s.resumeLevel) resume(ctx, s, p, level, now)
        }
    }

    /**
     * Battery is low and the phone isn't charging: switch the plug on if we switched it off in
     * the last 24 hours, or (with "whenever I'm home") if we're on Wi-Fi and Home Assistant
     * answers, so the charger is ready when the phone goes on it.
     */
    private fun resume(ctx: Context, s: Settings, p: SharedPreferences, level: Int, now: Long) {
        val ourOff = p.getBoolean("weTurnedOff", false) && now - p.getLong("offAt", 0L) < DAY
        val gap = if (ourOff) 5 * MINUTE else 10 * MINUTE
        if (now - p.getLong("lastResumeTry", 0L) < gap) return
        if (!ourOff && !(s.resumeAtHome && onWifi(ctx))) return
        p.edit().putLong("lastResumeTry", now).apply()

        val state = HomeAssistant.state(s) ?: return   // not reachable: not home, or HA is down
        if (state == "on") {
            p.edit().putBoolean("weTurnedOff", false).apply()
            return
        }
        if (HomeAssistant.turn(s, true) == null) {
            p.edit().putBoolean("weTurnedOff", false).putLong("skipPlanUntil", now + 30 * MINUTE).apply()
            if (ourOff) {
                Alerts.charge(ctx, "Charger switched back on at $level%",
                    "Home Assistant switched the charger on. It'll switch off again at ${s.limit}%.",
                    loud = false, offerFull = false)
            } else {
                Alerts.charge(ctx, "Battery at $level%: charger switched on",
                    "Put your phone on the charger. It'll switch off again at ${s.limit}%.",
                    loud = false, offerFull = false)
            }
        }
    }

    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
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
            if (mah in 1000.0..15000.0) Db.get(ctx).addHealth(now, kotlin.math.round(mah).toInt())
        }
        p.edit().putBoolean("active", false).putBoolean("full", false).apply()
    }

    /** "Charge to 100% this time": skips the limit until the phone is next unplugged. */
    fun chargeToFull(ctx: Context) {
        val s = Settings(ctx)
        val p = prefs(ctx)
        p.edit().putBoolean("full", true).putLong("skipPlanUntil", System.currentTimeMillis() + 30 * MINUTE).apply()
        Alerts.cancelCharge(ctx)
        if (s.haConfigured && p.getBoolean("weTurnedOff", false)) {
            if (HomeAssistant.turn(s, true) == null) p.edit().putBoolean("weTurnedOff", false).apply()
        }
    }
}
