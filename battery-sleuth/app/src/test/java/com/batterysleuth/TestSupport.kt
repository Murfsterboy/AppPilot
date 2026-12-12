package com.batterysleuth

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf

val ctx: Context get() = ApplicationProvider.getApplicationContext()

/** Waits for background work, running the main thread's queue, until [cond] holds. */
fun waitFor(timeoutMs: Long = 5000, cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        shadowOf(Looper.getMainLooper()).idle()
        if (cond()) return
        Thread.sleep(25)
    }
    shadowOf(Looper.getMainLooper()).idle()
    if (!cond()) throw AssertionError("Timed out waiting")
}

fun allText(v: View): String = when (v) {
    is TextView -> v.text.toString() + "\n"
    is ViewGroup -> (0 until v.childCount).joinToString("") { allText(v.getChildAt(it)) }
    else -> ""
}

fun Activity.screenText(): String = allText(window.decorView)

fun notifications(): List<Notification> =
    shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications

fun Notification.title(): String = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
fun Notification.body(): String = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

const val VIDEO = "com.example.video"
const val MUSIC = "com.example.music"
const val CHAT = "com.example.chat"

/** Two days of realistic history: discharging, a charge sitting at 100%, hot spells, a fix. */
fun seedHistory(now: Long = System.currentTimeMillis()) {
    val db = Db.get(ctx)
    var t = now - 2 * DAY
    var level = 95
    // Discharge with 1% drops.
    while (level > 12) {
        db.addLevel(t, level, false)
        db.addDrain(t, listOf(
            Usage(VIDEO, 6 * MINUTE, 0.5),
            Usage(CHAT, 2 * MINUTE, 0.2),
            Usage(Keys.SCREEN_OFF, 10 * MINUTE, 0.25),
            Usage(Keys.SCREEN_ON_OTHER, MINUTE, 0.05),
        ), mapOf(MUSIC to 10 * MINUTE))
        t += 18 * MINUTE
        level--
    }
    // Charge to 100% and sit there for 3 hours.
    while (level < 100) {
        db.addLevel(t, level, true)
        t += 2 * MINUTE
        level += 2
    }
    db.addLevel(t, 100, true)
    t += 3 * HOUR
    db.addLevel(t, 100, false)
    for (i in 0 until 20) db.addSample(now - HOUR + i * 30_000L, VIDEO, 450 + i)
    for (i in 0 until 20) db.addSample(now - HOUR + i * 30_000L, CHAT, 250)
    db.addHealth(now - DAY, 4300)
    db.addHealth(now - 12 * HOUR, 4250)
    // Temperatures: an hour of 42°C while charging, otherwise 30°C.
    db.addTemp(now - 30 * HOUR, 300, false)
    db.addTemp(now - 20 * HOUR, 420, true)
    db.addTemp(now - 19 * HOUR, 310, false)
    db.setFix(VIDEO, now - DAY)
}
