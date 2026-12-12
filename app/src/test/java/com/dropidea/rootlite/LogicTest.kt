package com.dropidea.rootlite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    @Test
    fun packageNameValidationBlocksInjection() {
        assertTrue(Pkg.isSafe("com.example.app"))
        assertTrue(Pkg.isSafe("org.phonesuite.helper_2"))
        assertFalse(Pkg.isSafe("com.example.app; rm -rf /sdcard"))
        assertFalse(Pkg.isSafe("com.example.app && reboot"))
        assertFalse(Pkg.isSafe("com.example.\$(id)"))
        assertFalse(Pkg.isSafe("com.example.app\nreboot"))
        assertFalse(Pkg.isSafe("single"))
        assertFalse(Pkg.isSafe(""))
        assertTrue(Pkg.isSafeClass("com.example.app.BootReceiver"))
        assertTrue(Pkg.isSafeClass("com.example.app.Outer\$Inner"))
        assertFalse(Pkg.isSafeClass("com.example.Receiver'; reboot; '"))
        assertFalse(Pkg.isSafeClass("com.example.Receiver reboot"))
        assertFalse(Pkg.isSafeClass(""))
        assertTrue(Pkg.isSafePerm("android.permission.CAMERA"))
        assertFalse(Pkg.isSafePerm("android.permission.CAMERA; id"))
    }

    @Test
    fun changesRoundTripWithAwkwardLabels() {
        val list = listOf(
            Change("com.a.b", "تطبيق\twith tab\nand newline", ChangeKind.DISABLED),
            Change("org.c.d", "Plain", ChangeKind.REMOVED)
        )
        val back = HistoryCodec.decodeChanges(HistoryCodec.encodeChanges(list))
        assertEquals(2, back.size)
        assertEquals("com.a.b", back[0].pkg)
        assertEquals(ChangeKind.DISABLED, back[0].kind)
        assertFalse(back[0].label.contains('\n'))
        assertEquals(ChangeKind.REMOVED, back[1].kind)
    }

    @Test
    fun decodeIgnoresCorruptOrUnsafeChanges() {
        val text = "D\tcom.ok.pkg\tOK\nX\tcom.bad.kind\tBad\nD\tcom.x;reboot\tInj\ngarbage\n\n"
        val r = HistoryCodec.decodeChanges(text)
        assertEquals(1, r.size)
        assertEquals("com.ok.pkg", r[0].pkg)
    }

    @Test
    fun logRoundTrip() {
        val log = listOf(LogEntry(1700000000000L, "حذف", "com.a.b", "اسم"))
        val back = HistoryCodec.decodeLog(HistoryCodec.encodeLog(log))
        assertEquals(log, back)
    }

    @Test
    fun exportParseRoundTripAndRejectsJunk() {
        val changes = listOf(
            Change("com.a.b", "A", ChangeKind.DISABLED),
            Change("org.c.d", "B", ChangeKind.REMOVED)
        )
        val plan = ExportFormat.parse(ExportFormat.build(changes))
        assertEquals(listOf(ChangeKind.DISABLED to "com.a.b", ChangeKind.REMOVED to "org.c.d"), plan)

        val hostile = "D com.ok.one\nR com.evil; reboot\nZ com.unknown.kind\nD\n   \nR  org.ok.two  \n"
        val parsed = ExportFormat.parse(hostile)
        assertEquals(listOf(ChangeKind.DISABLED to "com.ok.one", ChangeKind.REMOVED to "org.ok.two"), parsed)
    }

    @Test
    fun permissionGroupsAreConsistent() {
        assertEquals("camera", PermGroups.groupOf("android.permission.CAMERA")?.id)
        assertEquals("location", PermGroups.groupOf("android.permission.ACCESS_COARSE_LOCATION")?.id)
        assertNull(PermGroups.groupOf("android.permission.INTERNET"))
        val ids = PermGroups.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        // لا تتكرر صلاحية في مجموعتين
        val all = PermGroups.ALL.flatMap { it.perms }
        assertEquals(all.size, all.toSet().size)
        assertNotNull(PermGroups.ALL.firstOrNull())
    }

    @Test
    fun oversizedCommandIsRejectedBeforeSending() {
        val keys = AdbCrypto.generate()
        val c = AdbConnection("127.0.0.1", 1, keys)
        assertThrows(IllegalArgumentException::class.java) { c.shell("x".repeat(5000)) }
    }

    @Test
    fun parsesBatteryDump() {
        val text = """
Current Battery Service state:
  AC powered: false
  USB powered: true
  status: 2
  health: 2
  present: true
  level: 87
  scale: 100
  voltage: 4012
  temperature: 312
  technology: Li-ion
""".trimIndent()
        val b = DeviceParse.battery(text)!!
        assertEquals(87, b.level)
        assertEquals(31.2, b.tempC, 0.001)
        assertTrue(b.charging)
        assertEquals("سليمة", b.healthText)
        assertNull(DeviceParse.battery("nothing useful"))
    }

    @Test
    fun parsesMemInfoWithAndWithoutMemAvailable() {
        val old = "MemTotal:        2048000 kB\nMemFree:          100000 kB\nBuffers:           50000 kB\nCached:           450000 kB\n"
        val m = DeviceParse.memInfo(old)!!
        assertEquals(2048000L, m.totalKb)
        assertEquals(600000L, m.availableKb)
        val newer = "MemTotal: 4000000 kB\nMemFree: 1 kB\nMemAvailable: 2500000 kB\n"
        assertEquals(2500000L, DeviceParse.memInfo(newer)!!.availableKb)
        assertNull(DeviceParse.memInfo("garbage"))
    }

    @Test
    fun parsesTopProcessesInBothDumpsysFormats() {
        val a6 = """
Applications Memory Usage (kB):
Uptime: 1 Realtime: 2

Total PSS by process:
    125,184K: system (pid 1234)
     81,364K: com.android.systemui (pid 1587 / activities)
     50.000 kB: com.example.app:service (pid 4000)

Total PSS by OOM adj:
    999K: Native
""".trimIndent()
        val r = DeviceParse.topProcesses(a6, 5)
        assertEquals(3, r.size)
        assertEquals("system", r[0].name)
        assertEquals(125184L, r[0].kb)
        assertEquals("com.android.systemui", r[1].pkg)
        assertEquals("com.example.app", r[2].pkg)
        assertEquals(50000L, r[2].kb)
        assertEquals(1, DeviceParse.topProcesses(a6, 1).size)
        assertEquals(0, DeviceParse.topProcesses("no such section", 5).size)
    }

    @Test
    fun isolatesLatinInsideArabic() {
        assertEquals("\u2068shell\u2069", iso("shell"))
    }

    @Test
    fun savedCommandsBehave() {
        var l = emptyList<String>()
        l = SavedCommands.add(l, "pm list packages -d")
        l = SavedCommands.add(l, "pm list packages -d")      // لا تكرار
        l = SavedCommands.add(l, "  ")                         // فارغ
        l = SavedCommands.add(l, "echo a\necho b")
        assertEquals(listOf("pm list packages -d", "echo a ; echo b"), l)
        assertEquals(l, SavedCommands.decode(SavedCommands.encode(l)))
        assertEquals(listOf("echo a ; echo b"), SavedCommands.remove(l, "pm list packages -d"))
        var many = emptyList<String>()
        for (i in 1..80) many = SavedCommands.add(many, "cmd $i")
        assertEquals(50, many.size)
        assertEquals("cmd 80", many.last())
    }

    @Test
    fun logFilterKeepsMatchingLastLines() {
        val text = (1..10).joinToString("\n") { "line $it " + if (it % 2 == 0) "ERROR" else "ok" }
        assertEquals("line 8 ERROR\nline 10 ERROR", LogFilter.apply(text, "error", 2))
        assertEquals("", LogFilter.apply(text, "nomatch", 5))
        assertEquals(3, LogFilter.apply(text, "", 3).lines().size)
    }

    @Test
    fun displayParseAndScale() {
        val (p, o) = DisplayParse.density("Physical density: 320\nOverride density: 280\n")
        assertEquals(320, p)
        assertEquals(280, o)
        val (p2, o2) = DisplayParse.density("Physical density: 240")
        assertEquals(240, p2)
        assertNull(o2)
        assertEquals(272, DisplayCalc.scale(320, 85))
        assertEquals(224, DisplayCalc.scale(320, 10))   // أدنى 70%
        assertEquals(416, DisplayCalc.scale(320, 500))  // أعلى 130%
    }

    @Test
    fun appOpsParsing() {
        val text = """
Uid 10123:
  Package com.example.app:
    COARSE_LOCATION: allow; time=+3d4h ago
    WAKE_LOCK: ignore; time=+1h ago; duration=+5s
    Uid mode: RUN_IN_BACKGROUND: allow
    garbage line here
""".trimIndent()
        val ops = AppOpsParse.parse(text)
        assertEquals(listOf(AppOp("COARSE_LOCATION", "allow"), AppOp("WAKE_LOCK", "ignore"), AppOp("RUN_IN_BACKGROUND", "allow")), ops)
        assertEquals(0, AppOpsParse.parse("No operations.").size)
    }

    @Test
    fun dozeWhitelistParsing() {
        val text = "system-excidle,com.android.vending,10020\nuser,com.example.chat,10100\n"
        assertTrue(DozeParse.isWhitelisted(text, "com.example.chat"))
        assertFalse(DozeParse.isWhitelisted(text, "com.example"))
        assertFalse(DozeParse.isWhitelisted("", "com.example.chat"))
    }

    @Test
    fun trackerDetectionUsesPrefixes() {
        val names = listOf("com.google.android.gms.ads.AdActivity", "com.example.MainActivity", "com.flurry.android.FlurryFullscreenTakeoverActivity")
        val found = TrackerDb.detect(names).map { it.name }
        assertEquals(listOf("Google AdMob", "Flurry"), found)
        assertEquals(0, TrackerDb.detect(listOf("com.example.Main")).size)
    }

    @Test
    fun opAndPathValidation() {
        assertTrue(Pkg.isSafeOp("RUN_IN_BACKGROUND"))
        assertFalse(Pkg.isSafeOp("run_in_background"))
        assertFalse(Pkg.isSafeOp("WAKE_LOCK; reboot"))
        assertTrue(Pkg.isSafePath("/data/app/com.example-1/base.apk"))
        assertTrue(Pkg.isSafePath("/data/app/~~AbC==/com.example-XyZ==/base.apk"))
        assertFalse(Pkg.isSafePath("/data/app/x'; reboot; '"))
        assertFalse(Pkg.isSafePath("/data/app/../../etc/passwd"))
        assertFalse(Pkg.isSafePath("relative/path"))
    }

    @Test fun usageCalc() {
        val now = 100L * 86_400_000L
        assertTrue(UsageCalc.isUnused(null, now, 30))
        assertTrue(UsageCalc.isUnused(now - 40L * 86_400_000L, now, 30))
        assertFalse(UsageCalc.isUnused(now - 5L * 86_400_000L, now, 30))
        assertEquals(5L, UsageCalc.daysSince(now - 5L * 86_400_000L, now))
        assertEquals("لم يُستعمل خلال 30 يومًا", UsageCalc.label(null, now, 30))
    }
}
