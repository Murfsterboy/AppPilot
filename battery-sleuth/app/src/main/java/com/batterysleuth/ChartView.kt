package com.batterysleuth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Battery level over time (amber discharging, green charging), with an optional strip
 * underneath showing what was on screen. Tap or drag sideways to inspect a moment.
 */
class ChartView(ctx: Context) : View(ctx) {

    var onSelect: ((Long) -> Unit)? = null

    private var points: List<LevelPoint> = emptyList()
    private var segments: List<Segment> = emptyList()
    private var colors: Map<String, Int> = emptyMap()
    private var from = 0L
    private var to = 1L
    private var selected: Long? = null
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val grid = Paint().apply { color = 0x33FFFFFF; strokeWidth = d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt(); textSize = 11 * d }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint()
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = d }

    fun set(points: List<LevelPoint>, from: Long, to: Long, segments: List<Segment>, colors: Map<String, Int>) {
        this.points = points
        this.segments = segments
        this.colors = colors
        this.from = from
        this.to = maxOf(to, from + 1)
        selected = null
        contentDescription = points.lastOrNull()?.let { "Battery level chart, now ${it.level}%" }
        invalidate()
    }

    private val left get() = 34 * d
    private val right get() = width - 6 * d
    private fun x(t: Long) = left + (t - from).toFloat() / (to - from) * (right - left)
    private fun t(x: Float) = from + ((x - left) / (right - left)).coerceIn(0f, 1f).let { (it * (to - from)).toLong() }

    override fun onDraw(c: Canvas) {
        val top = 8 * d
        val stripH = if (segments.isEmpty()) 0f else 10 * d
        val stripTop = height - 22 * d - stripH
        val bottom = stripTop - if (segments.isEmpty()) 0f else 6 * d

        label.textAlign = Paint.Align.RIGHT
        for (lvl in intArrayOf(0, 50, 100)) {
            val y = bottom - lvl / 100f * (bottom - top)
            c.drawLine(left, y, right, y, grid)
            c.drawText("$lvl%", left - 6 * d, y + 4 * d, label)
        }

        val fmt = SimpleDateFormat(if (to - from <= DAY + HOUR) "HH:mm" else "EEE d", Locale.getDefault())
        label.textAlign = Paint.Align.LEFT
        c.drawText(fmt.format(Date(from)), left, height - 4 * d, label)
        label.textAlign = Paint.Align.RIGHT
        c.drawText("now", right, height - 4 * d, label)

        for (s in segments) {
            fill.color = when (s.key) {
                Keys.SCREEN_OFF -> Palette.SCREEN_OFF
                else -> colors[s.key] ?: Palette.OTHER_APP
            }
            val x0 = x(s.start)
            val x1 = maxOf(x(s.end), x0 + 1)
            c.drawRect(x0, stripTop, x1, stripTop + stripH, fill)
        }

        if (points.isEmpty()) {
            label.textAlign = Paint.Align.CENTER
            c.drawText("No battery history yet", (left + right) / 2, (top + bottom) / 2, label)
            return
        }

        fun y(l: Int) = bottom - l / 100f * (bottom - top)
        for (i in points.indices) {
            val p = points[i]
            val nextT = if (i + 1 < points.size) points[i + 1].t else to
            val nextL = if (i + 1 < points.size) points[i + 1].level else p.level
            line.color = if (p.charging) Palette.GOOD else Palette.ACCENT
            c.drawLine(x(p.t), y(p.level), x(nextT), y(nextL), line)
        }

        selected?.let { st ->
            val sx = x(st)
            c.drawLine(sx, top, sx, stripTop + stripH, cursor)
            levelAt(st)?.let { c.drawCircle(sx, y(it.level), 4 * d, cursor) }
        }
    }

    fun levelAt(t: Long): LevelPoint? = points.lastOrNull { it.t <= t } ?: points.firstOrNull()

    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) select(e.x)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) select(e.x) else performClick()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun select(px: Float) {
        val st = t(px)
        selected = st
        invalidate()
        onSelect?.invoke(st)
    }
}

/** Simple daily bars, for an app's page. */
class BarsView(ctx: Context) : View(ctx) {
    private var values: List<Pair<String, Double>> = emptyList()
    private val d = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.ACCENT }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt(); textSize = 10 * d; textAlign = Paint.Align.CENTER
    }

    fun set(values: List<Pair<String, Double>>) {
        this.values = values
        contentDescription = "Battery used per day: " +
            values.joinToString(", ") { "${it.first} ${formatPct(it.second)}" }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (values.isEmpty()) return
        val max = maxOf(values.maxOf { it.second }, 1.0)
        val top = 16 * d
        val bottom = height - 16 * d
        val w = width.toFloat() / values.size
        values.forEachIndexed { i, (name, v) ->
            val h = (v / max * (bottom - top)).toFloat()
            val cx = w * i + w / 2
            c.drawRoundRect(cx - w * 0.3f, bottom - h, cx + w * 0.3f, bottom, 2 * d, 2 * d, bar)
            if (i % 2 == values.size % 2 || values.size <= 7) c.drawText(name, cx, height - 2 * d, label)
            if (v == values.maxOf { it.second } && v > 0) c.drawText(formatPct(v), cx, bottom - h - 4 * d, label)
        }
    }
}
