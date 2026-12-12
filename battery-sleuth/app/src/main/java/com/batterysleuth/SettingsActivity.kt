package com.batterysleuth

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

class SettingsActivity : Activity() {

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var s: Settings
    private lateinit var limitBox: LinearLayout
    private lateinit var resumeBox: LinearLayout
    private lateinit var smartBox: LinearLayout
    private lateinit var haResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Settings(this)
        setContentView(page(buildUi()))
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
        col.addView(label("Settings", 32f, bold = true).apply { isAccessibilityHeading = true })

        // ---- charge limit ----
        col.addView(heading("Charge limit"), lp(top = 28))
        col.addView(note("Keeping a battery below 100% makes it last years longer. When your phone " +
            "reaches the limit, Battery Sleuth can switch off the charger's smart plug through Home " +
            "Assistant, or remind you to unplug."), lp(top = 4))
        col.addView(switchRow("Stop charging at a limit", null, s.limitOn) {
            s.limitOn = it
            limitBox.visibility = if (it) View.VISIBLE else View.GONE
        }, lp(top = 8))

        limitBox = vbox().apply { visibility = if (s.limitOn) View.VISIBLE else View.GONE }
        col.addView(limitBox)
        limitBox.addView(label("Stop at", 15f), lp(top = 8))
        limitBox.addView(chips(listOf(70, 75, 80, 85, 90).map { it to "$it%" }, s.limit) { s.limit = it }, lp(top = 8))

        limitBox.addView(label("Home Assistant", 17f, bold = true), lp(top = 24))
        limitBox.addView(note("Leave these empty to get an \"unplug now\" notification instead."), lp(top = 4))
        limitBox.addView(label("Address", 14f, Palette.MUTED), lp(top = 12))
        limitBox.addView(field("http://homeassistant.local:8123", s.haUrl) { s.haUrl = it.trim() }, lp(top = 4))
        limitBox.addView(label("Long-lived access token", 14f, Palette.MUTED), lp(top = 12))
        limitBox.addView(field("Paste your token", s.haToken, secret = true) { s.haToken = it.trim() }, lp(top = 4))
        limitBox.addView(label("Smart plug entity ID", 14f, Palette.MUTED), lp(top = 12))
        limitBox.addView(field("switch.phone_charger", s.haEntity) { s.haEntity = it.trim() }, lp(top = 4))
        limitBox.addView(note("To make a token in Home Assistant: click your name (bottom left) › Security › " +
            "Long-lived access tokens › Create token. Find the entity ID under Settings › Devices & services › " +
            "Entities. Use your Nabu Casa or remote address if you want it to work away from home."), lp(top = 8))

        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun testButton(text: String, action: () -> String) = button(text) {
            haResult.text = "Working…"
            exec.execute {
                val msg = action()
                main.post { haResult.text = msg }
            }
        }
        testRow.addView(testButton("Check") {
            if (!s.haConfigured) "Fill in all three boxes first." else HomeAssistant.check(s).second
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        testRow.addView(testButton("Plug off") {
            if (!s.haConfigured) "Fill in all three boxes first." else HomeAssistant.turn(s, false)?.let { "Failed: $it." } ?: "Switched off."
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        testRow.addView(testButton("Plug on") {
            if (!s.haConfigured) "Fill in all three boxes first." else HomeAssistant.turn(s, true)?.let { "Failed: $it." } ?: "Switched on."
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        limitBox.addView(testRow, lp(top = 12))
        haResult = label("", 14f, Palette.ACCENT)
        limitBox.addView(haResult, lp(top = 8))

        limitBox.addView(switchRow("Switch the plug back on when the battery runs low",
            "When the battery falls to the level below, if Battery Sleuth switched the plug off in the last 24 hours. Handy if your phone stays on the charger at your bedside.",
            s.resumeOn) {
            s.resumeOn = it
            resumeBox.visibility = if (it) View.VISIBLE else View.GONE
        }, lp(top = 16))
        resumeBox = vbox().apply { visibility = if (s.resumeOn) View.VISIBLE else View.GONE }
        limitBox.addView(resumeBox)
        resumeBox.addView(label("Switch back on at", 15f), lp(top = 4))
        resumeBox.addView(chips(listOf(20, 30, 40, 50, 60).map { it to "$it%" }, s.resumeLevel) { s.resumeLevel = it }, lp(top = 8))
        resumeBox.addView(switchRow("Switch it on whenever I'm home",
            "Also when Battery Sleuth didn't switch it off: if the battery is at or below this level, your " +
                "phone is on Wi-Fi and Home Assistant answers, it switches the plug on so the charger is " +
                "ready. Use your home address (like http://192.168.1.105:8123) so this only happens at home. " +
                "Only use this with the phone charger's own plug.",
            s.resumeAtHome) { s.resumeAtHome = it }, lp(top = 12))

        limitBox.addView(switchRow("Time overnight charging to my alarm",
            "When you plug in at night, Battery Sleuth keeps the plug off and switches it on just in time " +
                "to reach your limit about 30 minutes before your next alarm (from your Clock app). Needs Home Assistant.",
            s.smartOvernight) {
            s.smartOvernight = it
            smartBox.visibility = if (it) View.VISIBLE else View.GONE
        }, lp(top = 16))
        smartBox = vbox().apply { visibility = if (s.smartOvernight) View.VISIBLE else View.GONE }
        limitBox.addView(smartBox)
        smartBox.addView(label("Counts as overnight if plugged in after", 15f), lp(top = 4))
        smartBox.addView(chips(listOf(19 to "7 pm", 20 to "8 pm", 21 to "9 pm", 22 to "10 pm", 23 to "11 pm"),
            s.smartFromHour) { s.smartFromHour = it }, lp(top = 8))
        val smartInfo = note("")
        smartBox.addView(smartInfo, lp(top = 8))
        exec.execute {
            val text = SmartCharge.describe(this, System.currentTimeMillis())
            main.post { smartInfo.text = text }
        }

        limitBox.addView(note("Tip: many Samsung phones can also stop at 80% by themselves: Settings › " +
            "Battery › Battery protection. If yours has it, you may not need the smart plug at all."), lp(top = 16))

        // ---- alerts ----
        col.addView(heading("Alerts"), lp(top = 32))
        col.addView(switchRow("Unusual drain", "When your battery drains much faster than usual, with the likely cause.",
            s.drainAlerts) { s.drainAlerts = it }, lp(top = 8))
        col.addView(switchRow("Hot battery", "When the battery goes over 41°C.", s.heatAlerts) { s.heatAlerts = it })

        val hourBox = vbox().apply { visibility = if (s.morningReport) View.VISIBLE else View.GONE }
        col.addView(switchRow("Morning report", "How your battery did overnight, and what drained it.", s.morningReport) {
            s.morningReport = it
            hourBox.visibility = if (it) View.VISIBLE else View.GONE
            Alerts.scheduleMorningReport(this)
        })
        col.addView(hourBox)
        hourBox.addView(chips(listOf(6, 7, 8, 9, 10).map { it to "$it am" }, s.reportHour) {
            s.reportHour = it
            Alerts.scheduleMorningReport(this)
        }, lp(top = 4))

        // ---- battery health ----
        col.addView(heading("Battery health"), lp(top = 32))
        val detected = designCapacityMah(this)
        col.addView(note(if (detected != null)
            "Your phone says its battery held %,d mAh when new. Only change this if you know it's wrong.".format(detected)
        else "Your phone doesn't say what its battery held when new. Enter it to get a condition rating: " +
            "it's on the phone's spec sheet (search for your model plus \"battery mAh\")."), lp(top = 4))
        col.addView(label("Original capacity (mAh)", 14f, Palette.MUTED), lp(top = 12))
        col.addView(field(detected?.toString() ?: "e.g. 4000", s.designMah.takeIf { it > 0 }?.toString() ?: "") {
            s.designMah = it.filter { c -> c.isDigit() }.toIntOrNull()?.takeIf { v -> v in 1000..15000 } ?: 0
        }.apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }, lp(top = 4))

        // ---- measuring ----
        col.addView(heading("Measuring"), lp(top = 32))
        col.addView(switchRow("Precise mode",
            "Reads the battery current every 30 seconds while the screen is on, to give each app a power " +
                "figure in mA. Never runs with the screen off, so it costs almost nothing.",
            s.precise) { s.precise = it }, lp(top = 8))

        return col
    }
}
