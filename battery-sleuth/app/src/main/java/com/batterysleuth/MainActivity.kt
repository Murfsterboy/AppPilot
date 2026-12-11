package com.batterysleuth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var periodDays = 1

    private lateinit var levelText: TextView
    private lateinit var nowText: TextView
    private lateinit var setupBox: LinearLayout
    private lateinit var periodRow: LinearLayout
    private lateinit var chart: ChartView
    private lateinit var summary: TextView
    private lateinit var appsTitle: TextView
    private lateinit var appsBox: LinearLayout
    private lateinit var bgTitle: TextView
    private lateinit var bgNote: TextView
    private lateinit var bgBox: LinearLayout

    private val reload = Runnable { reload() }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            showStatus(i)
            // Let the monitor record the change first.
            main.removeCallbacks(reload)
            main.postDelayed(reload, 1500)
        }
    }

    // ---- lifecycle ----

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        setContentView(buildUi())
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

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }

        col.addView(text("Battery Sleuth", 15f, MUTED, bold = true))
        levelText = text("–", 48f, Color.WHITE, bold = true)
        col.addView(levelText)
        nowText = text("", 15f, MUTED)
        col.addView(nowText)

        setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(setupBox, lp(top = 16))

        periodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(periodRow, lp(top = 24))
        buildPeriodRow()

        chart = ChartView(this)
        col.addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, dp(150)).apply { topMargin = dp(16) })

        summary = text("", 15f, Color.WHITE)
        summary.setLineSpacing(0f, 1.25f)
        col.addView(summary, lp(top = 16))

        appsTitle = heading("What used your battery")
        col.addView(appsTitle, lp(top = 28))
        col.addView(text("Tap an app to open its settings (where you can limit its background use).",
            13f, MUTED), lp(top = 4))
        appsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(appsBox, lp(top = 8))

        bgTitle = heading("Busy while the screen was off")
        col.addView(bgTitle, lp(top = 28))
        bgNote = text("Apps running a background task while your phone was asleep. Music, navigation " +
            "and fitness tracking are expected here; anything else is worth a look.", 13f, MUTED)
        col.addView(bgNote, lp(top = 4))
        bgBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bgBox, lp(top = 8))

        col.addView(button("Open Android's own battery usage screen") {
            tryStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
        }, lp(top = 32))
        col.addView(button("Clear history") { confirmClear() }, lp(top = 12))

        col.addView(heading("How it works"), lp(top = 32))
        col.addView(text(
            "Android doesn't let apps read its own per-app battery figures, so Battery Sleuth works " +
                "them out. Every time your battery drops 1% while unplugged, it checks which app was on " +
                "screen (or whether the screen was off) since the previous drop and shares that 1% out " +
                "by time. Over a day these add up to a reliable picture of where your battery goes.\n\n" +
                "Screen off: a healthy phone loses roughly 1% an hour or less while asleep. Much more " +
                "than that means something is keeping it awake; check the \"busy while the screen was " +
                "off\" list.\n\n" +
                "The monitor only wakes when Android reports a battery change, so it uses almost no " +
                "battery itself.", 14f, MUTED).apply { setLineSpacing(0f, 1.2f) }, lp(top = 8))

        return ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(col)
        }
    }

    private fun buildPeriodRow() {
        periodRow.removeAllViews()
        for ((days, name) in listOf(1 to "24 hours", 7 to "7 days", 30 to "30 days")) {
            val selected = days == periodDays
            val chip = text(name, 14f, if (selected) Color.BLACK else Color.WHITE, bold = selected).apply {
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = rounded(if (selected) ACCENT else CARD, 20)
                isClickable = true
                contentDescription = "Show last $name" + if (selected) ", selected" else ""
                setOnClickListener {
                    periodDays = days
                    buildPeriodRow()
                    reload()
                }
            }
            periodRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
    }

    private fun refreshSetup() {
        setupBox.removeAllViews()
        if (!hasUsageAccess(this)) {
            setupBox.addView(setupCard("Allow usage access",
                "Needed to see which app was on screen when your battery dropped. Find Battery Sleuth in the list and switch it on.") {
                tryStart(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            })
        }
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            setupCard("Let it keep watching",
                "Stops Android from closing the monitor in the background, which would leave gaps.") {
                @Suppress("BatteryLife")
                tryStart(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }.also { setupBox.addView(it) }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            setupBox.addView(setupCard("Show today's biggest drain",
                "Optional: a quiet notification with your battery's top drain so far today.") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            })
        }
    }

    // ---- data ----

    private class Row(val usage: Usage, val name: String, val icon: Drawable?)

    private fun reload() {
        val now = System.currentTimeMillis()
        val since = now - periodDays * DAY
        exec.execute {
            val db = Db.get(this)
            val levels = db.levels(since)
            val drain = db.drain(since).map { Row(it, Labels.name(this, it.key), Labels.icon(this, it.key)) }
            val bg = db.background(since).entries
                .filter { it.value >= 5 * MINUTE }
                .sortedByDescending { it.value }
                .map { Row(Usage(it.key, it.value, 0.0), Labels.name(this, it.key), Labels.icon(this, it.key)) }
            main.post { if (!isDestroyed) render(levels, drain, bg, since, now) }
        }
    }

    private fun render(levels: List<LevelPoint>, drain: List<Row>, bg: List<Row>, since: Long, now: Long) {
        chart.set(levels, since, now)
        appsBox.removeAllViews()
        bgBox.removeAllViews()

        val totalPct = drain.sumOf { it.usage.pct }
        if (totalPct < 1.0) {
            summary.text = "Collecting data. Results appear once your battery has dropped a few percent " +
                "while unplugged. You can close the app: it keeps watching in the background."
            appsTitle.visibility = View.GONE
            setBgVisible(false)
            return
        }
        appsTitle.visibility = View.VISIBLE

        val totalMs = drain.sumOf { it.usage.ms }
        val off = drain.firstOrNull { it.usage.key == Keys.SCREEN_OFF }?.usage
        val onRows = drain.filter { it.usage.key != Keys.SCREEN_OFF && it.usage.key != Keys.UNKNOWN }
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

        val maxPct = drain.maxOf { it.usage.pct }
        for (r in drain.sortedByDescending { it.usage.pct }.take(40)) {
            val u = r.usage
            if (u.pct < 0.05) continue
            val appRate = rate(u.pct, u.ms)
            val heavy = !u.key.startsWith("#") && u.ms >= 10 * MINUTE &&
                appRate != null && onRate != null && appRate >= onRate * 1.5
            val sub = when (u.key) {
                Keys.SCREEN_OFF -> "${formatDuration(u.ms)} asleep" + (appRate?.let { " · ${fmtRate(it)}" } ?: "")
                Keys.UNKNOWN -> "${formatDuration(u.ms)} before usage access was allowed"
                else -> "${formatDuration(u.ms)} on screen" +
                    (if (u.ms >= 5 * MINUTE && appRate != null) " · ${fmtRate(appRate)}" else "") +
                    (if (heavy) " · heavy while open" else "")
            }
            val click: (() -> Unit)? = if (u.key.startsWith("#")) null else { { openAppSettings(u.key) } }
            appsBox.addView(row(r.icon, r.name, sub, formatPct(u.pct), (u.pct / maxPct).toFloat(), heavy, click))
        }

        setBgVisible(bg.isNotEmpty())
        val maxBg = bg.maxOfOrNull { it.usage.ms } ?: 1L
        for (r in bg.take(20)) {
            bgBox.addView(row(r.icon, r.name, "running ${formatDuration(r.usage.ms)} while the screen was off",
                "", r.usage.ms.toFloat() / maxBg, false) { openAppSettings(r.usage.key) })
        }
    }

    private fun setBgVisible(v: Boolean) {
        val vis = if (v) View.VISIBLE else View.GONE
        bgTitle.visibility = vis
        bgNote.visibility = vis
        bgBox.visibility = vis
    }

    /** Percent per hour, or null if the time is too short to say. */
    private fun rate(pct: Double, ms: Long): Double? = if (ms < 2 * MINUTE) null else pct / (ms.toDouble() / HOUR)

    private fun fmtRate(r: Double) = if (r >= 10) "${r.roundToInt()}% an hour" else "%.1f%% an hour".format(r)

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

    private fun openAppSettings(pkg: String) {
        tryStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
    }

    private fun tryStart(i: Intent) {
        try {
            startActivity(i)
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("Delete all recorded battery history?")
            .setPositiveButton("Delete") { _, _ ->
                exec.execute {
                    Db.get(this).clear()
                    main.post { reload() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- small view helpers ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun heading(s: String) = text(s, 20f, Color.WHITE, bold = true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun button(label: String, onClick: () -> Unit) = text(label, 15f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(CARD, 12)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun setupCard(title: String, body: String, onClick: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(0xFF3A2A00.toInt(), 12)
            isClickable = true
            setOnClickListener { onClick() }
        }
        card.addView(text("$title  ›", 16f, ACCENT, bold = true))
        card.addView(text(body, 14f, Color.WHITE), lp(top = 4))
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(10))
            addView(card)
        }
    }

    private fun row(
        icon: Drawable?, title: String, sub: String, right: String,
        fraction: Float, warn: Boolean, onClick: (() -> Unit)?
    ): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
                val tv = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                foreground = getDrawable(tv.resourceId)
            }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iv = ImageView(this).apply {
            if (icon != null) setImageDrawable(icon) else background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF424242.toInt())
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        top.addView(iv, LinearLayout.LayoutParams(dp(36), dp(36)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 16f, Color.WHITE).apply { maxLines = 1 })
        texts.addView(text(sub, 13f, if (warn) ACCENT else MUTED))
        top.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(12); rightMargin = dp(8) })
        if (right.isNotEmpty()) top.addView(text(right, 18f, Color.WHITE, bold = true))
        v.addView(top)

        val f = fraction.coerceIn(0.02f, 1f)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(View(this).apply { background = rounded(if (warn) ACCENT else BAR, 2) },
            LinearLayout.LayoutParams(0, dp(4), f))
        bar.addView(View(this), LinearLayout.LayoutParams(0, dp(4), 1f - f))
        v.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(8); leftMargin = dp(48) })

        v.contentDescription = listOf(title, right, sub).filter { it.isNotEmpty() }.joinToString(", ")
        return v
    }

    companion object {
        private const val BG = 0xFF121212.toInt()
        private const val CARD = 0xFF262626.toInt()
        private const val MUTED = 0xFFAAAAAA.toInt()
        private const val ACCENT = 0xFFFFB300.toInt()
        private const val BAR = 0xFF8D6E00.toInt()
    }
}
