package com.dropidea.rootlite

/** منطق نقي (بدون أندرويد) كي يمكن اختباره. */

enum class ChangeKind(val code: String, val title: String) {
    DISABLED("D", "معطّل"),
    REMOVED("R", "محذوف");

    companion object {
        fun fromCode(c: String): ChangeKind? = values().firstOrNull { it.code == c }
    }
}

data class Change(val pkg: String, val label: String, val kind: ChangeKind)

data class LogEntry(val time: Long, val action: String, val pkg: String, val label: String)

/** التحقق من الأسماء قبل إدخالها في أوامر shell (حماية من الحقن). */
object Pkg {
    private val PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val PERM = Regex("^[A-Za-z0-9_.]+$")

    fun isSafe(pkg: String): Boolean = pkg.length <= 200 && PKG.matches(pkg)
    fun isSafePerm(perm: String): Boolean = perm.length <= 200 && PERM.matches(perm)

    private val OP = Regex("^[A-Z][A-Z0-9_]+$")
    private val PATH = Regex("^/[A-Za-z0-9_./=+~-]+$")
    fun isSafeOp(op: String): Boolean = op.length <= 80 && OP.matches(op)
    fun isSafePath(path: String): Boolean = path.length <= 400 && !path.contains("..") && PATH.matches(path)

    // أسماء الأصناف قد تحوي $ للأصناف الداخلية، ولا شيء غير ذلك من الرموز الخطرة
    private val CLASS = Regex("^[A-Za-z0-9_.$]+$")
    fun isSafeClass(cls: String): Boolean = cls.length <= 300 && CLASS.matches(cls)
}

/** ترميز السجل والتغييرات للتخزين في SharedPreferences. */
object HistoryCodec {
    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun encodeChanges(list: List<Change>): String =
        list.joinToString("\n") { it.kind.code + "\t" + it.pkg + "\t" + clean(it.label) }

    fun decodeChanges(text: String): List<Change> = text.lines().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 3) return@mapNotNull null
        val kind = ChangeKind.fromCode(p[0]) ?: return@mapNotNull null
        if (!Pkg.isSafe(p[1])) return@mapNotNull null
        Change(p[1], p[2], kind)
    }

    fun encodeLog(list: List<LogEntry>): String =
        list.joinToString("\n") { it.time.toString() + "\t" + clean(it.action) + "\t" + it.pkg + "\t" + clean(it.label) }

    fun decodeLog(text: String): List<LogEntry> = text.lines().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 4) return@mapNotNull null
        val t = p[0].toLongOrNull() ?: return@mapNotNull null
        LogEntry(t, p[1], p[2], p[3])
    }
}

/** صيغة ملف التصدير/الاستيراد: سطر لكل حزمة، مثل "D com.example.app". */
object ExportFormat {
    fun build(changes: List<Change>): String =
        changes.joinToString("\n") { it.kind.code + " " + it.pkg } + "\n"

    fun parse(text: String): List<Pair<ChangeKind, String>> = text.lines().mapNotNull { line ->
        val t = line.trim()
        val i = t.indexOf(' ')
        if (i < 0) return@mapNotNull null
        val kind = ChangeKind.fromCode(t.substring(0, i)) ?: return@mapNotNull null
        val pkg = t.substring(i + 1).trim()
        if (!Pkg.isSafe(pkg)) return@mapNotNull null
        kind to pkg
    }
}

data class PermGroup(val id: String, val title: String, val perms: Set<String>)

object PermGroups {
    private fun p(vararg names: String): Set<String> = names.map { "android.permission.$it" }.toSet()

    val ALL: List<PermGroup> = listOf(
        PermGroup("camera", "الكاميرا", p("CAMERA")),
        PermGroup("mic", "الميكروفون", p("RECORD_AUDIO")),
        PermGroup("location", "الموقع", p("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION")),
        PermGroup("contacts", "جهات الاتصال", p("READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS")),
        PermGroup("sms", "الرسائل", p("READ_SMS", "SEND_SMS", "RECEIVE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH")),
        PermGroup(
            "phone", "الهاتف والمكالمات",
            p("READ_PHONE_STATE", "CALL_PHONE", "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS", "ADD_VOICEMAIL", "USE_SIP")
        ),
        PermGroup("calendar", "التقويم", p("READ_CALENDAR", "WRITE_CALENDAR")),
        PermGroup("storage", "التخزين", p("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")),
        PermGroup("sensors", "مستشعرات الجسم", p("BODY_SENSORS"))
    )

    fun groupOf(perm: String): PermGroup? = ALL.firstOrNull { perm in it.perms }
}

data class BatteryInfo(val level: Int, val tempC: Double, val healthText: String, val charging: Boolean)

data class MemInfo(val totalKb: Long, val availableKb: Long) {
    val totalMb: Long get() = totalKb / 1024
    val availableMb: Long get() = availableKb / 1024
    val usedMb: Long get() = (totalKb - availableKb) / 1024
}

data class ProcMem(val name: String, val pkg: String, val kb: Long)

/** تحليل مخرجات dumpsys و/proc (نقي، قابل للاختبار). */
object DeviceParse {
    fun keyValues(text: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (l in text.lines()) {
            val i = l.indexOf(':')
            if (i > 0) {
                val k = l.substring(0, i).trim()
                if (!m.containsKey(k)) m[k] = l.substring(i + 1).trim()
            }
        }
        return m
    }

    fun battery(text: String): BatteryInfo? {
        val kv = keyValues(text)
        val level = kv["level"]?.toIntOrNull() ?: return null
        val temp = (kv["temperature"]?.toIntOrNull() ?: 0) / 10.0
        val health = when (kv["health"]) {
            "2" -> "سليمة"
            "3" -> "ساخنة جدًا"
            "4" -> "تالفة"
            "5" -> "جهد زائد"
            "6" -> "عطل"
            "7" -> "باردة"
            else -> "غير معروفة"
        }
        return BatteryInfo(level, temp, health, kv["status"] == "2")
    }

    fun memInfo(text: String): MemInfo? {
        val kb = HashMap<String, Long>()
        for (l in text.lines()) {
            val i = l.indexOf(':')
            if (i <= 0) continue
            val num = l.substring(i + 1).trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: continue
            kb[l.substring(0, i).trim()] = num
        }
        val total = kb["MemTotal"] ?: return null
        val avail = kb["MemAvailable"] ?: ((kb["MemFree"] ?: 0L) + (kb["Buffers"] ?: 0L) + (kb["Cached"] ?: 0L))
        return MemInfo(total, avail)
    }

    private val PROC = Regex("^\\s*([\\d,.]+)\\s*(?:kB|KB|K)\\s*:\\s*(\\S+)\\s*\\(pid\\s+(\\d+)")

    /** أول عمليات قسم "Total PSS by process" في dumpsys meminfo. */
    fun topProcesses(text: String, limit: Int): List<ProcMem> {
        val lines = text.lines()
        val start = lines.indexOfFirst { it.contains("Total PSS by process") }
        if (start < 0) return emptyList()
        val out = ArrayList<ProcMem>()
        for (i in start + 1 until lines.size) {
            val l = lines[i]
            if (l.isBlank()) break
            val m = PROC.find(l) ?: continue
            val kb = m.groupValues[1].filter { it.isDigit() }.toLongOrNull() ?: continue
            val name = m.groupValues[2]
            out.add(ProcMem(name, name.substringBefore(':'), kb))
            if (out.size >= limit) break
        }
        return out
    }
}

/** الأوامر المحفوظة في الطرفية (حتى 50). */
object SavedCommands {
    fun encode(list: List<String>): String = list.joinToString("\n")

    fun decode(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun add(list: List<String>, cmd: String): List<String> {
        val c = cmd.replace("\r", " ").replace("\n", " ; ").trim()
        if (c.isEmpty() || c in list) return list
        return (list + c).takeLast(50)
    }

    fun remove(list: List<String>, cmd: String): List<String> = list.filter { it != cmd }
}

/** تصفية مخرجات logcat داخل التطبيق (بدون تمرير نص المستخدم إلى shell). */
object LogFilter {
    fun apply(text: String, filter: String, max: Int): String {
        val lines = text.lines().filter { it.isNotBlank() }
        val f = filter.trim()
        val matched = if (f.isEmpty()) lines else lines.filter { it.contains(f, ignoreCase = true) }
        return matched.takeLast(max).joinToString("\n")
    }
}

object DisplayParse {
    private val PHYS = Regex("Physical density:\\s*(\\d+)")
    private val OVR = Regex("Override density:\\s*(\\d+)")

    /** (الأصلية، المعدّلة) من مخرجات wm density. */
    fun density(text: String): Pair<Int?, Int?> =
        PHYS.find(text)?.groupValues?.get(1)?.toIntOrNull() to OVR.find(text)?.groupValues?.get(1)?.toIntOrNull()
}

object DisplayCalc {
    /** يحسب الدقة الجديدة بنسبة مئوية ويحصرها بين 70% و130% من الأصلية. */
    fun scale(physical: Int, percent: Int): Int =
        (physical * percent / 100).coerceIn(physical * 70 / 100, physical * 130 / 100)
}

data class AppOp(val name: String, val mode: String)

/** تحليل مخرجات appops get. */
object AppOpsParse {
    private val LINE = Regex("^([A-Z][A-Z0-9_]+):\\s*([a-z_]+)")

    fun parse(text: String): List<AppOp> = text.lines().mapNotNull { raw ->
        val t = raw.trim().removePrefix("Uid mode:").trim()
        LINE.find(t)?.let { AppOp(it.groupValues[1], it.groupValues[2]) }
    }
}

/** تحليل قائمة dumpsys deviceidle whitelist (الحقل الثاني هو اسم الحزمة). */
object DozeParse {
    fun isWhitelisted(text: String, pkg: String): Boolean = text.lines().any { l ->
        val p = l.trim().split(',')
        p.size >= 2 && p[1] == pkg
    }
}

data class Tracker(val prefix: String, val name: String, val kind: String)

/** قائمة جزئية بمكتبات إعلانات وتتبع معروفة، تُكتشف من أسماء مكونات التطبيق. */
object TrackerDb {
    val ALL: List<Tracker> = listOf(
        Tracker("com.google.android.gms.ads", "Google AdMob", "إعلانات"),
        Tracker("com.google.firebase.analytics", "Firebase Analytics", "تحليلات"),
        Tracker("com.google.android.gms.measurement", "Google Analytics for Firebase", "تحليلات"),
        Tracker("com.google.android.gms.analytics", "Google Analytics", "تحليلات"),
        Tracker("com.facebook.ads", "Facebook Audience Network", "إعلانات"),
        Tracker("com.flurry", "Flurry", "تحليلات"),
        Tracker("com.appsflyer", "AppsFlyer", "تحليلات"),
        Tracker("com.adjust.sdk", "Adjust", "تحليلات"),
        Tracker("com.mixpanel", "Mixpanel", "تحليلات"),
        Tracker("com.amplitude", "Amplitude", "تحليلات"),
        Tracker("io.branch", "Branch", "تحليلات"),
        Tracker("com.unity3d.ads", "Unity Ads", "إعلانات"),
        Tracker("com.applovin", "AppLovin", "إعلانات"),
        Tracker("com.chartboost", "Chartboost", "إعلانات"),
        Tracker("com.vungle", "Vungle", "إعلانات"),
        Tracker("com.ironsource", "ironSource", "إعلانات"),
        Tracker("com.inmobi", "InMobi", "إعلانات"),
        Tracker("com.startapp", "StartApp", "إعلانات"),
        Tracker("com.mopub", "MoPub", "إعلانات"),
        Tracker("com.crashlytics", "Crashlytics", "تقارير أعطال"),
        Tracker("io.fabric", "Fabric", "تقارير أعطال"),
        Tracker("com.bugsnag", "Bugsnag", "تقارير أعطال"),
        Tracker("com.onesignal", "OneSignal", "إشعارات"),
        Tracker("com.umeng", "Umeng", "تحليلات"),
        Tracker("com.baidu.mobstat", "Baidu Mobstat", "تحليلات")
    )

    fun detect(componentNames: Collection<String>): List<Tracker> =
        ALL.filter { t -> componentNames.any { it.startsWith(t.prefix) } }
}

object UsageCalc {
    private const val DAY = 86_400_000L
    fun daysSince(lastUsedMs: Long?, nowMs: Long): Long? =
        if (lastUsedMs == null || lastUsedMs <= 0) null else maxOf(0L, (nowMs - lastUsedMs) / DAY)
    /** غير مستعمل: لا سجل استعمال، أو مرّت أيام >= days. */
    fun isUnused(lastUsedMs: Long?, nowMs: Long, days: Int): Boolean {
        val d = daysSince(lastUsedMs, nowMs) ?: return true
        return d >= days
    }
    fun label(lastUsedMs: Long?, nowMs: Long, days: Int): String {
        val d = daysSince(lastUsedMs, nowMs) ?: return "لم يُستعمل خلال $days يومًا"
        return "آخر استعمال: قبل $d يومًا"
    }
}
