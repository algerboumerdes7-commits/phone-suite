package com.dropidea.rootlite

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

data class ShellResult(val code: Int, val out: String, val err: String) {
    val ok: Boolean get() = code == 0
}

/** حالة الاتصال التي تراقبها الواجهة. */
object ConnState {
    var connected by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var status by mutableStateOf("غير متصل")
    var port by mutableStateOf(5555)
}

/** ينفّذ أوامر بصلاحيات shell عبر عميل ADB المدمج، صامتًا وفي الخلفية. */
object Shell {
    private var appContext: Context? = null
    private var conn: AdbConnection? = null
    private val lock = Any()

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        val saved = ctx.getSharedPreferences("rootlite", Context.MODE_PRIVATE).getInt("port", 5555)
        ConnState.port = saved
    }

    private fun loadKeys(ctx: Context): AdbCrypto.Keys {
        val f = File(ctx.filesDir, "adbkey")
        if (f.exists()) AdbCrypto.parse(f.readText())?.let { return it }
        val k = AdbCrypto.generate()
        f.writeText(AdbCrypto.serialize(k))
        return k
    }

    /** يصف الخطأ بنص مفهوم يتضمن السبب الحقيقي. */
    private fun describe(e: Throwable): String = when (e) {
        is ConnectException ->
            "تعذّر الاتصال بالمنفذ ${ConnState.port}. شغّل من الحاسوب: ${iso("adb tcpip ${ConnState.port}")}"
        is SocketTimeoutException ->
            "انتهت المهلة: الهاتف لم يردّ. أعد المحاولة، أو أعد تشغيل الوضع بـ ${iso("adb tcpip ${ConnState.port}")}"
        else -> "${e.javaClass.simpleName}: ${e.message ?: ""}"
    }

    /** اتصال فعلي (يرمي استثناء عند الفشل). */
    private fun doConnect(ctx: Context) {
        synchronized(lock) {
            conn?.close()
            conn = null
            val port = ConnState.port
            ctx.getSharedPreferences("rootlite", Context.MODE_PRIVATE).edit().putInt("port", port).apply()
            val c = AdbConnection("127.0.0.1", port, loadKeys(ctx))
            try {
                c.connect()
            } catch (e: Throwable) {
                c.close()
                throw e
            }
            conn = c
        }
    }

    /** يتصل بـ adbd على 127.0.0.1. يعيد true عند النجاح. */
    suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext false
        if (ConnState.busy) return@withContext false
        ConnState.busy = true
        ConnState.status = "جارٍ الاتصال... إن ظهر مربع «السماح بتصحيح USB» فاختر السماح دائمًا"
        try {
            doConnect(ctx)
            ConnState.connected = true
            ConnState.status = "متصل"
            true
        } catch (e: Throwable) {
            ConnState.connected = false
            ConnState.status = describe(e)
            false
        } finally {
            ConnState.busy = false
        }
    }

    suspend fun autoConnect() {
        if (!ConnState.connected && !ConnState.busy) connect()
    }

    suspend fun run(cmd: String): ShellResult = withContext(Dispatchers.IO) {
        val ctx = appContext
        var cause = ""
        for (attempt in 0..1) {
            var c = synchronized(lock) { conn }
            if (c == null) {
                // لا اتصال حاليًا: حاول الاتصال تلقائيًا مرة واحدة
                if (ctx == null || ConnState.busy) {
                    return@withContext ShellResult(-1, "", "غير متصل: اتصل أولًا من أعلى الشاشة")
                }
                try {
                    doConnect(ctx)
                    ConnState.connected = true
                    ConnState.status = "متصل"
                    c = synchronized(lock) { conn }
                } catch (t: Throwable) {
                    ConnState.connected = false
                    ConnState.status = describe(t)
                    return@withContext ShellResult(-1, "", "غير متصل. " + describe(t))
                }
            }
            val live = c ?: break
            try {
                return@withContext live.shell(cmd)
            } catch (e: IOException) {
                cause = describe(e)
                synchronized(lock) { if (conn === live) conn = null }
                live.close()
                ConnState.connected = false
                ConnState.status = "انقطع الاتصال ($cause)، جارٍ إعادة الاتصال..."
                // المحاولة التالية في الحلقة تعيد الاتصال ثم تنفّذ الأمر مرة أخرى
            } catch (e: Throwable) {
                return@withContext ShellResult(-1, "", e.message ?: e.toString())
            }
        }
        ConnState.status = "انقطع الاتصال: $cause"
        ShellResult(-1, "", "انقطع الاتصال ($cause)")
    }

    // أدوات pm القديمة قد تعيد رمز 0 مع طباعة Failure/Exception، فنعدّها فشلًا
    private val TEXT_FAILURE = Regex("(^|\\n)(Failure|Error|Exception|java\\.lang\\.)")

    /** نتيجة مختصرة مقروءة للمستخدم. */
    suspend fun summary(cmd: String): String {
        val r = run(cmd)
        val text = if (r.ok) r.out else r.err.ifEmpty { r.out }
        val ok = r.ok && !TEXT_FAILURE.containsMatchIn(r.out)
        return if (ok) "✓ ${text.ifEmpty { "تم" }}" else "✗ $text"
    }

    /** يكتب نصًا في ملف على الهاتف على دفعات (الأمر الواحد محدود الطول). */
    suspend fun writeFile(path: String, text: String): String {
        if (!Regex("^/[A-Za-z0-9_./-]+$").matches(path)) return "✗ مسار غير صالح"
        val dir = path.substringBeforeLast('/')
        val first = summary("mkdir -p $dir && : > $path")
        if (!first.startsWith("✓")) return first
        val lines = text.lines().filter { it.isNotBlank() }
        for (chunk in lines.chunked(25)) {
            val c = chunk.joinToString("; ") { "echo '" + it.replace("'", "") + "' >> " + path }
            val r = summary(c)
            if (!r.startsWith("✓")) return r
        }
        return "✓ حُفظت ${lines.size} سطرًا في $path"
    }
}
