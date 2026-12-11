package com.batterysleuth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

object Palette {
    const val BG = 0xFF121212.toInt()
    const val CARD = 0xFF262626.toInt()
    const val MUTED = 0xFFAAAAAA.toInt()
    const val ACCENT = 0xFFFFB300.toInt()
    const val BAR = 0xFF8D6E00.toInt()
    const val WARN_BG = 0xFF3A2A00.toInt()
    const val GOOD = 0xFF66BB6A.toInt()
    const val GOOD_BG = 0xFF1B3A1E.toInt()
    /** Colours for apps on the timeline (amber is kept for the battery line). */
    val APPS = intArrayOf(
        0xFF42A5F5.toInt(), 0xFFEC407A.toInt(), 0xFF26A69A.toInt(),
        0xFFAB47BC.toInt(), 0xFFFF7043.toInt(), 0xFFD4E157.toInt()
    )
    const val OTHER_APP = 0xFF9E9E9E.toInt()
    const val SCREEN_OFF = 0xFF333333.toInt()
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

fun Context.lp(top: Int = 0) =
    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

fun Context.vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun Context.label(s: CharSequence, sp: Float, color: Int = Color.WHITE, bold: Boolean = false) =
    TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

fun Context.note(s: CharSequence) = label(s, 13f, Palette.MUTED).apply { setLineSpacing(0f, 1.15f) }

fun Context.heading(s: String) = label(s, 20f, Color.WHITE, bold = true).apply { isAccessibilityHeading = true }

fun Context.rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
}

fun Context.button(text: String, onClick: () -> Unit) = label(text, 15f, Color.WHITE, bold = true).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(14), dp(16), dp(14))
    background = rounded(Palette.CARD, 12)
    isClickable = true
    setOnClickListener { onClick() }
}

/** A coloured card with a title and body; tappable if [onClick] is given. */
fun Context.card(title: String, body: CharSequence, bg: Int = Palette.WARN_BG,
                 titleColor: Int = Palette.ACCENT, onClick: (() -> Unit)? = null): View {
    val c = vbox().apply {
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(bg, 12)
        if (onClick != null) {
            isClickable = true
            setOnClickListener { onClick() }
        }
    }
    c.addView(label(if (onClick != null) "$title  ›" else title, 16f, titleColor, bold = true))
    c.addView(label(body, 14f).apply { setLineSpacing(0f, 1.15f) }, lp(top = 4))
    return vbox().apply {
        setPadding(0, 0, 0, dp(10))
        addView(c)
    }
}

/** A row of pill buttons, one selected. */
fun <T> Context.chips(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit): View {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun build(sel: T) {
        row.removeAllViews()
        for ((value, name) in options) {
            val on = value == sel
            row.addView(label(name, 14f, if (on) Color.BLACK else Color.WHITE, bold = on).apply {
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = rounded(if (on) Palette.ACCENT else Palette.CARD, 20)
                isClickable = true
                contentDescription = name + if (on) ", selected" else ""
                setOnClickListener {
                    build(value)
                    onPick(value)
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
    }
    build(selected)
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
}

fun Context.switchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, dp(8))
    }
    val texts = vbox()
    texts.addView(label(title, 16f))
    if (sub != null) texts.addView(note(sub))
    row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(12) })
    val sw = Switch(this).apply {
        isChecked = checked
        contentDescription = title
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }
    row.addView(sw)
    row.setOnClickListener { sw.toggle() }
    return row
}

fun Context.field(hint: String, value: String, secret: Boolean = false, onChange: (String) -> Unit): EditText =
    EditText(this).apply {
        setText(value)
        this.hint = hint
        setTextColor(Color.WHITE)
        setHintTextColor(0xFF777777.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        isSingleLine = true
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        background = rounded(Palette.CARD, 10)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
        })
    }

/** An app (or special) row: icon, name, detail line, figure on the right and a bar. */
fun Context.usageRow(icon: Drawable?, title: String, sub: String, right: String,
                     fraction: Float, warn: Boolean, onClick: (() -> Unit)?): View {
    val v = vbox().apply {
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
    top.addView(ImageView(this).apply {
        if (icon != null) setImageDrawable(icon) else background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF424242.toInt())
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(36), dp(36)))
    val texts = vbox()
    texts.addView(label(title, 16f).apply { maxLines = 1 })
    texts.addView(label(sub, 13f, if (warn) Palette.ACCENT else Palette.MUTED))
    top.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(12); rightMargin = dp(8) })
    if (right.isNotEmpty()) top.addView(label(right, 18f, bold = true))
    v.addView(top)

    val f = fraction.coerceIn(0.02f, 1f)
    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    bar.addView(View(this).apply { background = rounded(if (warn) Palette.ACCENT else Palette.BAR, 2) },
        LinearLayout.LayoutParams(0, dp(4), f))
    bar.addView(View(this), LinearLayout.LayoutParams(0, dp(4), 1f - f))
    v.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(8); leftMargin = dp(48) })

    v.contentDescription = listOf(title, right, sub).filter { it.isNotEmpty() }.joinToString(", ")
    return v
}

/** Wraps a column in a dark scrolling page and sets the window colours. */
fun Activity.page(content: LinearLayout): ScrollView {
    window.statusBarColor = Palette.BG
    window.navigationBarColor = Palette.BG
    content.setPadding(dp(20), dp(24), dp(20), dp(32))
    return ScrollView(this).apply {
        setBackgroundColor(Palette.BG)
        isFillViewport = true
        addView(content)
    }
}

fun Context.tryStart(i: Intent) {
    try {
        startActivity(i)
    } catch (_: Exception) {
        try { startActivity(Intent(AndroidSettings.ACTION_SETTINGS)) } catch (_: Exception) {}
    }
}
