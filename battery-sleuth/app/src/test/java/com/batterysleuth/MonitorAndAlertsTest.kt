package com.batterysleuth

import android.content.Intent
import android.os.BatteryManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitorAndAlertsTest {
    @Before fun setUp() { Db.resetForTests() }
    @After fun tearDown() { Db.resetForTests() }

    private fun batteryIntent(level: Int, plugged: Boolean, tempTenths: Int = 300) =
        Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, level)
            .putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
            .putExtra(BatteryManager.EXTRA_TEMPERATURE, tempTenths)

    @Test fun monitorRecordsDropsAndTemperature() {
        val service = Robolectric.buildService(MonitorService::class.java).create().get()
        ctx.sendBroadcast(batteryIntent(50, false))
        waitFor { Db.get(ctx).levels(0).isNotEmpty() }
        ctx.sendBroadcast(batteryIntent(49, false, 420))
        waitFor { Db.get(ctx).drain(0).isNotEmpty() }
        val drain = Db.get(ctx).drain(0)
        // No usage access in the test, so the 1% is "unknown".
        assertEquals(Keys.UNKNOWN, drain.single().key)
        assertEquals(1.0, drain.single().pct, 1e-9)
        assertTrue(Db.get(ctx).temps(0).any { it.second == 420 })
        assertTrue(notifications().any { it.title().startsWith("Battery is hot") })
        service.onDestroy()
    }

    @Test fun morningReportAfterANightAsleep() {
        val now = System.currentTimeMillis()
        val db = Db.get(ctx)
        db.addLevel(now - 9 * HOUR, 80, false)
        db.addLevel(now - HOUR, 70, false)
        db.addDrain(now - HOUR, listOf(Usage(Keys.SCREEN_OFF, 8 * HOUR, 10.0)), mapOf(MUSIC to 2 * HOUR))
        Alerts.sendMorningReport(ctx)
        val n = notifications().single()
        assertTrue(n.title(), n.title().startsWith("Overnight: 10% used in 8 h 00 m asleep"))
        assertTrue(n.body(), n.body().contains("high"))
        assertTrue(n.body(), n.body().contains("$MUSIC (2 h 00 m)"))
    }

    @Test fun morningReportAfterChargingOvernight() {
        val now = System.currentTimeMillis()
        val db = Db.get(ctx)
        db.addLevel(now - 9 * HOUR, 40, true)
        db.addLevel(now - 6 * HOUR, 100, true)
        Alerts.sendMorningReport(ctx)
        val n = notifications().single()
        assertEquals("Charged overnight", n.title())
        assertTrue(n.body(), n.body().contains("100% for 6 h"))
    }

    @Test fun fastDrainAlertNamesTheApp() {
        val now = System.currentTimeMillis()
        val db = Db.get(ctx)
        // A normal week: 10% an hour with the screen on.
        db.addDrain(now - 3 * DAY, listOf(Usage(CHAT, 10 * HOUR, 100.0)), emptyMap())
        // The last 40 minutes: 20% gone with a game open.
        db.addDrain(now - 5 * MINUTE, listOf(Usage("com.example.game", 40 * MINUTE, 20.0)), emptyMap())
        Alerts.checkDrain(ctx, now)
        val n = notifications().single()
        assertEquals("Draining fast: 30% an hour", n.title())
        assertTrue(n.body(), n.body().contains("com.example.game has been open 40 m"))
    }

    @Test fun healthReportLights() {
        seedHistory()
        Settings(ctx).designMah = 4500
        val r = Health.report(ctx)
        assertEquals(Light.GREEN, r.condition)
        assertEquals(Light.RED, r.habits)           // 3 hours at 100% a day-ish, and runs below 15%
        assertTrue(r.tips.first().first == Light.RED)
        Settings(ctx).designMah = 6000
        assertEquals(Light.RED, Health.report(ctx).condition)   // 4,275 / 6,000 = 71%
    }
}
