package com.orbit.drive

import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

/**
 * Android's own debugging connection (ADB), from the unit to itself. With it Orbit gives itself, once and with the user's approval
 * on the screen, the few permissions that otherwise need a computer. Only the fixed commands in Takeover.kt are ever sent.
 */
class Adb(port: Int, private val key: RSAPrivateCrtKey, private val approveMs: Int = 60_000) : Closeable {
    private val socket = Socket()
    private val input: DataInputStream
    private var streams = 0

    private class Msg(val cmd: Int, val a: Int, val b: Int, val data: ByteArray)

    init {
        try {
            socket.connect(InetSocketAddress("127.0.0.1", port), 4000)
            socket.soTimeout = 15_000
            input = DataInputStream(socket.getInputStream().buffered())
            hello()
        } catch (e: Exception) { try { socket.close() } catch (x: Exception) {}; throw e }
    }

    private fun hello() {
        send(CNXN, 0x01000000, 4096, "host::\u0000".toByteArray())
        var step = 0
        while (true) {
            val m = read()
            when (m.cmd) {
                CNXN -> { socket.soTimeout = 15_000; return }
                AUTH -> when (step++) {
                    // a key the unit already trusts is enough; else it asks the user on the screen
                    0 -> send(AUTH, 2, 0, sign(key, m.data))
                    1 -> { socket.soTimeout = approveMs; send(AUTH, 3, 0, (publicKey(key) + " orbit@unit\u0000").toByteArray()) }
                    else -> throw IOException("not approved")
                }
                STLS -> throw IOException("needs pairing")
                else -> {}
            }
        }
    }

    /** Runs one command and returns what it printed. */
    fun shell(command: String): String {
        val id = ++streams
        send(OPEN, id, 0, "shell:$command\u0000".toByteArray())
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val m = read()
            if (m.b != id) continue
            when (m.cmd) {
                WRTE -> { if (out.size() < 200_000) out.write(m.data); send(OKAY, id, m.a, ByteArray(0)) }
                CLSE -> { if (m.a != 0) send(CLSE, id, m.a, ByteArray(0)); return out.toString("UTF-8").trim() }
            }
        }
    }

    override fun close() { try { socket.close() } catch (e: Exception) {} }

    private fun send(cmd: Int, a: Int, b: Int, data: ByteArray) {
        val h = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd).putInt(a).putInt(b).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(cmd.inv()).put(data)
        socket.getOutputStream().apply { write(h.array()); flush() }
    }

    private fun read(): Msg {
        val h = ByteArray(24)
        input.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val x = b.int; val y = b.int; val n = b.int
        if (n < 0 || n > 1_048_576 || b.getInt(20) != cmd.inv()) throw IOException("not adb")
        return Msg(cmd, x, y, ByteArray(n).also { input.readFully(it) })
    }

    companion object {
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val CLSE = 0x45534c43
        private const val WRTE = 0x45545257
        private const val STLS = 0x534c5453
        private val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        /** Orbit's own key, made on this unit and kept in Orbit's private folder. */
        fun key(file: File): RSAPrivateCrtKey {
            if (file.exists()) try {
                return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(file.readBytes())) as RSAPrivateCrtKey
            } catch (e: Exception) { file.delete() }
            val k = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private as RSAPrivateCrtKey
            file.writeBytes(k.encoded)
            return k
        }

        /** The unit sends 20 random bytes and wants them signed as if they were a SHA-1 digest. */
        fun sign(k: RSAPrivateCrtKey, token: ByteArray): ByteArray {
            val tail = SHA1_PREFIX + token
            val block = ByteArray(256) { 0xFF.toByte() }
            block[0] = 0
            block[1] = 1
            block[255 - tail.size] = 0
            tail.copyInto(block, 256 - tail.size)
            return Cipher.getInstance("RSA/ECB/NoPadding").run { init(Cipher.ENCRYPT_MODE, k); doFinal(block) }
        }

        /** The public key in Android's own layout: word count, -1/n mod 2^32, n, R^2 mod n, exponent; all little-endian. */
        fun publicKey(k: RSAPrivateCrtKey): String {
            val n = k.modulus
            val word = BigInteger.ONE.shiftLeft(32)
            fun le(v: BigInteger): ByteArray {
                val big = v.toByteArray()
                return ByteArray(256) { i -> if (i < big.size) big[big.size - 1 - i] else 0 }
            }
            val b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(64).putInt(word.subtract(n.mod(word).modInverse(word)).toInt())
            b.put(le(n)).put(le(BigInteger.ONE.shiftLeft(4096).mod(n))).putInt(k.publicExponent.toInt())
            return Base64.getEncoder().encodeToString(b.array())
        }
    }
}