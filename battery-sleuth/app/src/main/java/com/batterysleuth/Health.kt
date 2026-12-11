package com.batterysleuth

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlin.math.roundToInt

enum class Light { GREEN, AMBER, RED, NONE }

fun worst(lights: List<Light>): Light = when {
    Light.RED in lights -> Light.RED
    Light.AMBER in lights -> Light.AMBER
    Light.GREEN in lights -> Light.GREEN
    else -> Light.NONE
}

class Factor(val title: String, val value: String, val light: Light, val note: String? = null)

class HealthReport(
    val condition: Light,
    val conditionTitle: String,
    val conditionDetail: String,
    val habits: Light,
    val habitsTitle: String,
    val habitsDetail: String,
    val factors: List<Factor>,
    /** Steps to improve, most important first, each with how urgent it is. */
    val tips: List<Pair<Light, String>>
)

/**
 * Battery health as two traffic lights:
 *  - condition: estimated capacity compared with the original,
 *  - habits: time kept at 100% on the charger, time above 40°C, and how often it runs very low,
 * plus steps to improve whatever isn't green.
 */
object Health {
    private const val WINDOW = 14 * DAY
    private const val MAX_SEGMENT = 12 * HOUR

    private fun mah(v: Int) = "%,d".format(v)

    fun designMah(ctx: Context): Int? = Settings(ctx).designMah.takeIf { it > 0 } ?: designCapacityMah(ctx)

    private fun cycleCount(ctx: Context): Int? {
        if (Build.VERSION.SDK_INT < 34) return null
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val c = i.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)
        return if (c > 0) c else null
    }

    fun report(ctx: Context, now: Long = System.currentTimeMillis()): HealthReport {
        val db = Db.get(ctx)
        val s = Settings(ctx)
        val factors = ArrayList<Factor>()
        val tips = ArrayList<Pair<Light, String>>()

        // ---- condition ----
        val estimates = db.health()
        val est = estimates.takeLast(5).map { it.second }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        val design = designMah(ctx)
        val condition: Light
        val conditionTitle: String
        val conditionDetail: String
        if (est != null && design != null) {
            val pct = (est * 100.0 / design).roundToInt().coerceAtMost(100)
            condition = when {
                pct >= 85 -> Light.GREEN
                pct >= 75 -> Light.AMBER
                else -> Light.RED
            }
            conditionTitle = when (condition) {
                Light.GREEN -> "Good"
                Light.AMBER -> "Fair"
                else -> "Worn"
            }
            conditionDetail = "Holds about $pct% of its original charge (${mah(est)} of ${mah(design)} mAh). " +
                "Based on ${estimates.size} charge${if (estimates.size == 1) "" else "s"}" +
                (if (estimates.size < 3) ", so treat it as rough for now." else ".")
            factors += Factor("Capacity", "$pct% of original", condition)
            when (condition) {
                Light.RED -> tips += Light.RED to "Your battery has lost a lot of its capacity. A battery " +
                    "replacement (at a Samsung service centre or a good repair shop) would give you back a " +
                    "full day's battery, and is far cheaper than a new phone."
                Light.AMBER -> tips += Light.AMBER to "Your battery shows normal wear for a phone a couple of " +
                    "years old. The habits below slow further wear down."
                else -> {}
            }
        } else if (est != null) {
            condition = Light.NONE
            conditionTitle = "Not rated yet"
            conditionDetail = "Estimated capacity: ${mah(est)} mAh. Your phone doesn't say what it was when new; " +
                "enter it in Settings › Battery health (it's on the phone's spec sheet) to get a rating."
        } else {
            condition = Light.NONE
            conditionTitle = "Not measured yet"
            conditionDetail = "Charge from below 50% to above 80% in one go and Battery Sleuth will estimate " +
                "how much charge your battery still holds."
        }
        cycleCount(ctx)?.let { factors += Factor("Charge cycles", "$it so far", Light.NONE,
            "One cycle is 100% worth of charging, in any number of top-ups. Most phone batteries are " +
                "designed to keep about 80% of their capacity for at least 500–800 cycles.") }

        // ---- habits ----
        val first = db.firstTime() ?: now
        val start = maxOf(now - WINDOW, first)
        val days = (now - start).toDouble() / DAY
        val habitLights = ArrayList<Light>()

        if (days >= 1.0) {
            val levels = db.levels(start)
            var fullMs = 0L
            var dips = 0
            for (i in levels.indices) {
                val p = levels[i]
                val d = minOf((if (i + 1 < levels.size) levels[i + 1].t else now) - p.t, MAX_SEGMENT)
                if (p.charging && p.level >= 100) fullMs += d
                if (i > 0 && levels[i - 1].level >= 15 && p.level < 15 && !p.charging) dips++
            }
            val fullPerDay = (fullMs / days).toLong()
            val fullLight = when {
                fullPerDay < 30 * MINUTE -> Light.GREEN
                fullPerDay < 2 * HOUR -> Light.AMBER
                else -> Light.RED
            }
            habitLights += fullLight
            factors += Factor("Kept at 100% on the charger", "${formatDuration(fullPerDay)} a day", fullLight,
                "Sitting full is one of the biggest causes of wear.")
            if (fullLight != Light.GREEN) {
                tips += fullLight to if (!s.limitOn) {
                    "Turn on the charge limit (Settings › Charge limit) so charging stops at 80%. " +
                        "It's the single biggest thing you can do for your battery."
                } else {
                    "Your phone still sat at 100% for ${formatDuration(fullPerDay)} a day. Check the smart " +
                        "plug switches off at the limit, and save \"Charge to 100% this time\" for days you need it."
                }
            }

            val perWeek = dips / days * 7
            val lowLight = when {
                perWeek < 1.5 -> Light.GREEN
                perWeek < 4 -> Light.AMBER
                else -> Light.RED
            }
            habitLights += lowLight
            factors += Factor("Run down below 15%", "$dips time${if (dips == 1) "" else "s"} in ${days.roundToInt()} day${if (days.roundToInt() == 1) "" else "s"}",
                lowLight, "Running nearly flat strains the battery.")
            if (lowLight != Light.GREEN) {
                tips += lowLight to "Try to plug in before 20%. " + if (s.limitOn && s.haConfigured && !(s.resumeOn && s.resumeAtHome))
                    "Turning on \"Switch it on whenever I'm home\" in Settings has the charger ready for you." else
                    "Short top-ups during the day are fine; they're better than running flat."
            }
        }

        val tempFirst = db.firstTempTime()
        val tStart = maxOf(now - WINDOW, tempFirst ?: now)
        val tDays = (now - tStart).toDouble() / DAY
        if (tempFirst != null && tDays >= 1.0) {
            val temps = db.temps(tStart)
            var hotMs = 0L
            var hotChargingMs = 0L
            var maxTenths = Int.MIN_VALUE
            for (i in temps.indices) {
                val (t, tenths, charging) = temps[i]
                maxTenths = maxOf(maxTenths, tenths)
                val d = minOf((if (i + 1 < temps.size) temps[i + 1].first else now) - t, 3 * HOUR)
                if (tenths >= 400) {
                    hotMs += d
                    if (charging) hotChargingMs += d
                }
            }
            val hotPerDay = (hotMs / tDays).toLong()
            val heatLight = when {
                hotPerDay < 10 * MINUTE && maxTenths < 450 -> Light.GREEN
                hotPerDay < 30 * MINUTE && maxTenths < 480 -> Light.AMBER
                else -> Light.RED
            }
            habitLights += heatLight
            factors += Factor("Above 40°C", "${formatDuration(hotPerDay)} a day" +
                (if (maxTenths > Int.MIN_VALUE) ", hottest ${(maxTenths / 10.0).roundToInt()}°C" else ""),
                heatLight, "Heat wears a battery out faster than anything else.")
            if (heatLight != Light.GREEN) {
                val mostlyCharging = hotChargingMs > hotMs / 2
                tips += heatLight to if (mostlyCharging) {
                    "It mostly got hot while charging. Charge somewhere cool, not under a pillow or in direct " +
                        "sun; take a thick case off; avoid gaming while it charges; and for overnight charging " +
                        "turn off Fast charging (Settings › Battery › More battery settings on a Samsung)."
                } else {
                    "It got hot in use. Give it a break during long gaming or video calls, keep it out of " +
                        "the sun and hot cars, and take a thick case off if it warms up a lot."
                }
            }
        } else {
            factors += Factor("Above 40°C", "measuring: ready after a day", Light.NONE)
        }

        val habits = worst(habitLights)
        val toImprove = habitLights.count { it == Light.AMBER || it == Light.RED }
        val habitsTitle = when {
            habitLights.isEmpty() -> "Measuring"
            toImprove == 0 -> "Great"
            else -> "$toImprove thing${if (toImprove == 1) "" else "s"} to improve"
        }
        val habitsDetail = if (habitLights.isEmpty()) "Ready after a day of data."
        else "Over the last ${minOf(14, maxOf(1, days.roundToInt()))} days."

        if (tips.isEmpty() && habitLights.isNotEmpty()) {
            tips += Light.GREEN to "You're looking after your battery well. Keep charging between about 20% " +
                "and 80%, and keep it cool."
        }
        tips.sortBy { when (it.first) { Light.RED -> 0; Light.AMBER -> 1; else -> 2 } }

        return HealthReport(condition, conditionTitle, conditionDetail, habits, habitsTitle, habitsDetail, factors, tips)
    }
}
