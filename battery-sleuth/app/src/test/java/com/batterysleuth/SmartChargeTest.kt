package com.batterysleuth

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** Overnight charging timed to the alarm, against the stand-in Home Assistant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartChargeTest {
    private lateinit var server: FakeHomeAssistant
    private var now = 0L

    private fun at(dayOffset: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(2027, Calendar.JANUARY, 15, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, dayOffset)
    }.timeInMillis

    @Before fun setUp() {
        Db.resetForTests()
        server = FakeHomeAssistant()
        server.plugState = "on"
        Settings(ctx).apply {
            limitOn = true
            limit = 80
            haUrl = "http://127.0.0.1:${server.port}"
            haToken = "secret-token"
            haEntity = "switch.charger"
            smartOvernight = true
            smartFromHour = 21
        }
    }

    @After fun tearDown() {
        server.stop()
        Db.resetForTests()
    }

    private fun setAlarm(t: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getActivity(ctx, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(t, pi), pi)
    }

    private fun battery(level: Int, plugged: Boolean, t: Long) {
        now = t
        ChargeControl.onBattery(ctx, level, plugged, now)
    }

    private fun offs() = server.calls.count { it.contains("turn_off") }
    private fun ons() = server.calls.count { it.contains("turn_on") }

    @Test fun waitsAtNightAndStartsJustInTime() {
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 22))
        assertEquals("plug switched off to wait", 1, offs())
        assertTrue(SmartCharge.isWaiting(ctx))
        // Ready by 06:00 (30 min before the alarm); 40% at 1%/min plus margins takes 56 min.
        assertEquals(at(1, 5, 4), SmartCharge.startAt(ctx))
        assertTrue(notifications().any { it.title() == "Charging will start at 05:04" })

        // The phone now sees no power. The low-level switch-back-on rule mustn't interfere.
        Settings(ctx).apply { resumeOn = true; resumeLevel = 50; resumeAtHome = true }
        battery(40, false, at(0, 22, 1))
        battery(39, false, at(1, 2))
        assertEquals(0, ons())

        // 05:04: the scheduled wake-up switches the plug on.
        SmartCharge.start(ctx, at(1, 5, 4), "time")
        assertEquals(1, ons())
        assertFalse(SmartCharge.isWaiting(ctx))
        assertTrue(notifications().any { it.title() == "Charging started" })

        // Power comes back: charges without planning again, and stops at 80% as usual.
        battery(38, true, at(1, 5, 5))
        assertEquals(1, offs())
        battery(80, true, at(1, 5, 50))
        assertEquals(2, offs())
    }

    @Test fun learnsHowFastThePhoneCharges() {
        val db = Db.get(ctx)
        // An earlier charge at 2% a minute.
        var t = at(-1, 12)
        for (l in 20..70 step 2) { db.addLevel(t, l, true); t += MINUTE }
        assertEquals(2.0, SmartCharge.chargeRate(ctx, at(0, 22)), 0.01)
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 22))
        // 40% at 2%/min = 20 min, +15% = 23 min, +10 = 33 min before 06:00.
        assertEquals(at(1, 5, 27), SmartCharge.startAt(ctx))
    }

    @Test fun chargesStraightAwayInTheDaytime() {
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 15))
        assertEquals(0, offs())
        assertFalse(SmartCharge.isWaiting(ctx))
    }

    @Test fun chargesStraightAwayWithNoAlarm() {
        battery(40, true, at(0, 22))
        assertEquals(0, offs())
    }

    @Test fun chargesStraightAwayWhenTheAlarmIsSoon() {
        setAlarm(at(0, 23, 30))
        battery(20, true, at(0, 22))
        assertEquals(0, offs())
    }

    @Test fun chargesStraightAwayWhenTurnedOff() {
        Settings(ctx).smartOvernight = false
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 22))
        assertEquals(0, offs())
    }

    @Test fun startsEarlyIfTheBatteryGetsLow() {
        setAlarm(at(1, 6, 30))
        battery(15, true, at(0, 22))
        assertTrue(SmartCharge.isWaiting(ctx))
        battery(15, false, at(0, 22, 1))
        battery(11, false, at(1, 1))
        assertEquals(0, ons())
        battery(10, false, at(1, 2))
        assertEquals(1, ons())
        assertTrue(notifications().any { it.body().startsWith("The battery got low while waiting") })
    }

    @Test fun chargeNowButton() {
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 22))
        SmartCharge.start(ctx, at(0, 22, 5), "now")
        assertEquals(1, ons())
        assertFalse(SmartCharge.isWaiting(ctx))
    }

    @Test fun retriesThenWarnsIfHomeAssistantIsDown() {
        setAlarm(at(1, 6, 30))
        battery(40, true, at(0, 22))
        server.stop()
        for (i in 0 until 4) SmartCharge.start(ctx, at(1, 5, 4 + 5 * i), "time")
        assertFalse(SmartCharge.isWaiting(ctx))
        assertTrue(notifications().any { it.title() == "Couldn't switch the charger on" })
    }

    @Test fun describesTheNextAlarm() {
        setAlarm(at(1, 6, 30))
        val text = SmartCharge.describe(ctx, at(0, 22))
        assertTrue(text, text.startsWith("Next alarm: Sat 06:30."))
        assertTrue(text, text.contains("1.0% a minute"))
    }
}
