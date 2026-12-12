package com.batterysleuth

import android.content.Intent
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Opens every screen with realistic data and checks it shows what it should, without errors. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreensTest {
    @Before fun setUp() { Db.resetForTests() }
    @After fun tearDown() { Db.resetForTests() }

    private fun assertNoError(text: String) =
        assertFalse("Screen shows an error:\n$text", text.contains("Something went wrong"))

    @Test fun mainScreenWithHistoryAndHealthEstimate() {
        seedHistory()
        Settings(ctx).designMah = 4500
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        waitFor { a.screenText().contains("What used your battery") && a.screenText().contains("Condition") }
        val text = a.screenText()
        assertNoError(text)
        assertTrue(text, text.contains(VIDEO))
        assertTrue(text, text.contains("Before and after"))
        assertTrue(text, text.contains("Busy while the screen was off"))
        assertTrue(text, text.contains("~4")) // precise mA shown
    }

    @Test fun mainScreenEmpty() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        waitFor { a.screenText().contains("Collecting data") }
        assertNoError(a.screenText())
    }

    @Test fun mainScreenAllPeriods() {
        seedHistory()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        for (period in listOf("7 days", "30 days", "24 hours")) {
            val chip = findText(a.window.decorView, period)!!
            chip.performClick()
            waitFor { a.screenText().contains("What used your battery") }
            assertNoError(a.screenText())
        }
    }

    @Test fun appScreen() {
        seedHistory()
        val a = Robolectric.buildActivity(AppActivity::class.java,
            Intent(ctx, AppActivity::class.java).putExtra(AppActivity.EXTRA_PKG, VIDEO)).setup().get()
        waitFor { a.screenText().contains("Last 7 days") }
        val text = a.screenText()
        assertNoError(text)
        assertTrue(text, text.contains("Measured draw while open"))
        assertTrue(text, text.contains("Since you changed"))
    }

    @Test fun appScreenForUnusedApp() {
        val a = Robolectric.buildActivity(AppActivity::class.java,
            Intent(ctx, AppActivity::class.java).putExtra(AppActivity.EXTRA_PKG, "com.example.unused")).setup().get()
        waitFor { a.screenText().contains("hasn't used a noticeable amount") }
        assertNoError(a.screenText())
    }

    @Test fun healthScreen() {
        seedHistory()
        Settings(ctx).designMah = 4500
        val a = Robolectric.buildActivity(HealthActivity::class.java).setup().get()
        waitFor { a.screenText().contains("How to improve") }
        val text = a.screenText()
        assertNoError(text)
        assertTrue(text, text.contains("Good"))              // 4,275 of 4,500 mAh = 95%
        assertTrue(text, text.contains("Kept at 100% on the charger"))
        assertTrue(text, text.contains("charge limit"))      // tip for sitting at 100%
    }

    @Test fun healthScreenWithNoData() {
        val a = Robolectric.buildActivity(HealthActivity::class.java).setup().get()
        waitFor { a.screenText().contains("Not measured yet") }
        assertNoError(a.screenText())
    }

    @Test fun settingsScreen() {
        Settings(ctx).limitOn = true
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val text = a.screenText()
        assertTrue(text, text.contains("Home Assistant"))
        assertTrue(text, text.contains("Original capacity"))
    }

    private fun findText(v: android.view.View, s: String): android.view.View? {
        if (v is android.widget.TextView && v.text.toString() == s) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), s)?.let { return it }
        return null
    }
}
