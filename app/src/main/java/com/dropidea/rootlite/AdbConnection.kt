package com.dropidea.rootlite

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * عميل ADB مبسّط مدمج في التطبيق (بدون أي تطبيق خارجي).
 * يتصل بـ adbd على نفس الهاتف (127.0.0.1) ويشغّل أوامر shell بصلاحيات shell.
 * يستعمل خدمة "shell:" القديمة (v1) فيعمل على أندرويد 4 فما فوق.
 */
class AdbConnection(
    private val host: String,
    private val port: Int,
    private val keys: AdbCrypto.Keys,
    private val deviceName: String = "rootlite@android"
) : Closeable {

    internal class Packet(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    companion object {
        internal const val A_CNXN = 0x4e584e43
        internal const val A_AUTH = 0x48545541
        internal const val A_OPEN = 0x4e45504f
        internal const val A_OKAY = 0x59414b4f
        internal const val A_CLSE = 0x45534c43
        internal const val A_WRTE = 0x45545257
        internal const val VERSION = 0x01000000
        internal const val MAX_DATA = 4096
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
    }

    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var nextLocalId = 1

    /** يتصل ويصادق. أول مرة يظهر على الهاتف مربع «السماح بتصحيح USB؟». */
    fun connect(firstReplyTimeoutMs: Int = 10_000, authTimeoutMs: Int = 120_000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), 4000)
        s.soTimeout = firstReplyTimeoutMs
        socket = s
        input = s.getInputStream()
        output = s.getOutputStream()

        send(A_CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray(Charsets.US_ASCII))
        var p = recv()
        var sentSignature = false
        var sentKey = false
        while (p.cmd == A_AUTH) {
            if (p.arg0 != AUTH_TOKEN) throw IOException("رد مصادقة غير متوقع")
            when {
                !sentSignature -> {
                    send(A_AUTH, AUTH_SIGNATURE, 0, AdbCrypto.signToken(keys, p.data))
                    sentSignature = true
                }
                !sentKey -> {
                    send(A_AUTH, AUTH_RSAPUBLICKEY, 0, AdbCrypto.publicKeyText(keys, deviceName))
                    sentKey = true
                    s.soTimeout = authTimeoutMs // ننتظر موافقة المستخدم على نافذة الهاتف
                }
                else -> throw IOException("رفض الهاتف الاتصال (لم تُمنح الموافقة)")
            }
            p = recv()
        }
        if (p.cmd != A_CNXN) throw IOException("رد غير متوقع من adbd")
        s.soTimeout = 600_000
    }

    /** يشغّل أمر shell ويعيد الناتج (stdout+stderr مدموجان) ورمز الخروج. */
    @Synchronized
    fun shell(cmd: String): ShellResult {
        val local = nextLocalId++
        val wrapped = cmd + "\necho __RC:\$?"
        val payload = ("shell:" + wrapped + "\u0000").toByteArray(Charsets.UTF_8)
        if (payload.size > MAX_DATA) {
            throw IllegalArgumentException("الأمر طويل جدًا (أكثر من $MAX_DATA بايت)")
        }
        send(A_OPEN, local, 0, payload)

        val bos = ByteArrayOutputStream()
        var remote = 0
        var opened = false
        loop@ while (true) {
            val p = recv()
            if (p.arg1 != local) continue
            when (p.cmd) {
                A_OKAY -> {
                    remote = p.arg0
                    opened = true
                }
                A_WRTE -> {
                    bos.write(p.data)
                    send(A_OKAY, local, p.arg0)
                }
                A_CLSE -> {
                    if (!opened) throw IOException("رفض الهاتف تنفيذ الأمر")
                    break@loop
                }
            }
        }

        var text = bos.toString("UTF-8").replace("\r\n", "\n")
        val idx = text.lastIndexOf("__RC:")
        var code = -1
        if (idx >= 0) {
            code = text.substring(idx + 5).trim().toIntOrNull() ?: -1
            text = text.substring(0, idx)
        }
        return ShellResult(code, text.trim(), "")
    }

    private fun send(cmd: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val out = output ?: throw IOException("غير متصل")
        var sum = 0
        for (b in data) sum += b.toInt() and 0xff
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size).putInt(sum).putInt(cmd.inv())
        out.write(h.array())
        if (data.isNotEmpty()) out.write(data)
        out.flush()
    }

    private fun recv(): Packet {
        val inp = input ?: throw IOException("غير متصل")
        val hdr = ByteArray(24)
        readFully(inp, hdr)
        val h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = h.int
        val arg0 = h.int
        val arg1 = h.int
        val len = h.int
        h.int // checksum
        val magic = h.int
        if (magic != cmd.inv() || len < 0 || len > 1024 * 1024) throw IOException("حزمة ADB غير صالحة")
        val data = ByteArray(len)
        if (len > 0) readFully(inp, data)
        return Packet(cmd, arg0, arg1, data)
    }

    private fun readFully(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) throw EOFException("انقطع الاتصال")
            off += n
        }
    }

    override fun close() {
        try { socket?.close() } catch (e: Exception) { }
        socket = null
        input = null
        output = null
    }
}
