package com.apppilot.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A compact list of recent notifications for the home screen (either side). */
class NotificationFeedView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onOpen(e: NotificationEntry)
        fun onMenu(e: NotificationEntry)
        fun onClearAll()
        fun onDismiss(e: NotificationEntry)
    }

    var listener: Listener? = null

    /** Grows text and icons on tablets. */
    var scale = 1f
    /** One slim line per notification instead of the three-line card. */
    var compact = true

    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val title = TextView(context).apply {
        text = "Notifications"
        textSize = 12f
        isAllCaps = true
        letterSpacing = 0.08f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val clear = TextView(context).apply {
        text = "Clear all"
        textSize = 12f
        setPadding(dpi(12), dpi(8), dpi(4), dpi(8))
        setOnClickListener { listener?.onClearAll() }
    }
    /** "+N more" / "Show less": expands the feed to every notification. */
    private val more = TextView(context).apply {
        textSize = 13f
        setPadding(dpi(4), dpi(10), dpi(16), dpi(10))
        setOnClickListener {
            expanded = !expanded
            last?.let { (e, m, t, a) -> bind(e, m, t, a) }
            if (!expanded) scroll.scrollTo(0, 0)
        }
    }

    /** The cards scroll within [maxListHeight] so a long feed never runs into the rest of the screen. */
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = MaxHeightScrollView(context).apply {
        isVerticalScrollBarEnabled = true
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dpi(24))
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private var expanded = false
    private var last: Bound? = null
    private data class Bound(val entries: List<NotificationEntry>, val maxItems: Int, val textColor: Int, val accent: Int)

    /** Height available to the cards (set by the home screen from the space it has). */
    var maxListHeight: Int
        get() = scroll.maxHeight
        set(v) {
            if (v != scroll.maxHeight) { scroll.maxHeight = v; scroll.requestLayout() }
        }

    /** Height of the "+N more" line under the cards (0 when not shown). */
    val footerHeight: Int get() = if (more.parent != null) more.height.coerceAtLeast(dpi(40)) else 0

    /** Top of the cards relative to [ancestor]. */
    fun listTopIn(ancestor: View): Int {
        val a = IntArray(2); val b = IntArray(2)
        scroll.getLocationInWindow(a); ancestor.getLocationInWindow(b)
        return a[1] - b[1]
    }

    /** Back to the short list (e.g. when leaving the home screen). */
    fun collapse() {
        if (!expanded) return
        expanded = false
        scroll.scrollTo(0, 0)
        last?.let { (e, m, t, a) -> bind(e, m, t, a) }
    }

    init {
        orientation = VERTICAL
        header.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(clear)
    }

    fun bind(entries: List<NotificationEntry>, maxItems: Int, textColor: Int, accent: Int) {
        last = Bound(entries, maxItems, textColor, accent)
        removeAllViews()
        list.removeAllViews()
        visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        if (entries.isEmpty()) { expanded = false; return }
        title.setTextColor(accent)
        title.textSize = 12f * scale
        clear.textSize = 12f * scale
        more.textSize = 13f * scale
        clear.setTextColor(textColor)
        clear.visibility = if (entries.any { it.clearable }) View.VISIBLE else View.GONE
        addView(header)
        val now = System.currentTimeMillis()
        val shown = if (expanded) entries else entries.take(maxItems)
        for (e in shown) list.addView(card(e, now, textColor), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dpi(if (compact) 4 else 6) })
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val extra = entries.size - maxItems
        if (extra > 0) {
            more.text = if (expanded) "Show less" else "+$extra more  ›"
            more.setTextColor(accent)
            more.contentDescription = if (expanded) "Show fewer notifications" else "Show $extra more notifications"
            addView(more)
        } else expanded = false
    }

    private fun card(e: NotificationEntry, now: Long, textColor: Int): View {
        val icon = ImageView(context).apply {
            e.smallIcon?.loadDrawable(context)?.let { d ->
                d.mutate().setTint(textColor)
                setImageDrawable(d)
            }
            alpha = 0.8f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val meta = TextView(context).apply {
            val ago = DateUtils.getRelativeTimeSpanString(e.time, now, DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE)
            text = "${e.appLabel} · $ago"
            textSize = 11f * scale
            setTextColor(Colors.withAlpha(textColor, 0.6f))
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val head = TextView(context).apply {
            text = e.title.ifBlank { e.text }
            textSize = 14f * scale
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val body = TextView(context).apply {
            text = e.text
            textSize = 13f * scale
            setTextColor(Colors.withAlpha(textColor, 0.8f))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = if (e.title.isBlank() || e.text.isBlank()) View.GONE else View.VISIBLE
        }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(meta); addView(head); addView(body)
        }
        // Compact: one line — bold app name, then title — text, with the time on the right.
        val line = if (!compact) null else TextView(context).apply {
            val msg = listOf(e.title, e.text).filter { it.isNotBlank() }.joinToString(" — ")
            val sb = android.text.SpannableStringBuilder()
            sb.append(e.appLabel, android.text.style.StyleSpan(Typeface.BOLD), 0)
            if (msg.isNotEmpty()) sb.append("  ").append(msg)
            text = sb
            textSize = 12.5f * scale
            setTextColor(textColor)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val ago = if (!compact) null else TextView(context).apply {
            text = DateUtils.getRelativeTimeSpanString(e.time, now, DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE)
            textSize = 11f * scale
            setTextColor(Colors.withAlpha(textColor, 0.6f))
            isSingleLine = true
        }
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            val padH = (dp(if (compact) 10f else 12f) * scale).toInt()
            val padV = (dp(if (compact) 6f else 10f) * scale).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = dp(if (compact) 10f else 14f) * scale
                setColor(Colors.withAlpha(textColor, 0.08f))
            }
            if (compact) {
                gravity = Gravity.CENTER_VERTICAL
                val iconPx = (dp(14f) * scale).toInt()
                addView(icon, LayoutParams(iconPx, iconPx).apply { marginEnd = (dp(8f) * scale).toInt() })
                addView(line, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(ago, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                    .apply { marginStart = (dp(8f) * scale).toInt() })
            } else {
                val iconPx = (dp(18f) * scale).toInt()
                addView(icon, LayoutParams(iconPx, iconPx).apply { topMargin = dpi(2); marginEnd = (dp(10f) * scale).toInt() })
                addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            contentDescription = "${e.appLabel}: ${e.summary}"
            setOnClickListener { listener?.onOpen(e) }
            setOnLongClickListener { listener?.onMenu(e); true }
            setOnTouchListener(SwipeToDismiss(e))
            // Screen readers can't swipe a card away, so offer Dismiss as an action.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    if (e.clearable) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
                }

                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id && e.clearable) {
                        listener?.onDismiss(e); return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
    }

    /**
     * Drag a card left or right to dismiss it: it follows the finger and fades, and goes once dragged
     * about a third of its width (or flicked). A short drag springs back. Taps and long-presses still work,
     * and vertical drags still scroll the feed.
     */
    private inner class SwipeToDismiss(private val e: NotificationEntry) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var velocity: VelocityTracker? = null

        private fun track(ev: MotionEvent) {
            // Raw coordinates, because the card itself moves while dragged.
            val copy = MotionEvent.obtain(ev).apply { setLocation(ev.rawX, ev.rawY) }
            velocity?.addMovement(copy)
            copy.recycle()
        }

        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    downX = ev.rawX; downY = ev.rawY; dragging = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain()
                    track(ev)
                    return false // let the card handle press / tap / long-press as usual
                }
                MotionEvent.ACTION_MOVE -> {
                    track(ev)
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                        dragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true) // don't let the feed scroll take over
                        // Cancel the press so a long drag doesn't count as a long-press or tap.
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        v.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (dragging) {
                        v.translationX = dx
                        v.alpha = (1f - kotlin.math.abs(dx) / (v.width * 0.9f)).coerceIn(0.15f, 1f)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    track(ev)
                    val wasDragging = dragging
                    dragging = false
                    val vt = velocity
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle(); velocity = null
                    if (!wasDragging) return false
                    val dx = v.translationX
                    val far = kotlin.math.abs(dx) > v.width * 0.33f
                    val flung = kotlin.math.abs(vx) > minFling && kotlin.math.sign(vx) == kotlin.math.sign(dx) &&
                        kotlin.math.abs(dx) > slop * 2
                    if (ev.actionMasked == MotionEvent.ACTION_UP && (far || flung)) dismiss(v, dx) else springBack(v)
                    return true
                }
            }
            return false
        }

        private fun springBack(v: View) {
            v.animate().translationX(0f).alpha(1f).setDuration(180)
                .setInterpolator(DecelerateInterpolator()).start()
        }

        private fun dismiss(v: View, dx: Float) {
            if (!e.clearable) {
                springBack(v)
                Toast.makeText(context, "${e.appLabel} doesn't let this notification be dismissed", Toast.LENGTH_SHORT).show()
                return
            }
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val target = if (dx >= 0) v.width * 1.2f else -v.width * 1.2f
            v.animate().translationX(target).alpha(0f).setDuration(160)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    v.visibility = View.GONE
                    listener?.onDismiss(e)
                }.start()
        }
    }
}

/** A ScrollView that wraps its content up to [maxHeight], then scrolls. */
class MaxHeightScrollView(context: Context) : ScrollView(context) {
    var maxHeight = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var spec = heightMeasureSpec
        if (maxHeight < Int.MAX_VALUE) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val limit = if (mode == MeasureSpec.UNSPECIFIED) maxHeight else minOf(size, maxHeight)
            spec = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, spec)
    }
}
