package com.batterysleuth

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException

/**
 * Talks to Home Assistant's REST API on your network (or your remote URL) to switch the
 * charger's smart plug. Uses homeassistant.turn_on/turn_off, so it works with switch.*,
 * light.* and input_boolean.* entities.
 */
object HomeAssistant {

    private fun base(s: Settings): String {
        val u = s.haUrl.trim().trimEnd('/')
        return if (u.startsWith("http://") || u.startsWith("https://")) u else "http://$u"
    }

    private fun open(s: Settings, path: String, method: String): HttpURLConnection =
        (URL(base(s) + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Authorization", "Bearer ${s.haToken.trim()}")
            setRequestProperty("Content-Type", "application/json")
        }

    private fun explain(code: Int): String = when (code) {
        401, 403 -> "the access token was refused"
        404 -> "not found: check the address and the entity ID"
        400 -> "Home Assistant rejected the request: check the entity ID"
        else -> "Home Assistant replied with error $code"
    }

    private fun failure(e: Exception): String = e.message ?: e.javaClass.simpleName

    /** Switches the plug on or off. Returns null on success, or a reason it failed. */
    fun turn(s: Settings, on: Boolean): String? = try {
        val c = open(s, "/api/services/homeassistant/" + if (on) "turn_on" else "turn_off", "POST")
        c.doOutput = true
        c.outputStream.use { it.write(JSONObject().put("entity_id", s.haEntity.trim()).toString().toByteArray()) }
        val code = c.responseCode
        c.disconnect()
        if (code in 200..299) null else explain(code)
    } catch (e: UnknownHostException) {
        "couldn't find that address (are you on your home Wi-Fi?)"
    } catch (e: Exception) {
        failure(e)
    }

    /** The entity's state ("on", "off", ...), or null if Home Assistant can't be reached. */
    fun state(s: Settings): String? = try {
        val c = open(s, "/api/states/${s.haEntity.trim()}", "GET")
        val code = c.responseCode
        val st = if (code in 200..299) {
            JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("state", "")
        } else null
        c.disconnect()
        st
    } catch (e: Exception) {
        null
    }

    /** Checks the connection and entity. Returns (ok, message for the user). */
    fun check(s: Settings): Pair<Boolean, String> = try {
        val entity = s.haEntity.trim()
        val c = open(s, "/api/states/$entity", "GET")
        val code = c.responseCode
        if (code in 200..299) {
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            c.disconnect()
            val name = json.optJSONObject("attributes")?.optString("friendly_name")?.takeIf { it.isNotBlank() } ?: entity
            true to "Connected. Found \"$name\", which is ${json.optString("state", "unknown")}."
        } else {
            c.disconnect()
            false to "Couldn't connect: ${explain(code)}."
        }
    } catch (e: UnknownHostException) {
        false to "Couldn't find that address. Check it, and that you're on your home Wi-Fi."
    } catch (e: Exception) {
        false to "Couldn't connect: ${e.message ?: e.javaClass.simpleName}."
    }
}
