package com.batterysleuth

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Before/after comparison for an app whose settings the user changed. */
class FixResult(
    val pkg: String,
    val since: Long,
    val beforePerDay: Double?,
    val afterPerDay: Double?,
    val bgBeforePerDay: Long?,
    val bgAfterPerDay: Long?
)

object Stats {
    fun fixResult(db: Db, pkg: String, t: Long, now: Long): FixResult {
        val first = db.firstTime() ?: t
        val beforeStart = maxOf(t - 7 * DAY, first)
        val beforeDays = (t - beforeStart).toDouble() / DAY
        val afterDays = (now - t).toDouble() / DAY
        val before = db.drain(beforeStart, t).firstOrNull { it.key == pkg }?.pct ?: 0.0
        val after = db.drain(t, now).firstOrNull { it.key == pkg }?.pct ?: 0.0
        val bgBefore = db.background(beforeStart, t)[pkg] ?: 0L
        val bgAfter = db.background(t, now)[pkg] ?: 0L
        val okBefore = beforeDays >= 0.5
        val okAfter = afterDays >= 0.75
        return FixResult(
            pkg, t,
            if (okBefore) before / beforeDays else null,
            if (okAfter) after / afterDays else null,
            if (okBefore) (bgBefore / beforeDays).toLong() else null,
            if (okAfter) (bgAfter / afterDays).toLong() else null
        )
    }

    fun describe(r: FixResult, name: String): String {
        val date = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(r.since))
        val b = r.beforePerDay
        val a = r.afterPerDay
        return when {
            a == null -> "Tracking $name since $date. Check back tomorrow for the result."
            b == null -> "Since $date, $name has used ${formatPct(a)} of your battery a day. " +
                "There's no earlier data to compare with."
            else -> {
                val change = when {
                    a <= b * 0.75 -> "It worked."
                    a >= b * 1.25 -> "It's using more than before."
                    else -> "No big change yet."
                }
                val bg = if ((r.bgBeforePerDay ?: 0) >= 10 * MINUTE || (r.bgAfterPerDay ?: 0) >= 10 * MINUTE)
                    " Background while asleep: ${formatDuration(r.bgBeforePerDay ?: 0)} → " +
                        "${formatDuration(r.bgAfterPerDay ?: 0)} a day." else ""
                "Since you changed $name on $date: ${formatPct(b)} → ${formatPct(a)} of your battery a day. $change$bg"
            }
        }
    }
}
