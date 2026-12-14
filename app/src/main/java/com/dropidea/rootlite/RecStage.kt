package com.dropidea.rootlite

import android.content.Context
import kotlinx.coroutines.runBlocking

/**
 * Android 11+ hides /sdcard/Android/data and /sdcard/Android/media from apps, but the adb shell user still
 * reads them. This copies the pictures found there (app image caches: WhatsApp, Telegram, Chrome ...)
 * into /sdcard/RootLite/.rec, a folder the recovery scan can read like any other.
 * Nothing is deleted from the original folders.
 */
object RecStage {
    private const val SH = "/data/local/tmp/rl_stage.sh"
    private const val DONE = "/data/local/tmp/rl_stage.done"
    private const val MAX_WAIT_MS = 150_000L

    // no single quotes anywhere: Shell.writeFile strips them
    private val SCRIPT = """
D=/sdcard/RootLite/.rec
rm -f $DONE
rm -rf ${'$'}D
mkdir -p ${'$'}D
n=0
find /sdcard/Android/data /sdcard/Android/media -type f -size +8k 2>/dev/null | while read -r f; do
case "${'$'}f" in *.apk|*.mp4|*.mp3|*.so|*.dex|*.odex|*.vdex|*.art|*.zip|*.db|*.log|*.json|*.xml) continue;; esac
s=${'$'}(stat -c %s "${'$'}f" 2>/dev/null)
[ -n "${'$'}s" ] && [ "${'$'}s" -gt 20971520 ] && continue
h=${'$'}(head -c 4 "${'$'}f" 2>/dev/null | od -An -tx1 | tr -d " ")
case "${'$'}h" in ffd8ff*|89504e47|47494638|52494646) ;; *) continue;; esac
t=${'$'}D${'$'}{f#/sdcard}
mkdir -p "${'$'}{t%/*}"
cat "${'$'}f" > "${'$'}t.part" 2>/dev/null && mv "${'$'}t.part" "${'$'}t"
n=${'$'}((n+1))
[ ${'$'}n -ge 3000 ] && break
done
echo done > $DONE
""".trimIndent()

    /** Returns a note for the user ("" when everything went fine). Blocks until the copy ends or times out. */
    @JvmStatic
    fun run(ctx: Context, cancelled: () -> Boolean): String {
        if (android.os.Build.VERSION.SDK_INT < 30) return ""
        Shell.init(ctx)
        if (!Bridge.connectWithin(15_000))
            return "على أندرويد 11+ يحجب النظام مجلدات Android/data عن التطبيقات. لفحص كاش التطبيقات اربط RootLite بـ adb (adb tcpip 5555 من الحاسوب)."
        return runBlocking {
            val w = Shell.writeFile(SH, SCRIPT)
            if (!w.startsWith("✓")) return@runBlocking "تعذّر تجهيز كاش التطبيقات: $w"
            val st = Shell.run("(sh $SH </dev/null >/dev/null 2>&1 &)")
            if (!st.ok) return@runBlocking "تعذّر تشغيل نسخ كاش التطبيقات: " + st.err.ifEmpty { st.out }
            val end = System.currentTimeMillis() + MAX_WAIT_MS
            while (System.currentTimeMillis() < end) {
                if (cancelled()) return@runBlocking ""
                Thread.sleep(3000)
                if (Shell.run("cat $DONE").out.contains("done")) return@runBlocking ""
            }
            "انتهت مهلة نسخ كاش التطبيقات، فقد تكون النتائج منه ناقصة."
        }
    }
}
