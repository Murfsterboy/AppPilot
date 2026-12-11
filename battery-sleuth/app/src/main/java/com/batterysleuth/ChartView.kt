package com.batterysleuth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Battery level over time: amber while discharging, green while charging. */
class ChartView(ctx: Context) : View(ctx) {

    private var points: List<LevelPoint> = emptyList()
    private var from = 0L
    private var to = 1L
    private val d = resources.displayMetrics.density

    private val grid = Paint().apply { color = 0x33FFFFFF; strokeWidth = d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt(); textSize = 11 * d }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f * d
        strokeCap = Paint.Cap.ROUND
    }

    fun set(points: List<LevelPoint>, from: Long, to: Long) {
        this.points = points
        this.from = from
        this.to = maxOf(to, from + 1)
        contentDescription = points.lastOrNull()?.let { "Battery level chart, now ${it.level}%" }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val left = 34 * d
        val right = width - 6 * d
        val top = 8 * d
        val bottom = height - 22 * d

        label.textAlign = Paint.Align.RIGHT
        for (lvl in intArrayOf(0, 50, 100)) {
            val y = bottom - lvl / 100f * (bottom - top)
            c.drawLine(left, y, right, y, grid)
            c.drawText("$lvl%", left - 6 * d, y + 4 * d, label)
        }

        val span = to - from
        val fmt = SimpleDateFormat(if (span <= DAY + HOUR) "HH:mm" else "EEE d", Locale.getDefault())
        label.textAlign = Paint.Align.LEFT
        c.drawText(fmt.format(Date(from)), left, height - 4 * d, label)
        label.textAlign = Paint.Align.RIGHT
        c.drawText("now", right, height - 4 * d, label)

        if (points.isEmpty()) {
            label.textAlign = Paint.Align.CENTER
            c.drawText("No battery history yet", (left + right) / 2, (top + bottom) / 2, label)
            return
        }

        fun x(t: Long) = left + (t - from).toFloat() / span * (right - left)
        fun y(l: Int) = bottom - l / 100f * (bottom - top)

        for (i in points.indices) {
            val p = points[i]
            val nextT = if (i + 1 < points.size) points[i + 1].t else to
            val nextL = if (i + 1 < points.size) points[i + 1].level else p.level
            line.color = if (p.charging) Color.rgb(102, 187, 106) else Color.rgb(255, 179, 0)
            c.drawLine(x(p.t), y(p.level), x(nextT), y(nextL), line)
        }
    }
}
