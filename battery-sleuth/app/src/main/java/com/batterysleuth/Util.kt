package com.batterysleuth

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import kotlin.math.abs
import kotlin.math.roundToInt

const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR

fun levelOf(i: Intent): Int {
    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
    return if (level < 0 || scale <= 0) -1 else (level * 100f / scale).roundToInt()
}

fun hasUsageAccess(ctx: Context): Boolean {
    val ops = ctx.getSystemService(AppOpsManager::class.java) ?: return false
    val mode = if (Build.VERSION.SDK_INT >= 29) {
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    } else {
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    }
    return if (mode == AppOpsManager.MODE_DEFAULT) {
        ctx.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
    } else {
        mode == AppOpsManager.MODE_ALLOWED
    }
}

/** "2 h 05 m", "12 m", "40 s". */
fun formatDuration(ms: Long): String {
    val totalMin = ms / MINUTE
    return when {
        ms < MINUTE -> "${ms / 1000} s"
        totalMin < 60 -> "$totalMin m"
        else -> "%d h %02d m".format(totalMin / 60, totalMin % 60)
    }
}

fun formatPct(p: Double): String = when {
    p >= 10 -> "${p.roundToInt()}%"
    p >= 0.1 -> "%.1f%%".format(p)
    else -> "<0.1%"
}

/** Battery current in mA right now (positive = drawing from the battery), or null if unknown. */
fun currentDrawMa(ctx: Context): Int? {
    val bm = ctx.getSystemService(BatteryManager::class.java) ?: return null
    val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    if (raw == 0 || raw == Int.MIN_VALUE || raw == Int.MAX_VALUE) return null
    // Most phones report microamps; a few report milliamps. With the screen on a phone draws
    // well over 10 mA, so a small number must already be in mA.
    val ma = if (abs(raw) >= 10_000) abs(raw) / 1000 else abs(raw)
    return ma
}

/** Full battery capacity in mAh, estimated from the charge counter, or null if unknown. */
fun capacityMah(ctx: Context, level: Int): Int? {
    if (level <= 0) return null
    val bm = ctx.getSystemService(BatteryManager::class.java) ?: return null
    val uah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    if (uah <= 0 || uah == Int.MAX_VALUE) return null
    val mah = (uah / 1000.0) / (level / 100.0)
    return if (mah in 500.0..20000.0) mah.roundToInt() else null
}

object Labels {
    private val names = HashMap<String, String>()

    fun name(ctx: Context, key: String): String = when (key) {
        Keys.SCREEN_OFF -> "Screen off (phone asleep)"
        Keys.SCREEN_ON_OTHER -> "Screen on: lock screen, calls, other"
        Keys.UNKNOWN -> "Unknown (usage access was off)"
        else -> synchronized(names) {
            names.getOrPut(key) {
                try {
                    val pm = ctx.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(key, 0)).toString()
                } catch (_: Exception) {
                    key
                }
            }
        }
    }

    fun icon(ctx: Context, key: String): Drawable? =
        if (key.startsWith("#")) null
        else try { ctx.packageManager.getApplicationIcon(key) } catch (_: Exception) { null }
}

/** Battery charge counter in µAh, or 0 if the phone doesn't report it. */
fun chargeCounter(ctx: Context): Long {
    val v = ctx.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: return 0L
    return if (v <= 0 || v == Int.MAX_VALUE) 0L else v.toLong()
}

/** The battery's original (design) capacity in mAh, if the phone will say. */
fun designCapacityMah(ctx: Context): Int? = try {
    val cls = Class.forName("com.android.internal.os.PowerProfile")
    val profile = cls.getConstructor(Context::class.java).newInstance(ctx)
    val v = cls.getMethod("getBatteryCapacity").invoke(profile) as Double
    if (v in 1000.0..15000.0) v.roundToInt() else null
} catch (_: Throwable) {
    null
}
