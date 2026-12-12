package com.batterysleuth

import java.net.ServerSocket
import java.net.SocketException
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A tiny stand-in for Home Assistant's REST API on 127.0.0.1, enough for the charge limit:
 * GET /api/states/switch.charger, POST /api/services/homeassistant/turn_on|turn_off.
 * Records each request as "METHOD path body authorization".
 */
class FakeHomeAssistant {
    private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var plugState = "off"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (e: SocketException) { break }
                s.use { conn ->
                    val input = conn.getInputStream().bufferedReader()
                    val requestLine = input.readLine() ?: return@use
                    val (method, path) = requestLine.split(" ").let { it[0] to it[1] }
                    var length = 0
                    var auth = ""
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        val (k, v) = line.split(":", limit = 2).let { it[0].trim().lowercase() to it.getOrElse(1) { "" }.trim() }
                        if (k == "content-length") length = v.toInt()
                        if (k == "authorization") auth = v
                    }
                    val body = CharArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }
                    calls += "$method $path ${String(body)} $auth"
                    val reply = when {
                        path.endsWith("/turn_off") -> { plugState = "off"; "[]" }
                        path.endsWith("/turn_on") -> { plugState = "on"; "[]" }
                        path == "/api/states/switch.charger" ->
                            """{"state":"$plugState","attributes":{"friendly_name":"Phone charger"}}"""
                        else -> null
                    }
                    val bytes = (reply ?: "not found").toByteArray()
                    val out = conn.getOutputStream()
                    out.write(("HTTP/1.1 ${if (reply != null) "200 OK" else "404 Not Found"}\r\n" +
                        "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    out.write(bytes)
                    out.flush()
                }
            }
        }
    }

    fun stop() = socket.close()
}
