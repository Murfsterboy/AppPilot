package com.batterysleuth

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetSocketAddress
import java.util.Collections

/** The charge limit, against a stand-in Home Assistant server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChargeControlTest {
    private lateinit var server: HttpServer
    private val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile private var plugState = "off"
    private var now = 1_800_000_000_000L

    @Before fun setUp() {
        Db.resetForTests()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.bufferedReader().readText()
            val auth = ex.requestHeaders.getFirst("Authorization")
            calls += "${ex.requestMethod} ${ex.requestURI.path} $body $auth"
            val reply = when {
                ex.requestURI.path.endsWith("/turn_off") -> { plugState = "off"; "[]" }
                ex.requestURI.path.endsWith("/turn_on") -> { plugState = "on"; "[]" }
                ex.requestURI.path == "/api/states/switch.charger" ->
                    """{"state":"$plugState","attributes":{"friendly_name":"Phone charger"}}"""
                else -> null
            }
            val bytes = (reply ?: "not found").toByteArray()
            ex.sendResponseHeaders(if (reply != null) 200 else 404, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun tearDown() {
        server.stop(0)
        Db.resetForTests()
    }

    private fun configure(ha: Boolean = true) = Settings(ctx).apply {
        limitOn = true
        limit = 80
        if (ha) {
            haUrl = "127.0.0.1:${server.address.port}"   // no http://, as people often type it
            haToken = "secret-token"
            haEntity = "switch.charger"
        }
    }

    private fun battery(level: Int, plugged: Boolean, minutesLater: Long = 2) {
        now += minutesLater * MINUTE
        ChargeControl.onBattery(ctx, level, plugged, now)
    }

    private fun setWifi(on: Boolean) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (on) shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        else shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @Test fun switchesPlugOffAtLimit() {
        configure()
        plugState = "on"
        battery(50, true)
        battery(79, true)
        assertTrue(calls.toString(), calls.isEmpty())
        battery(80, true)
        assertEquals(1, calls.size)
        assertTrue(calls[0], calls[0].startsWith("POST /api/services/homeassistant/turn_off"))
        assertTrue(calls[0], calls[0].contains("\"entity_id\":\"switch.charger\""))
        assertTrue(calls[0], calls[0].endsWith("Bearer secret-token"))
        assertTrue(notifications().any { it.title() == "Charged to 80%: charger switched off" })
        // Doesn't keep switching it off.
        battery(81, true)
        assertEquals(1, calls.size)
    }

    @Test fun remindsToUnplugWithoutHomeAssistant() {
        configure(ha = false)
        battery(60, true)
        battery(80, true)
        assertTrue(notifications().any { it.title() == "Charged to 80%: unplug now" })
    }

    @Test fun warnsOnceAndRetriesWhenHomeAssistantIsDown() {
        configure()
        server.stop(0)
        battery(60, true)
        battery(80, true)
        assertTrue(notifications().any { it.title() == "Charged to 80%: unplug now" })
        assertTrue(notifications().first { it.title().contains("unplug") }.body().startsWith("Couldn't reach Home Assistant"))
    }

    @Test fun switchesBackOnAtLowLevelAfterSwitchingOff() {
        configure().apply { resumeOn = true; resumeLevel = 30 }
        plugState = "on"
        battery(60, true)
        battery(80, true)              // switched off
        battery(80, false)             // phone sees the power go
        battery(31, false, 300)
        assertEquals(1, calls.size)
        battery(30, false, 20)
        assertTrue(calls.toString(), calls.any { it.startsWith("POST /api/services/homeassistant/turn_on") })
        assertEquals("on", plugState)
    }

    @Test fun switchesOnWhenHomeAndLow() {
        configure().apply { resumeOn = true; resumeLevel = 30; resumeAtHome = true }
        setWifi(true)
        plugState = "off"
        battery(35, false)
        assertTrue(calls.isEmpty())
        battery(29, false)
        assertTrue(calls.toString(), calls.any { it.startsWith("GET /api/states/switch.charger") })
        assertTrue(calls.toString(), calls.any { it.startsWith("POST /api/services/homeassistant/turn_on") })
        assertTrue(notifications().any { it.title() == "Battery at 29%: charger switched on" })
        // Plug already on: checks again later but doesn't switch it again.
        val before = calls.count { it.contains("turn_on") }
        battery(28, false, 15)
        assertEquals(before, calls.count { it.contains("turn_on") })
    }

    @Test fun doesNothingWhenAwayFromHome() {
        configure().apply { resumeOn = true; resumeLevel = 30; resumeAtHome = true }
        setWifi(false)
        battery(25, false)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test fun chargeToFullSkipsTheLimitUntilUnplugged() {
        configure()
        plugState = "on"
        battery(60, true)
        battery(80, true)              // switched off
        battery(80, false)
        ChargeControl.chargeToFull(ctx)
        assertEquals("on", plugState)
        battery(80, true)
        battery(90, true)
        assertEquals(1, calls.count { it.contains("turn_off") })
        battery(100, true)
        battery(100, false)            // unplugged: next charge stops at the limit again
        battery(70, false, 120)
        battery(70, true)
        battery(80, true)
        assertEquals(2, calls.count { it.contains("turn_off") })
    }

    @Test fun estimatesCapacityFromALongCharge() {
        configure(ha = false)
        val bm = shadowOf(ctx.getSystemService(BatteryManager::class.java))
        bm.setIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER, 1_200_000)   // 1,200 mAh at 30%
        battery(30, true)
        bm.setIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER, 3_400_000)   // 3,400 mAh at 85%
        battery(85, true, 60)
        battery(85, false)
        assertEquals(listOf(4000), Db.get(ctx).health().map { it.second })
    }

    @Test fun checkReportsThePlug() {
        configure()
        plugState = "off"
        val (ok, msg) = HomeAssistant.check(Settings(ctx))
        assertTrue(msg, ok)
        assertEquals("Connected. Found \"Phone charger\", which is off.", msg)
    }

    @Test fun checkExplainsABadEntity() {
        configure().apply { haEntity = "switch.wrong" }
        val (ok, msg) = HomeAssistant.check(Settings(ctx))
        assertTrue(!ok && msg.contains("check the address and the entity ID"))
    }
}
