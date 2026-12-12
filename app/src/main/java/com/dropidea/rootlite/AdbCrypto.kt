package com.dropidea.rootlite

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey

/** تشفير مصادقة ADB: توليد مفتاح RSA وتوقيع التحدي وترميز المفتاح العام بصيغة adb. */
object AdbCrypto {

    class Keys(val n: BigInteger, val e: BigInteger, val d: BigInteger)

    private const val KEY_BYTES = 256 // RSA 2048

    // بادئة DigestInfo الخاصة بـ SHA-1 (adb يوقّع التحدي كأنه ناتج SHA-1 جاهز)
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    fun generate(): Keys {
        val g = KeyPairGenerator.getInstance("RSA")
        g.initialize(2048)
        val kp = g.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val priv = kp.private as RSAPrivateKey
        return Keys(pub.modulus, pub.publicExponent, priv.privateExponent)
    }

    fun serialize(k: Keys): String =
        k.n.toString(16) + "\n" + k.e.toString(16) + "\n" + k.d.toString(16)

    fun parse(text: String): Keys? = try {
        val l = text.trim().lines()
        if (l.size < 3) null
        else Keys(BigInteger(l[0].trim(), 16), BigInteger(l[1].trim(), 16), BigInteger(l[2].trim(), 16))
    } catch (e: Exception) {
        null
    }

    /** يحوّل عددًا كبيرًا إلى بايتات little-endian بطول ثابت. */
    fun toLittleEndian(v: BigInteger, size: Int): ByteArray {
        val be = v.toByteArray()
        val out = ByteArray(size)
        var i = be.size - 1
        var j = 0
        while (i >= 0 && j < size) {
            out[j] = be[i]
            i--
            j++
        }
        return out
    }

    /** بنية RSAPublicKey الخاصة بـ adb (android_pubkey). */
    fun publicKeyStruct(n: BigInteger, e: BigInteger): ByteArray {
        val two32 = BigInteger.ONE.shiftLeft(32)
        val n0 = n.mod(two32)
        val n0inv = n0.modInverse(two32).negate().mod(two32) // -(n0^-1) mod 2^32
        val rr = BigInteger.ONE.shiftLeft(KEY_BYTES * 8).pow(2).mod(n) // (2^2048)^2 mod n

        val buf = ByteBuffer.allocate(4 + 4 + KEY_BYTES + KEY_BYTES + 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(KEY_BYTES / 4)
        buf.putInt(n0inv.toLong().toInt())
        buf.put(toLittleEndian(n, KEY_BYTES))
        buf.put(toLittleEndian(rr, KEY_BYTES))
        buf.putInt(e.toInt())
        return buf.array()
    }

    /** النص الذي يُرسل في AUTH من النوع RSAPUBLICKEY: base64 + اسم + NUL. */
    fun publicKeyText(k: Keys, name: String): ByteArray =
        (base64(publicKeyStruct(k.n, k.e)) + " " + name + "\u0000").toByteArray(Charsets.US_ASCII)

    /** يوقّع تحدي adb (20 بايت) بتوقيع PKCS#1 v1.5 بدون إعادة هاش. */
    fun signToken(k: Keys, token: ByteArray): ByteArray {
        val t = SHA1_DIGEST_INFO + token
        val em = ByteArray(KEY_BYTES)
        em[0] = 0x00
        em[1] = 0x01
        val padEnd = KEY_BYTES - t.size - 1
        for (i in 2 until padEnd) em[i] = 0xFF.toByte()
        em[padEnd] = 0x00
        System.arraycopy(t, 0, em, padEnd + 1, t.size)

        val sig = BigInteger(1, em).modPow(k.d, k.n)
        val be = sig.toByteArray()
        val out = ByteArray(KEY_BYTES)
        // نملأ من اليمين (big-endian) مع إسقاط بايت الإشارة إن وُجد
        var i = be.size - 1
        var j = KEY_BYTES - 1
        while (i >= 0 && j >= 0) {
            out[j] = be[i]
            i--
            j--
        }
        return out
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun base64(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xff
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else -1
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else -1
            sb.append(B64[b0 shr 2])
            sb.append(B64[((b0 and 3) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            sb.append(if (b1 >= 0) B64[((b1 and 15) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
            sb.append(if (b2 >= 0) B64[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }
}
