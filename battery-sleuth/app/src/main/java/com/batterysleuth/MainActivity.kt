package com.batterysleuth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var periodDays = 1

    private lateinit var levelText: TextView
    private lateinit var nowText: TextView
    private lateinit var limitText: TextView
    private lateinit var setupBox: LinearLayout
    private lateinit var fixBox: LinearLayout
    private lateinit var chart: ChartView
    private lateinit var readout: TextView
    private lateinit var legend: TextView
    private lateinit var summary: TextView
    private lateinit var appsTitle: TextView
    private lateinit var appsNote: TextView
    private lateinit var appsBox: LinearLayout
    private lateinit var bgTitle: TextView
    private lateinit var bgNote: TextView
    private lateinit var bgBox: LinearLayout
    private lateinit var healthBox: LinearLayout

    private var timeline: Timeline? = null

    private val reload = Runnable { reload() }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            showStatus(i)
            main.removeCallbacks(reload)
            main.postDelayed(reload, 1500)   // let the monitor record the change first
        }
    }

    // ---- lifecycle ----

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(page(buildUi()))
        MonitorService.start(this)
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        refreshSetup()
        reload()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(batteryReceiver)
        main.removeCallbacks(reload)
    }

    override fun onDestroy() {
        exec.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
        MonitorService.start(this)
    }

    // ---- building the screen ----

    private fun buildUi(): LinearLayout {
        val col = vbox()

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(label("Battery Sleuth", 15f, Palette.MUTED, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(label("Settings", 14f, bold = true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = rounded(Palette.CARD, 20)
            isClickable = true
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        })
        col.addView(top)

        levelText = label("–", 48f, bold = true)
        col.addView(levelText)
        nowText = label("", 15f, Palette.MUTED)
        col.addView(nowText)
        limitText = label("", 14f, Palette.GOOD)
        col.addView(limitText, lp(top = 4))

        setupBox = vbox()
        col.addView(setupBox, lp(top = 16))
        fixBox = vbox()
        col.addView(fixBox, lp(top = 0))

        col.addView(chips(listOf(1 to "24 hours", 7 to "7 days", 30 to "30 days"), periodDays) {
            periodDays = it
            reload()
        }, lp(top = 16))

        chart = ChartView(this)
        chart.onSelect = { showMoment(it) }
        col.addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, dp(170)).apply { topMargin = dp(16) })
        readout = note("Tap or drag across the chart to see what was happening.")
        col.addView(readout, lp(top = 6))
        legend = note("")
        col.addView(legend, lp(top = 4))

        summary = label("", 15f).apply { setLineSpacing(0f, 1.25f) }
        col.addView(summary, lp(top = 16))

        appsTitle = heading("What used your battery")
        col.addView(appsTitle, lp(top = 28))
        appsNote = note("Tap an app for details and ways to cut its battery use.")
        col.addView(appsNote, lp(top = 4))
        appsBox = vbox()
        col.addView(appsBox, lp(top = 8))

        bgTitle = heading("Busy while the screen was off")
        col.addView(bgTitle, lp(top = 28))
        bgNote = note("Apps running a background task while your phone was asleep. Music, navigation " +
            "and fitness tracking are expected here; anything else is worth a look.")
        col.addView(bgNote, lp(top = 4))
        bgBox = vbox()
        col.addView(bgBox, lp(top = 8))

        col.addView(heading("Battery health"), lp(top = 28))
        healthBox = vbox()
        col.addView(healthBox, lp(top = 8))

        col.addView(button("Open Android's own battery usage screen") {
            tryStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
        }, lp(top = 32))
        col.addView(button("Clear history") { confirmClear() }, lp(top = 12))

        col.addView(heading("How it works"), lp(top = 32))
        col.addView(label(
            "Android doesn't let apps read its own per-app battery figures, so Battery Sleuth works " +
                "them out. Every time your battery drops 1% while unplugged, it checks what was on " +
                "screen (or whether the screen was off) since the previous drop and shares that 1% out " +
                "by time. With precise mode on, it also reads the battery's current every 30 seconds " +
                "while the screen is on, giving each app a power figure in mA.\n\n" +
                "Screen off: a healthy phone loses roughly 1% an hour or less while asleep. Much more " +
                "than that means something is keeping it awake.\n\n" +
                "The monitor only wakes when the battery level changes or the screen turns on or off, " +
                "so it uses almost no battery itself. It never uses GPS, and it only goes online to reach " +
                "Home Assistant if you set up the charge limit.", 14f, Palette.MUTED)
            .apply { setLineSpacing(0f, 1.2f) }, lp(top = 8))
        return col
    }

    private fun refreshSetup() {
        setupBox.removeAllViews()
        if (!hasUsageAccess(this)) {
            setupBox.addView(card("Allow usage access",
                "Needed to see which app was on screen when your battery dropped. Find Battery Sleuth in the list and switch it on.") {
                tryStart(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS))
            })
        }
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            setupBox.addView(card("Let it keep watching",
                "Stops Android from closing the monitor in the background, which would leave gaps.") {
                @Suppress("BatteryLife")
                tryStart(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            })
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            setupBox.addView(card("Allow notifications",
                "For the morning report, drain and heat alerts and the charge limit.") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            })
        }
        val s = Settings(this)
        limitText.visibility = if (s.limitOn) View.VISIBLE else View.GONE
        limitText.text = if (SmartCharge.isWaiting(this)) {
            val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            "Charging will start at ${fmt.format(java.util.Date(SmartCharge.startAt(this)))} " +
                "for your ${fmt.format(java.util.Date(SmartCharge.alarmAt(this)))} alarm"
        } else "Charge limit ${s.limit}%" +
            if (s.haConfigured) " · switches off your smart plug" else " · reminds you to unplug"
    }

    // ---- data ----

    private class Row(val usage: Usage, val name: String, val icon: Drawable?, val precise: Precise?)

    private class Data(
        val since: Long, val now: Long,
        val levels: List<LevelPoint>, val rows: List<Row>, val bg: List<Row>,
        val timeline: Timeline?, val colors: Map<String, Int>, val legend: List<Pair<String, Int>>,
        val fixes: List<Pair<String, String>>, val health: HealthReport?
    )

    private fun reload() {
        val now = System.currentTimeMillis()
        val since = now - periodDays * DAY
        val days = periodDays
        exec.execute { try { load(since, now, days) } catch (e: Exception) { showError(e) } }
    }

    private fun showError(e: Exception) {
        android.util.Log.e("BatterySleuth", "Loading failed", e)
        main.post {
            if (!isDestroyed) summary.text = "Something went wrong loading your data (${e.javaClass.simpleName}: " +
                "${e.message}). Please send a screenshot of this."
        }
    }

    private fun load(since: Long, now: Long, days: Int) {
        run {
            val db = Db.get(this)
            val precise = db.precise(since)
            val rows = db.drain(since).map {
                Row(it, Labels.name(this, it.key), Labels.icon(this, it.key), precise[it.key])
            }
            val bg = db.background(since).entries
                .filter { it.value >= 5 * MINUTE }
                .sortedByDescending { it.value }
                .map { Row(Usage(it.key, it.value, 0.0), Labels.name(this, it.key), Labels.icon(this, it.key), null) }

            val tl = if (days == 1) Attributor.timeline(this, since, now) else null
            val colors = HashMap<String, Int>()
            val legend = ArrayList<Pair<String, Int>>()
            tl?.time?.entries?.filter { !it.key.startsWith("#") }?.sortedByDescending { it.value }
                ?.take(Palette.APPS.size)?.forEachIndexed { i, e ->
                    colors[e.key] = Palette.APPS[i]
                    legend += Labels.name(this, e.key) to Palette.APPS[i]
                }
            if (tl != null) {
                legend += "Other" to Palette.OTHER_APP
                legend += "Screen off" to Palette.SCREEN_OFF
            }

            val fixes = db.fixes().entries.filter { now - it.value < 30 * DAY }.sortedByDescending { it.value }
                .map { (pkg, t) -> pkg to Stats.describe(Stats.fixResult(db, pkg, t, now), Labels.name(this, pkg)) }

            val health = try { Health.report(this, now) } catch (e: Exception) { null }
            val data = Data(since, now, db.levels(since), rows, bg, tl, colors, legend, fixes, health)
            main.post { if (!isDestroyed) render(data) }
        }
    }

    private fun render(d: Data) {
        timeline = d.timeline
        chart.set(d.levels, d.since, d.now, d.timeline?.segments ?: emptyList(), d.colors)
        readout.text = "Tap or drag across the chart to see what was happening."
        legend.visibility = if (d.legend.isEmpty()) View.GONE else View.VISIBLE
        legend.text = SpannableStringBuilder().apply {
            for ((name, color) in d.legend) {
                val start = length
                append("■ ")
                setSpan(ForegroundColorSpan(color), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(name).append("    ")
            }
        }
        renderHealth(d.health)

        fixBox.removeAllViews()
        for ((pkg, text) in d.fixes) {
            fixBox.addView(card("Before and after", text, Palette.GOOD_BG, Palette.GOOD) { openApp(pkg) })
        }

        appsBox.removeAllViews()
        bgBox.removeAllViews()

        val totalPct = d.rows.sumOf { it.usage.pct }
        if (totalPct < 1.0) {
            summary.text = "Collecting data. Results appear once your battery has dropped a few percent " +
                "while unplugged. You can close the app: it keeps watching in the background."
            appsTitle.visibility = View.GONE
            appsNote.visibility = View.GONE
            setBgVisible(false)
            return
        }
        appsTitle.visibility = View.VISIBLE
        appsNote.visibility = View.VISIBLE

        val totalMs = d.rows.sumOf { it.usage.ms }
        val off = d.rows.firstOrNull { it.usage.key == Keys.SCREEN_OFF }?.usage
        val onRows = d.rows.filter { it.usage.key != Keys.SCREEN_OFF && it.usage.key != Keys.UNKNOWN }
        val onMs = onRows.sumOf { it.usage.ms }
        val onPct = onRows.sumOf { it.usage.pct }
        val onRate = rate(onPct, onMs)

        val sb = StringBuilder()
        sb.append("Your battery fell ${totalPct.roundToInt()}% over ${formatDuration(totalMs)} unplugged.")
        if (onMs > 0) sb.append("\nScreen on ${formatDuration(onMs)}: ${formatPct(onPct)}" +
            (if (onRate != null) " (about ${fmtRate(onRate)})" else "") + ".")
        if (off != null && off.ms > 0) {
            val offRate = rate(off.pct, off.ms)
            sb.append("\nScreen off ${formatDuration(off.ms)}: ${formatPct(off.pct)}")
            if (offRate != null) {
                sb.append(" (about ${fmtRate(offRate)}). ")
                sb.append(when {
                    off.ms < HOUR -> ""
                    offRate <= 1.0 -> "That's healthy."
                    offRate <= 2.0 -> "A little high: something may be waking your phone."
                    else -> "High: something is keeping your phone awake. See the list below."
                })
            } else sb.append(".")
        }
        summary.text = sb.toString().trim()

        val maxPct = d.rows.maxOf { it.usage.pct }
        for (r in d.rows.sortedByDescending { it.usage.pct }.take(40)) {
            val u = r.usage
            if (u.pct < 0.05) continue
            val appRate = rate(u.pct, u.ms)
            val heavy = !u.key.startsWith("#") && u.ms >= 10 * MINUTE &&
                appRate != null && onRate != null && appRate >= onRate * 1.5
            val ma = r.precise?.takeIf { it.n >= 10 }?.let { " · ~${it.ma.roundToInt()} mA" } ?: ""
            val sub = when (u.key) {
                Keys.SCREEN_OFF -> "${formatDuration(u.ms)} asleep" + (appRate?.let { " · ${fmtRate(it)}" } ?: "")
                Keys.UNKNOWN -> "${formatDuration(u.ms)} before usage access was allowed"
                else -> "${formatDuration(u.ms)} on screen" +
                    (if (u.ms >= 5 * MINUTE && appRate != null) " · ${fmtRate(appRate)}" else "") + ma +
                    (if (heavy) " · heavy" else "")
            }
            val click: (() -> Unit)? = if (u.key.startsWith("#")) null else { { openApp(u.key) } }
            appsBox.addView(usageRow(r.icon, r.name, sub, formatPct(u.pct), (u.pct / maxPct).toFloat(), heavy, click))
        }

        setBgVisible(d.bg.isNotEmpty())
        val maxBg = d.bg.maxOfOrNull { it.usage.ms } ?: 1L
        for (r in d.bg.take(20)) {
            bgBox.addView(usageRow(r.icon, r.name, "running ${formatDuration(r.usage.ms)} while the screen was off",
                "", r.usage.ms.toFloat() / maxBg, false) { openApp(r.usage.key) })
        }
    }

    private fun renderHealth(h: HealthReport?) {
        healthBox.removeAllViews()
        if (h == null) return
        val box = vbox().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(Palette.CARD, 14)
            isClickable = true
            setOnClickListener { startActivity(Intent(this@MainActivity, HealthActivity::class.java)) }
        }
        fun line(name: String, light: Light, text: String) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(TrafficLight(this@MainActivity, 14).apply { this.light = light })
            addView(label(name, 15f, Palette.MUTED), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(12) })
            addView(label(text, 15f, TrafficLight.colorOf(light), bold = true),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        }
        box.addView(line("Condition", h.condition, h.conditionTitle))
        box.addView(line("Habits", h.habits, h.habitsTitle))
        val firstTip = h.tips.firstOrNull { it.first != Light.GREEN }?.second
        box.addView(label(if (firstTip != null) "See how to improve  ›" else "See details  ›", 14f, Palette.ACCENT, bold = true), lp(top = 8))
        box.contentDescription = "Battery health. Condition: ${h.conditionTitle}. Habits: ${h.habitsTitle}. Opens details."
        healthBox.addView(box)
    }

    private fun showMoment(t: Long) {
        val fmt = SimpleDateFormat(if (periodDays == 1) "HH:mm" else "EEE d MMM, HH:mm", Locale.getDefault())
        val parts = ArrayList<String>()
        parts += fmt.format(Date(t))
        val lp = chart.levelAt(t)
        if (lp != null) parts += "${lp.level}%" + if (lp.charging) " · charging" else ""
        timeline?.at(t)?.let { seg ->
            parts += when (seg.key) {
                Keys.SCREEN_OFF -> "screen off"
                Keys.SCREEN_ON_OTHER -> "screen on (lock screen or other)"
                else -> "${Labels.name(this, seg.key)} on screen"
            }
        }
        readout.text = parts.joinToString(" · ")
    }

    private fun setBgVisible(v: Boolean) {
        val vis = if (v) View.VISIBLE else View.GONE
        bgTitle.visibility = vis
        bgNote.visibility = vis
        bgBox.visibility = vis
    }

    /** Percent per hour, or null if the time is too short to say. */
    private fun rate(pct: Double, ms: Long): Double? = if (ms < 2 * MINUTE) null else pct / (ms.toDouble() / HOUR)

    private fun showStatus(i: Intent) {
        val level = levelOf(i)
        if (level < 0) return
        levelText.text = "$level%"
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val parts = ArrayList<String>()
        if (plugged) {
            parts += "Charging"
        } else {
            val ma = currentDrawMa(this)
            if (ma != null) {
                val cap = capacityMah(this, level)
                parts += "Using $ma mA right now" +
                    (if (cap != null) " (about ${fmtRate(ma * 100.0 / cap)} with the screen on)" else "")
            } else {
                parts += "On battery"
            }
        }
        if (temp != Int.MIN_VALUE) parts += "%.0f°C".format(temp / 10.0)
        nowText.text = parts.joinToString(" · ")
    }

    // ---- actions ----

    private fun openApp(pkg: String) {
        startActivity(Intent(this, AppActivity::class.java).putExtra(AppActivity.EXTRA_PKG, pkg))
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("Delete all recorded battery history, before-and-after tracking and health estimates?")
            .setPositiveButton("Delete") { _, _ ->
                exec.execute {
                    Db.get(this).clear()
                    main.post { reload() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
