package com.dropidea.rootlite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

class AdbTest {

    private val keys = AdbCrypto.generate()

    // ---------- التشفير ----------

    @Test
    fun publicKeyStructIsWellFormed() {
        val s = AdbCrypto.publicKeyStruct(keys.n, keys.e)
        assertEquals(524, s.size)
        val b = ByteBuffer.wrap(s).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, b.int)
        val n0inv = b.int.toLong() and 0xffffffffL
        val mod = ByteArray(256).also { b.get(it) }
        val n = BigInteger(1, mod.reversedArray())
        assertEquals(keys.n, n)
        // n0inv * n[0] == -1 (mod 2^32)
        val n0 = keys.n.mod(BigInteger.ONE.shiftLeft(32)).toLong()
        assertEquals(0xffffffffL, (n0inv * n0) and 0xffffffffL)
        val rr = ByteArray(256).also { b.get(it) }
        val expectedRr = BigInteger.ONE.shiftLeft(2048).pow(2).mod(keys.n)
        assertEquals(expectedRr, BigInteger(1, rr.reversedArray()))
        assertEquals(65537, b.int)
    }

    @Test
    fun signatureVerifiesAsPkcs1Sha1DigestInfo() {
        val token = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val sig = AdbCrypto.signToken(keys, token)
        assertTrue(verifySignature(keys.n, keys.e, token, sig))
    }

    @Test
    fun base64MatchesJdk() {
        for (len in 0..40) {
            val data = ByteArray(len).also { SecureRandom().nextBytes(it) }
            assertEquals(java.util.Base64.getEncoder().encodeToString(data), AdbCrypto.base64(data))
        }
    }

    @Test
    fun keysSerializeRoundTrip() {
        val k2 = AdbCrypto.parse(AdbCrypto.serialize(keys))!!
        assertEquals(keys.n, k2.n)
        assertEquals(keys.d, k2.d)
    }

    // ---------- البروتوكول عبر adbd وهمي ----------

    @Test
    fun connectAuthorizeAndRunShell() {
        val fake = FakeAdbd()
        fake.start()

        // الاتصال الأول: مفتاح جديد (توقيع مرفوض ثم إرسال المفتاح العام)
        AdbConnection("127.0.0.1", fake.port, keys).use { c ->
            c.connect(5000)
            val r = c.shell("echo hello")
            assertEquals(0, r.code)
            assertEquals("hello\nworld", r.out)
        }
        assertEquals(1, fake.publicKeysReceived)

        // الاتصال الثاني: المفتاح معروف، يُقبل التوقيع مباشرة
        AdbConnection("127.0.0.1", fake.port, keys).use { c ->
            c.connect(5000)
            val r = c.shell("fail now")
            assertEquals(3, r.code)
        }
        assertEquals(1, fake.publicKeysReceived)
        assertEquals(1, fake.signaturesAccepted)
        fake.close()
    }

    // ---------- أدوات الاختبار ----------

    private fun verifySignature(n: BigInteger, e: BigInteger, token: ByteArray, sig: ByteArray): Boolean {
        val em = BigInteger(1, sig).modPow(e, n).toByteArray()
        val padded = ByteArray(256)
        System.arraycopy(em, maxOf(0, em.size - 256), padded, 256 - minOf(256, em.size), minOf(256, em.size))
        val prefix = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        val t = prefix + token
        if (padded[0] != 0.toByte() || padded[1] != 1.toByte()) return false
        val sep = 256 - t.size - 1
        for (i in 2 until sep) if (padded[i] != 0xFF.toByte()) return false
        if (padded[sep] != 0.toByte()) return false
        return padded.copyOfRange(sep + 1, 256).contentEquals(t)
    }

    private class Pkt(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    private inner class FakeAdbd : Thread() {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        @Volatile var publicKeysReceived = 0
        @Volatile var signaturesAccepted = 0
        private val authorized = mutableListOf<Pair<BigInteger, BigInteger>>()

        override fun run() {
            try {
                while (true) {
                    val s = server.accept()
                    try { handle(s) } catch (e: Exception) { /* العميل أغلق */ } finally { s.close() }
                }
            } catch (e: Exception) { /* السيرفر أُغلق */ }
        }

        fun close() { server.close() }

        private fun write(s: Socket, cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
            var sum = 0
            for (b in data) sum += b.toInt() and 0xff
            val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(sum).putInt(cmd.inv())
            s.getOutputStream().write(h.array() + data)
            s.getOutputStream().flush()
        }

        private fun read(s: Socket): Pkt {
            val inp = s.getInputStream()
            val hdr = ByteArray(24)
            var off = 0
            while (off < 24) { val n = inp.read(hdr, off, 24 - off); if (n < 0) throw java.io.EOFException(); off += n }
            val h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = h.int; val a0 = h.int; val a1 = h.int; val len = h.int; val crc = h.int; val magic = h.int
            check(magic == cmd.inv()) { "magic" }
            val data = ByteArray(len)
            off = 0
            while (off < len) { val n = inp.read(data, off, len - off); if (n < 0) throw java.io.EOFException(); off += n }
            check(crc == data.sumOf { it.toInt() and 0xff }) { "checksum" }
            return Pkt(cmd, a0, a1, data)
        }

        private fun handle(s: Socket) {
            val cnxn = read(s)
            check(cnxn.cmd == AdbConnection.A_CNXN)
            var token = ByteArray(20).also { SecureRandom().nextBytes(it) }
            write(s, AdbConnection.A_AUTH, 1, 0, token)
            while (true) {
                val p = read(s)
                check(p.cmd == AdbConnection.A_AUTH)
                if (p.a0 == 2) {
                    if (authorized.any { verifySignature(it.first, it.second, token, p.data) }) {
                        signaturesAccepted++
                        break
                    }
                    token = ByteArray(20).also { SecureRandom().nextBytes(it) }
                    write(s, AdbConnection.A_AUTH, 1, 0, token)
                } else {
                    check(p.a0 == 3)
                    val text = String(p.data, Charsets.US_ASCII)
                    check(text.endsWith("\u0000"))
                    val raw = java.util.Base64.getDecoder().decode(text.substringBefore(' '))
                    val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                    check(b.int == 64); b.int
                    val mod = ByteArray(256).also { b.get(it) }
                    b.position(b.position() + 256)
                    val e = b.int
                    authorized.add(BigInteger(1, mod.reversedArray()) to BigInteger.valueOf(e.toLong()))
                    publicKeysReceived++
                    break
                }
            }
            write(s, AdbConnection.A_CNXN, AdbConnection.VERSION, AdbConnection.MAX_DATA, "device::\u0000".toByteArray())

            val open = read(s)
            check(open.cmd == AdbConnection.A_OPEN)
            val cmd = String(open.data, Charsets.UTF_8)
            check(cmd.startsWith("shell:") && cmd.contains("__RC:"))
            val rc = if (cmd.contains("fail")) 3 else 0
            val remote = 7
            write(s, AdbConnection.A_OKAY, remote, open.a0)
            write(s, AdbConnection.A_WRTE, remote, open.a0, "hello\r\nworld\r\n__RC:$rc\r\n".toByteArray())
            val ack = read(s)
            check(ack.cmd == AdbConnection.A_OKAY)
            write(s, AdbConnection.A_CLSE, remote, open.a0)
        }
    }
}
