package com.orbit.drive

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.concurrent.thread

/** Orbit's connection against a stand-in for the unit's debugging service, written from the published protocol. */
class AdbTest {
    private fun cmd(s: String) = ByteBuffer.wrap(s.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
    private class M(val c: Int, val a: Int, val b: Int, val d: ByteArray)

    private inner class Unit1(val trusted: BigInteger?, val approve: Boolean = true, val tls: Boolean = false) {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val ran = mutableListOf<String>()
        @Volatile var learned: BigInteger? = null
        @Volatile var signedOk = false

        private fun put(s: Socket, c: String, a: Int, b: Int, d: ByteArray) {
            val h = ByteBuffer.allocate(24 + d.size).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(cmd(c)).putInt(a).putInt(b).putInt(d.size).putInt(d.sumOf { it.toInt() and 255 }).putInt(cmd(c).inv()).put(d)
            s.getOutputStream().write(h.array())
        }
        private fun get(i: DataInputStream): M {
            val h = ByteArray(24); i.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val c = b.int; val x = b.int; val y = b.int; val n = b.int; val sum = b.int
            assertEquals(c.inv(), b.int)
            val d = ByteArray(n); i.readFully(d)
            assertEquals(sum, d.sumOf { it.toInt() and 255 })
            return M(c, x, y, d)
        }
        val worker = thread(isDaemon = true) {
            try { server.accept().use { s ->
                val i = DataInputStream(s.getInputStream())
                assertEquals(cmd("CNXN"), get(i).c)
                if (tls) { put(s, "STLS", 0x01000000, 0, ByteArray(0)); return@use }
                val token = ByteArray(20) { (it * 7).toByte() }
                put(s, "AUTH", 1, 0, token)
                val sig = get(i)
                assertEquals(2, sig.a)
                if (trusted != null) {
                    val open = BigInteger(1, sig.d).modPow(BigInteger.valueOf(65537), trusted).toByteArray()
                    signedOk = open.size == 255 && open[0].toInt() == 1 && open.takeLast(20) == token.toList() && open[open.size - 36].toInt() == 0
                }
                if (!signedOk) {
                    put(s, "AUTH", 1, 0, token)
                    val pub = get(i)
                    assertEquals(3, pub.a)
                    val k = ByteBuffer.wrap(Base64.getDecoder().decode(String(pub.d).substringBefore(' '))).order(ByteOrder.LITTLE_ENDIAN)
                    assertEquals(524, k.capacity()); assertEquals(64, k.int)
                    val inv = k.int
                    val n = BigInteger(1, ByteArray(256).also { k.get(it) }.reversedArray())
                    val rr = BigInteger(1, ByteArray(256).also { k.get(it) }.reversedArray())
                    assertEquals(65537, k.int)
                    assertEquals(-1, inv * n.toInt())
                    assertEquals(BigInteger.TWO.pow(4096).mod(n), rr)
                    learned = n
                    if (!approve) return@use
                }
                put(s, "CNXN", 0x01000000, 4096, "device::".toByteArray())
                while (true) {
                    val o = get(i)
                    if (o.c != cmd("OPEN")) continue
                    val line = String(o.d).trimEnd('\u0000').removePrefix("shell:")
                    ran += line
                    put(s, "OKAY", 9, o.a, ByteArray(0))
                    put(s, "WRTE", 9, o.a, "ran ".toByteArray())
                    assertEquals(cmd("OKAY"), get(i).c)
                    put(s, "WRTE", 9, o.a, "$line\n".toByteArray())
                    assertEquals(cmd("OKAY"), get(i).c)
                    put(s, "CLSE", 9, o.a, ByteArray(0))
                }
            } } catch (e: java.io.EOFException) {} catch (e: java.net.SocketException) {}
        }
    }

    private val file = java.io.File.createTempFile("orbit", "key").apply { delete(); deleteOnExit() }

    @Test fun firstTimeAsksThenKnows() {
        val k = Adb.key(file)
        assertEquals("the same key is used again", k.modulus, Adb.key(file).modulus)
        val u = Unit1(null)
        Adb(u.server.localPort, k).use { a ->
            assertEquals("ran id", a.shell("id"))
            assertEquals("ran getprop x", a.shell("getprop x"))
        }
        assertEquals(k.modulus, u.learned)
        assertEquals(listOf("id", "getprop x"), u.ran)
        val again = Unit1(k.modulus)
        Adb(again.server.localPort, k).use { assertEquals("ran id", it.shell("id")) }
        assertTrue(again.signedOk)
        assertNull(again.learned)
    }

    @Test fun refusalsEndWithAnError() {
        val k = Adb.key(file)
        assertThrows(java.io.IOException::class.java) { Adb(Unit1(null, approve = false).server.localPort, k) }
        val e = assertThrows(java.io.IOException::class.java) { Adb(Unit1(null, tls = true).server.localPort, k) }
        assertEquals("needs pairing", e.message)
        val closed = ServerSocket(0).use { it.localPort }
        assertThrows(java.io.IOException::class.java) { Adb(closed, k) }
    }
}