package com.orbit.drive

import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * A tiny web page the phone opens over the same Wi-Fi (or the phone's hotspot) to hand its contacts file to the unit.
 * It runs only while the contacts screen asks for it. It can do two things: show that page, and take one file together with
 * the code shown on the car's screen. Ten wrong codes close it. No Android in here, so it is tested on the computer.
 */
class ShareServer(private val code: String, private val page: () -> String, private val onFile: (String) -> Int) {
    private val maxBytes = 20_000_000L
    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    private var wrong = 0

    /** Starts listening (port 0: any free one; host: only on that address) and returns the port. */
    fun start(port: Int, host: String? = null): Int {
        val ss = ServerSocket(port, 16, host?.let { InetAddress.getByName(it) })
        socket = ss
        Thread {
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (e: Exception) { break }
                try { pool.execute { c.use { try { serve(it) } catch (e: Exception) {} } } } catch (e: Exception) { try { c.close() } catch (e2: Exception) {} }
            }
        }.apply { isDaemon = true }.start()
        return ss.localPort
    }

    fun stop() {
        try { socket?.close() } catch (e: Exception) {}
        pool.shutdown()
    }

    private fun serve(c: Socket) {
        c.soTimeout = 15_000
        val ins = c.getInputStream().buffered()
        val first = line(ins).split(' ')
        if (first.size < 2) return
        var length = 0L
        for (i in 0 until 100) {
            val h = line(ins)
            if (h.isEmpty()) break
            if (h.startsWith("content-length:", true)) length = h.substringAfter(':').trim().toLongOrNull() ?: 0L
        }
        val path = first[1].substringBefore('?')
        when {
            first[0] == "GET" && path == "/" -> reply(c, 200, "text/html", page())
            first[0] == "POST" && path == "/up" -> {
                if (length !in 1..maxBytes) { reply(c, 413, "text/plain", "size"); return }
                val given = first[1].substringAfter("code=", "").substringBefore('&')
                if (!allowed(given)) {
                    // take the file in and drop it: closing early would show the phone a network error instead of "wrong code"
                    var left = length
                    val bin = ByteArray(65536)
                    while (left > 0) { val k = ins.read(bin, 0, minOf(left, 65536L).toInt()); if (k < 0) break; left -= k }
                    reply(c, 403, "text/plain", "code"); return
                }
                val body = ByteArray(length.toInt())
                var n = 0
                while (n < body.size) { val k = ins.read(body, n, body.size - n); if (k < 0) return; n += k }
                reply(c, 200, "text/plain", onFile(String(body, Charsets.UTF_8)).toString())
            }
            else -> reply(c, 404, "text/plain", "not found")
        }
    }

    @Synchronized private fun allowed(given: String): Boolean {
        if (wrong >= 10) return false
        if (given == code) return true
        wrong++
        return false
    }

    /** One header line, without its line end; never longer than 4 KB. */
    private fun line(ins: InputStream): String {
        val b = StringBuilder()
        while (b.length < 4096) {
            val ch = ins.read()
            if (ch < 0 || ch == '\n'.code) break
            if (ch != '\r'.code) b.append(ch.toChar())
        }
        return b.toString()
    }

    private fun reply(c: Socket, status: Int, type: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        val out = c.getOutputStream()
        out.write("HTTP/1.1 $status OK\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b)
        out.flush()
    }
}
