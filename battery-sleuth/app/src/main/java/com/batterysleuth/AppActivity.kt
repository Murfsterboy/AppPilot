package com.batterysleuth

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** One app: its battery use day by day, how heavy it is, ways to fix it and before/after tracking. */
class AppActivity : Activity() {

    companion object {
        const val EXTRA_PKG = "pkg"
    }

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var pkg: String
    private lateinit var name: String

    private lateinit var bars: BarsView
    private lateinit var stats: TextView
    private lateinit var trackBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pkg = intent.getStringExtra(EXTRA_PKG) ?: run { finish(); return }
        name = Labels.name(this, pkg)
        setContentView(page(buildUi()))
    }

    override fun onResume() {
        super.onResume()
        if (::pkg.isInitialized) reload()
    }

    override fun onDestroy() {
        exec.shutdown()
        super.onDestroy()
    }

    private fun buildUi(): LinearLayout {
        val col = vbox()
        col.addView(label("‹ Back", 15f, Palette.MUTED, bold = true).apply {
            setPadding(0, dp(4), dp(16), dp(12))
            isClickable = true
            setOnClickListener { finish() }
        })

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply { setImageDrawable(Labels.icon(this@AppActivity, pkg)) },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(label(name, 26f, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
        col.addView(header)

        col.addView(heading("Battery used per day"), lp(top = 24))
        col.addView(note("Last 14 days."), lp(top = 2))
        bars = BarsView(this)
        col.addView(bars, LinearLayout.LayoutParams(MATCH_PARENT, dp(120)).apply { topMargin = dp(8) })

        stats = label("", 15f).apply { setLineSpacing(0f, 1.3f) }
        col.addView(stats, lp(top = 16))

        col.addView(heading("Cut its battery use"), lp(top = 28))
        col.addView(button("Restrict its background battery use") {
            tryStart(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }, lp(top = 10))
        col.addView(note("Opens the app's settings: tap Battery, then choose Restricted (or Optimised)."), lp(top = 4))
        col.addView(button("Turn off its notifications") {
            tryStart(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, pkg))
        }, lp(top = 12))
        col.addView(note("Each notification wakes the phone and lights the screen."), lp(top = 4))
        col.addView(button("Uninstall it") {
            tryStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
        }, lp(top = 12))
        col.addView(note("On a Samsung, the strongest option is Settings › Battery › Background usage " +
            "limits › Deep sleeping apps: the app then only runs when you open it."), lp(top = 12))

        col.addView(heading("Did it work?"), lp(top = 28))
        trackBox = vbox()
        col.addView(trackBox, lp(top = 8))
        return col
    }

    private fun reload() {
        val now = System.currentTimeMillis()
        exec.execute { try { load(now) } catch (e: Exception) {
            android.util.Log.e("BatterySleuth", "Loading failed", e)
            main.post { if (!isDestroyed) stats.text = "Something went wrong loading this app's data " +
                "(${e.javaClass.simpleName}: ${e.message}). Please send a screenshot of this." }
        } }
    }

    private fun load(now: Long) {
        run {
            val db = Db.get(this)

            // Daily bars for the last 14 days.
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, -13)
            }
            val dayFmt = SimpleDateFormat("EEEEE", Locale.getDefault())
            val starts = ArrayList<Long>()
            val names = ArrayList<String>()
            repeat(14) {
                starts += cal.timeInMillis
                names += dayFmt.format(cal.time)
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            val perDay = DoubleArray(14)
            for ((t, pct) in db.drainRows(pkg, starts[0])) {
                val i = starts.indexOfLast { it <= t }
                if (i >= 0) perDay[i] += pct
            }
            val barValues = names.indices.map { names[it] to perDay[it] }

            // Last 7 days.
            val since = now - 7 * DAY
            val all = db.drain(since)
            val mine = all.firstOrNull { it.key == pkg }
            val onRows = all.filter { it.key != Keys.SCREEN_OFF && it.key != Keys.UNKNOWN }
            val onMs = onRows.sumOf { it.ms }
            val avgRate = if (onMs >= 30 * MINUTE) onRows.sumOf { it.pct } / (onMs.toDouble() / HOUR) else null
            val precise = db.precise(since)
            val mineMa = precise[pkg]?.takeIf { it.n >= 10 }
            val totalN = precise.values.sumOf { it.n }
            val avgMa = if (totalN >= 30) precise.values.sumOf { it.ma * it.n } / totalN else null
            val bg = db.background(since)[pkg] ?: 0L
            val days = minOf(7.0, (now - (db.firstTime() ?: now)).toDouble() / DAY).coerceAtLeast(1.0)

            val sb = StringBuilder()
            if (mine == null || mine.pct < 0.05) {
                sb.append("$name hasn't used a noticeable amount of battery in the last 7 days.")
            } else {
                sb.append("Last 7 days: ${formatPct(mine.pct)} of your battery (about ${formatPct(mine.pct / days)} a day), " +
                    "${formatDuration(mine.ms)} on screen.")
                if (mine.ms >= 5 * MINUTE) {
                    val r = mine.pct / (mine.ms.toDouble() / HOUR)
                    sb.append("\nWhile open it drains about ${fmtRate(r)}")
                    if (avgRate != null) {
                        sb.append(when {
                            r >= avgRate * 1.5 -> ": heavier than your average app (${fmtRate(avgRate)})."
                            r <= avgRate * 0.7 -> ": lighter than your average app (${fmtRate(avgRate)})."
                            else -> ", about the same as your average app."
                        })
                    } else sb.append(".")
                }
            }
            if (mineMa != null) {
                sb.append("\nMeasured draw while open: ~${mineMa.ma.roundToInt()} mA")
                if (avgMa != null) sb.append(" (your phone's average: ~${avgMa.roundToInt()} mA)")
                sb.append(".")
            }
            if (bg >= 5 * MINUTE) {
                sb.append("\nRunning in the background while your phone was asleep: ${formatDuration((bg / days).toLong())} a day.")
            }

            val fixT = db.fixes()[pkg]
            val fixText = fixT?.let { Stats.describe(Stats.fixResult(db, pkg, it, now), name) }

            main.post {
                if (isDestroyed) return@post
                bars.set(barValues)
                stats.text = sb.toString()
                renderTracking(fixText)
            }
        }
    }

    private fun renderTracking(fixText: String?) {
        trackBox.removeAllViews()
        if (fixText != null) {
            trackBox.addView(card("Before and after", fixText, Palette.GOOD_BG, Palette.GOOD))
            trackBox.addView(button("Stop tracking") {
                exec.execute { Db.get(this).clearFix(pkg); main.post { reload() } }
            })
        } else {
            trackBox.addView(note("After you change one of its settings, tap below. Battery Sleuth will " +
                "compare its battery use before and after, here and on the main screen."))
            trackBox.addView(button("I've changed a setting: track the result") {
                exec.execute { Db.get(this).setFix(pkg, System.currentTimeMillis()); main.post { reload() } }
            }, lp(top = 10))
        }
    }
}
