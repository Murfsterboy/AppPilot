package com.batterysleuth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import java.util.concurrent.Executors

/** Three lamps (red, amber, green) with the matching one lit; all dim for [Light.NONE]. */
class TrafficLight(ctx: Context, private val sizeDp: Int) : View(ctx) {
    var light: Light = Light.NONE
        set(v) {
            field = v
            contentDescription = when (v) {
                Light.GREEN -> "Green"
                Light.AMBER -> "Amber"
                Light.RED -> "Red"
                Light.NONE -> "Not rated yet"
            }
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val housing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E1E1E.toInt() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension((sizeDp * 3 * d + sizeDp * 0.9f * d).toInt(), (sizeDp * 1.35f * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        c.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, housing)
        val r = h * 0.34f
        val step = (width - h * 0.3f) / 3
        val lamps = listOf(Light.RED to LIGHT_RED, Light.AMBER to LIGHT_AMBER, Light.GREEN to LIGHT_GREEN)
        lamps.forEachIndexed { i, (l, col) ->
            paint.color = if (l == light) col else (col and 0x00FFFFFF) or 0x33000000
            c.drawCircle(h * 0.15f + step * i + step / 2, h / 2, r, paint)
        }
    }

    companion object {
        const val LIGHT_RED = 0xFFEF5350.toInt()
        const val LIGHT_AMBER = 0xFFFFB300.toInt()
        const val LIGHT_GREEN = 0xFF66BB6A.toInt()
        fun colorOf(l: Light) = when (l) {
            Light.RED -> LIGHT_RED
            Light.AMBER -> LIGHT_AMBER
            Light.GREEN -> LIGHT_GREEN
            Light.NONE -> 0xFF757575.toInt()
        }
    }
}

class HealthActivity : Activity() {
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = vbox()
        col.addView(label("‹ Back", 15f, Palette.MUTED, bold = true).apply {
            setPadding(0, dp(4), dp(16), dp(12))
            isClickable = true
            setOnClickListener { finish() }
        })
        col.addView(label("Battery health", 32f, bold = true).apply { isAccessibilityHeading = true })
        body = vbox()
        col.addView(body, lp(top = 8))
        setContentView(page(col))
    }

    override fun onResume() {
        super.onResume()
        exec.execute {
            val r = try { Health.report(this) } catch (e: Exception) {
                android.util.Log.e("BatterySleuth", "Health failed", e)
                null
            }
            main.post { if (!isDestroyed) render(r) }
        }
    }

    override fun onDestroy() {
        exec.shutdown()
        super.onDestroy()
    }

    private fun lightBlock(heading: String, light: Light, title: String, detail: String): View {
        val box = vbox().apply {
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(Palette.CARD, 14)
        }
        box.addView(label(heading, 14f, Palette.MUTED, bold = true))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TrafficLight(this, 22).apply { this.light = light })
        row.addView(label(title, 22f, TrafficLight.colorOf(light), bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
        box.addView(row, lp(top = 8))
        box.addView(label(detail, 14f).apply { setLineSpacing(0f, 1.2f) }, lp(top = 10))
        box.contentDescription = "$heading: $title. $detail"
        return box
    }

    private fun render(r: HealthReport?) {
        body.removeAllViews()
        if (r == null) {
            body.addView(label("Something went wrong working out your battery health. Please send a screenshot of this.", 15f))
            return
        }
        body.addView(lightBlock("CONDITION", r.condition, r.conditionTitle, r.conditionDetail), lp(top = 16))
        body.addView(lightBlock("CHARGING AND USE HABITS", r.habits, r.habitsTitle, r.habitsDetail), lp(top = 12))

        body.addView(heading("What's measured"), lp(top = 28))
        for (f in r.factors) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, dp(10))
            }
            row.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(TrafficLight.colorOf(f.light))
                }
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { topMargin = dp(4) })
            val texts = vbox()
            texts.addView(label(f.title, 16f))
            texts.addView(label(f.value, 15f, TrafficLight.colorOf(f.light), bold = true))
            if (f.note != null) texts.addView(note(f.note))
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
            row.contentDescription = "${f.title}: ${f.value}. " + (f.note ?: "")
            body.addView(row)
        }

        body.addView(heading("How to improve"), lp(top = 28))
        if (r.tips.isEmpty()) {
            body.addView(note("Tips appear once there's a day of data."), lp(top = 8))
        }
        r.tips.forEachIndexed { i, (light, tip) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(Palette.CARD, 12)
            }
            row.addView(label("${i + 1}", 18f, TrafficLight.colorOf(light), bold = true),
                LinearLayout.LayoutParams(dp(24), WRAP_CONTENT))
            row.addView(label(tip, 15f).apply { setLineSpacing(0f, 1.2f) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            body.addView(row, lp(top = 10))
        }
        body.addView(button("Open Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }, lp(top = 20))

        body.addView(heading("How this is worked out"), lp(top = 28))
        body.addView(note("Condition: each time you charge from below 50% to above 80%, Battery Sleuth " +
            "measures how much charge went in and works out the battery's full capacity, then compares it " +
            "with its capacity when new. Green is 85% or more, amber 75–85%, red below 75%.\n\n" +
            "Habits look at the last two weeks: time sat at 100% on the charger (green under 30 minutes a " +
            "day, red over 2 hours), time above 40°C (green under 10 minutes a day), and how often it ran " +
            "down below 15% (green about once a week or less)."), lp(top = 8))
    }
}
