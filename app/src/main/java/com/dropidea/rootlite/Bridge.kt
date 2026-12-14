package com.dropidea.rootlite

import android.content.Context
import android.os.Build
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * جسر بين صفحة الويب (عبر Api.java) وكل إمكانات RootLite.
 * الدوال حاجزة لأن Api.handle يُستدعى من خيط شبكة. تعيد [status, json] أو null إن لم يكن العنوان لنا.
 */
object Bridge {
    private val ACTION = Regex(
        "^/api/rl/apps/([^/]+)/(disable|enable|remove|restore|force-stop|suspend|unsuspend|" +
            "background-restrict|background-allow|clear-data|net-block|net-allow|copy-apk)$"
    )
    private val SUB = Regex("^/api/rl/apps/([^/]+)/(info|permissions|permission|ops|op|doze)$")
    /** إجراءات تُمنع على التطبيقات المحمية. */
    private val GUARDED = setOf(
        "disable", "remove", "force-stop", "suspend", "background-restrict",
        "clear-data", "net-block"
    )

    private fun reply(status: Int, vararg kv: Any?): Pair<Int, String> {
        val o = JSONObject()
        var i = 0
        while (i + 1 < kv.size) { o.put(kv[i] as String, kv[i + 1]); i += 2 }
        return status to o.toString()
    }

    private fun reason(status: Int, text: String) = reply(status, "reason", text)

    private fun result(r: String): Pair<Int, String> {
        val ok = r.startsWith("✓")
        return reply(if (ok) 200 else 500, "ok", ok, "message", r, "reason", r)
    }

    @Volatile private var ready = false

    @Synchronized
    private fun ensure(ctx: Context) {
        if (ready) return
        Shell.init(ctx)
        History.init(ctx)
        ready = true
    }

    /**
     * يحاول الاتصال في خيط مستقل وينتظر [ms] فقط، كي لا يحجز خيطًا من خيوط المرحّل
     * (عددها 8) أثناء انتظار موافقة نافذة USB فتتأخر بقية الطلبات.
     */
    @JvmStatic
    fun connectWithin(ms: Long): Boolean {
        if (ConnState.connected) return true
        val deadline = System.currentTimeMillis() + ms
        if (!ConnState.busy) {
            val t = Thread { runBlocking { Shell.connect() } }
            t.isDaemon = true
            t.start()
            t.join(ms)
        }
        while (!ConnState.connected && ConnState.busy && System.currentTimeMillis() < deadline) Thread.sleep(200)
        return ConnState.connected
    }

    private fun needShell(): Pair<Int, String>? =
        if (connectWithin(15_000)) null
        else reason(503, if (ConnState.busy) "بانتظار موافقتك على نافذة «السماح بتصحيح USB» على الهاتف، ثم أعد المحاولة"
            else "RootLite غير متصل بـ adb: " + ConnState.status)

    private fun query(q: String, key: String): String =
        q.split('&').firstOrNull { it.startsWith("$key=") }
            ?.substringAfter('=')?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""

    private fun body(text: String): JSONObject = try { JSONObject(text.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }

    @JvmStatic
    fun handle(ctx: Context, method: String, path: String, q: String, bodyText: String): Pair<Int, String>? {
        if (!path.startsWith("/api/rl/")) return null
        ensure(ctx)
        return try {
            route(ctx, method, path, q, body(bodyText))
        } catch (e: IllegalArgumentException) {
            reason(400, e.message ?: "طلب غير صالح")
        } catch (e: Exception) {
            reason(500, e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    private fun route(ctx: Context, method: String, path: String, q: String, b: JSONObject): Pair<Int, String> {
        val get = method == "GET"
        val post = method == "POST"
        when {
            path == "/api/rl/status" && get -> {
                connectWithin(8_000)
                return reply(200, "connected", ConnState.connected, "status", ConnState.status,
                    "port", ConnState.port, "sdk", Build.VERSION.SDK_INT)
            }
            path == "/api/rl/connect" && post -> {
                val ok = connectWithin(20_000)
                return reply(if (ok) 200 else 503, "connected", ok, "status", ConnState.status, "reason", ConnState.status)
            }
            path == "/api/rl/apps" && get -> return apps(ctx)
            path == "/api/rl/usage" && get -> return usage(ctx)
            path == "/api/rl/usage/grant" && post -> return result(runBlocking { UsageRepo.grant(ctx) })
            path == "/api/rl/privacy" && get -> return privacy(ctx)
            path == "/api/rl/privacy/revoke" && post -> {
                needShell()?.let { return it }
                val pkg = b.optString("pkg")
                guard(ctx, pkg)?.let { return it }
                val perms = b.optJSONArray("perms") ?: JSONArray()
                return result(runBlocking { PrivacyRepo.revoke(pkg, List(perms.length()) { perms.getString(it) }) })
            }
            path == "/api/rl/autostart" && get -> return autostart(ctx)
            path == "/api/rl/autostart" && post -> {
                needShell()?.let { return it }
                val pkg = b.optString("pkg")
                val app = AutoStartRepo.scan(ctx).firstOrNull { it.pkg == pkg } ?: return reason(404, "التطبيق غير موجود")
                if (!b.optBoolean("allow")) guard(ctx, pkg)?.let { return it }
                return result(runBlocking { AutoStartRepo.setAllowed(app, b.optBoolean("allow")) })
            }
            path == "/api/rl/history" && get -> return history()
            path == "/api/rl/device" && get -> { needShell()?.let { return it }; return device() }
            path == "/api/rl/display" && get -> { needShell()?.let { return it }; return display() }
            path == "/api/rl/display" && post -> {
                needShell()?.let { return it }
                return setDisplay(b)
            }
            path == "/api/rl/shell" && post -> {
                needShell()?.let { return it }
                val cmd = b.optString("cmd").trim()
                if (cmd.isEmpty()) return reason(400, "الأمر فارغ")
                val r = runBlocking { Shell.run(cmd) }
                return reply(200, "code", r.code, "out", r.out, "err", r.err)
            }
            path == "/api/rl/guard" && get -> {
                needShell()?.let { return it }
                return reply(200, "on", guardOn())
            }
            path == "/api/rl/guard" && post -> {
                needShell()?.let { return it }
                return setGuard(b.optBoolean("on"))
            }
            path == "/api/rl/setup" && post -> {
                needShell()?.let { return it }
                return setup(ctx)
            }
            path == "/api/rl/screen" && get -> {
                needShell()?.let { return it }
                return screen(ctx, query(q, "w").toIntOrNull() ?: 720, query(q, "q").toIntOrNull() ?: 60)
            }
            path == "/api/rl/logcat" && get -> {
                needShell()?.let { return it }
                val r = runBlocking { Shell.run("logcat -d -v time -t 2000") }
                val max = query(q, "max").toIntOrNull()?.coerceIn(10, 2000) ?: 300
                return reply(200, "text", LogFilter.apply(r.out, query(q, "filter"), max))
            }
            path == "/api/rl/saved" && get -> return saved(SavedStore.load(ctx))
            path == "/api/rl/saved" && post -> {
                val cmd = b.optString("cmd").trim()
                if (cmd.isEmpty()) return reason(400, "الأمر فارغ")
                return saved(SavedStore.add(ctx, cmd))
            }
            path == "/api/rl/saved/remove" && post -> return saved(SavedStore.remove(ctx, b.optString("cmd")))
        }

        val sub = SUB.matchEntire(path)
        if (sub != null) {
            val pkg = java.net.URLDecoder.decode(sub.groupValues[1], "UTF-8")
            if (!Pkg.isSafe(pkg)) return reason(400, "اسم حزمة غير صالح")
            return appSub(ctx, method, pkg, sub.groupValues[2], b)
        }
        val m = ACTION.matchEntire(path)
        if (m != null && post) {
            val pkg = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
            return act(ctx, pkg, m.groupValues[2])
        }
        return reason(404, "عنوان RootLite غير معروف")
    }

    /** يمنع تعديل التطبيقات المحمية وRootLite نفسه. */
    private fun guard(ctx: Context, pkg: String): Pair<Int, String>? {
        if (!Pkg.isSafe(pkg)) return reason(400, "اسم حزمة غير صالح")
        if (pkg == ctx.packageName || AppRepo.isProtected(ctx, pkg))
            return reason(403, "تطبيق محمي: لا يُسمح بتعديله من هنا")
        return null
    }

    private fun apps(ctx: Context): Pair<Int, String> {
        val arr = JSONArray()
        for (a in AppRepo.load(ctx)) {
            arr.put(JSONObject()
                .put("pkg", a.pkg).put("name", a.label).put("system", a.system)
                .put("enabled", a.enabled).put("installed", a.installed)
                .put("bloat", a.pkg in AppRepo.BLOAT)
                .put("protected", AppRepo.isProtected(ctx, a.pkg)))
        }
        return 200 to arr.toString()
    }

    private fun act(ctx: Context, pkg: String, action: String): Pair<Int, String> {
        if (!Pkg.isSafe(pkg)) return reason(400, "اسم حزمة غير صالح")
        if (action in GUARDED) guard(ctx, pkg)?.let { return it }
        needShell()?.let { return it }
        if (action == "copy-apk") {
            val dir = AppDetailsRepo.load(ctx, pkg)?.sourceDir ?: return reason(404, "التطبيق غير موجود")
            return result(runBlocking { AppDetailsRepo.copyApk(pkg, dir) })
        }
        return result(runBlocking {
            when (action) {
                "disable" -> AppRepo.disable(pkg)
                "enable" -> AppRepo.enable(pkg)
                "remove" -> AppRepo.remove(pkg)
                "restore" -> AppRepo.restore(pkg)
                "force-stop" -> AppRepo.forceStop(pkg)
                "suspend" -> AppRepo.suspendApp(pkg)
                "unsuspend" -> AppRepo.unsuspendApp(pkg)
                "background-restrict" -> AppRepo.restrictBackground(pkg)
                "background-allow" -> AppRepo.allowBackground(pkg)
                "clear-data" -> AppRepo.clearData(pkg)
                "net-block" -> AppRepo.blockNetwork(pkg)
                else -> AppRepo.allowNetwork(pkg)
            }
        })
    }

    private fun appSub(ctx: Context, method: String, pkg: String, what: String, b: JSONObject): Pair<Int, String> {
        val get = method == "GET"
        when (what) {
            "info" -> {
                if (!get) return reason(405, "GET فقط")
                val d = AppDetailsRepo.load(ctx, pkg) ?: return reason(404, "التطبيق غير موجود")
                val tr = JSONArray()
                for (t in d.trackers) tr.put(JSONObject().put("name", t.name).put("kind", t.kind))
                return 200 to JSONObject()
                    .put("versionName", d.versionName).put("versionCode", d.versionCode)
                    .put("targetSdk", d.targetSdk).put("installed", d.installed).put("updated", d.updated)
                    .put("installer", d.installer).put("size", d.sizeBytes)
                    .put("requested", d.requested).put("granted", d.granted)
                    .put("activities", d.activities).put("services", d.services)
                    .put("receivers", d.receivers).put("providers", d.providers)
                    .put("trackers", tr).toString()
            }
            "permissions" -> {
                if (!get) return reason(405, "GET فقط")
                val arr = JSONArray()
                for (p in AppRepo.dangerousPermissions(ctx, pkg)) arr.put(JSONObject().put("name", p.name).put("granted", p.granted))
                return 200 to arr.toString()
            }
            "permission" -> {
                needShell()?.let { return it }
                val perm = b.optString("perm")
                val grant = b.optBoolean("grant")
                if (!grant) guard(ctx, pkg)?.let { return it }
                return result(runBlocking { if (grant) AppRepo.grant(pkg, perm) else AppRepo.revoke(pkg, perm) })
            }
            "ops" -> {
                needShell()?.let { return it }
                val (ops, err) = runBlocking { AppDetailsRepo.loadOps(pkg) }
                if (err != null) return reason(500, err)
                val arr = JSONArray()
                for (o in ops) arr.put(JSONObject().put("name", o.name).put("mode", o.mode))
                return 200 to arr.toString()
            }
            "op" -> {
                needShell()?.let { return it }
                return result(runBlocking { AppDetailsRepo.setOp(pkg, b.optString("op"), b.optString("mode")) })
            }
            else -> { // doze
                needShell()?.let { return it }
                if (get) return reply(200, "whitelisted", runBlocking { AppDetailsRepo.isDozeWhitelisted(pkg) })
                return result(runBlocking { AppDetailsRepo.setDozeWhitelisted(pkg, b.optBoolean("on")) })
            }
        }
    }

    private fun usage(ctx: Context): Pair<Int, String> {
        val map = UsageRepo.scan(ctx) ?: return reply(200, "granted", false, "apps", JSONObject())
        val now = System.currentTimeMillis()
        val o = JSONObject()
        for ((pkg, t) in map) o.put(pkg, UsageCalc.daysSince(t, now) ?: 0L)
        return reply(200, "granted", true, "apps", o)
    }

    private fun privacy(ctx: Context): Pair<Int, String> {
        val out = JSONArray()
        val scan = PrivacyRepo.scanAll(ctx)
        for (g in PermGroups.ALL) {
            val apps = JSONArray()
            for (a in scan[g.id] ?: emptyList()) {
                apps.put(JSONObject().put("pkg", a.pkg).put("name", a.label).put("system", a.system)
                    .put("perms", JSONArray(a.granted)))
            }
            out.put(JSONObject().put("id", g.id).put("title", g.title).put("apps", apps))
        }
        return 200 to out.toString()
    }

    private fun autostart(ctx: Context): Pair<Int, String> {
        val arr = JSONArray()
        for (a in AutoStartRepo.scan(ctx)) {
            arr.put(JSONObject().put("pkg", a.pkg).put("name", a.label).put("system", a.system)
                .put("allowed", a.allowed).put("receivers", a.receivers.size).put("enabled", a.enabledCount))
        }
        return 200 to arr.toString()
    }

    private fun history(): Pair<Int, String> {
        val ch = JSONArray()
        for (c in History.changes) ch.put(JSONObject().put("pkg", c.pkg).put("name", c.label).put("kind", c.kind.code))
        val lg = JSONArray()
        for (l in History.log) lg.put(JSONObject().put("time", l.time).put("action", l.action).put("pkg", l.pkg).put("name", l.label))
        return reply(200, "changes", ch, "log", lg)
    }

    private fun device(): Pair<Int, String> {
        val s = runBlocking { DeviceRepo.snapshot() }
        if (s.error != null) return reason(500, s.error)
        val procs = JSONArray()
        for (p in s.procs) procs.put(JSONObject().put("name", p.name).put("pkg", p.pkg).put("kb", p.kb))
        val o = JSONObject().put("storage", s.storage).put("procs", procs)
        s.battery?.let {
            o.put("battery", JSONObject().put("level", it.level).put("tempC", it.tempC)
                .put("health", it.healthText).put("charging", it.charging))
        }
        s.mem?.let { o.put("mem", JSONObject().put("totalKb", it.totalKb).put("availableKb", it.availableKb)) }
        return 200 to o.toString()
    }

    private fun display(): Pair<Int, String> {
        val r = runBlocking { Shell.run("wm density") }
        if (!r.ok) return reason(500, r.err.ifEmpty { r.out })
        val (p, o) = DisplayParse.density(r.out)
        return reply(200, "physical", p, "current", o ?: p)
    }

    private fun setDisplay(b: JSONObject): Pair<Int, String> {
        if (b.optBoolean("reset")) return result(runBlocking { Shell.summary("wm density reset") })
        val percent = b.optInt("percent", 0)
        if (percent !in 50..200) return reason(400, "النسبة بين 50 و200")
        val r = runBlocking { Shell.run("wm density") }
        val phys = DisplayParse.density(r.out).first ?: return reason(500, "تعذّر قراءة الدقة")
        return result(runBlocking { Shell.summary("wm density " + DisplayCalc.scale(phys, percent)) })
    }

    private const val GUARD_DIR = "/data/local/tmp"
    private const val GUARD_SH = "$GUARD_DIR/rl_guard.sh"
    private const val GUARD_PID = "$GUARD_DIR/rl_guard.pid"

    /**
     * سكربت يعمل خارج التطبيق بصلاحيات shell: كل دقيقة، إن لم تكن عملية التطبيق موجودة
     * يرسل إشارة WATCHDOG الموجودة أصلًا في BootReceiver فتعيد تشغيل المرحّل.
     * بلا علامات اقتباس مفردة لأن Shell.writeFile يضعها داخل echo.
     */
    private val GUARD_SCRIPT = """
        trap "" HUP
        echo ${'$'}${'$'} > $GUARD_PID
        while true; do
        if ! ps | grep -q "[o]rg.phonesuite.helper"; then
        am broadcast -a org.phonesuite.helper.WATCHDOG -n org.phonesuite.helper/.BootReceiver > /dev/null 2>&1
        fi
        sleep 60
        done
    """.trimIndent()

    private fun guardOn(): Boolean {
        val r = runBlocking { Shell.run("[ -f $GUARD_PID ] && kill -0 ${'$'}(cat $GUARD_PID) 2>/dev/null && echo ON || echo OFF") }
        return r.out.contains("ON") && !r.out.contains("OFF")
    }

    private fun setGuard(on: Boolean): Pair<Int, String> {
        runBlocking { Shell.run("[ -f $GUARD_PID ] && kill ${'$'}(cat $GUARD_PID) 2>/dev/null; rm -f $GUARD_PID") }
        if (!on) return reply(200, "on", false, "message", "✓ أُوقف الحارس")
        val w = runBlocking { Shell.writeFile(GUARD_SH, GUARD_SCRIPT.replace("\n", "\n")) }
        if (!w.startsWith("✓")) return reason(500, w)
        runBlocking { Shell.run("(sh $GUARD_SH </dev/null >/dev/null 2>&1 &)") }
        Thread.sleep(1500)
        val now = guardOn()
        return reply(if (now) 200 else 500, "on", now,
            "message", if (now) "✓ يعمل الحارس: يتفقد التطبيق كل دقيقة" else "✗ تعذّر تشغيل الحارس",
            "reason", if (now) "" else "تعذّر تشغيل الحارس")
    }

    private val COMPONENT = Regex("^[A-Za-z0-9_./:$,-]*$")

    /** تهيئة التطبيق المضيف: كل الصلاحيات والاستثناءات التي يحتاجها، وتقرير بما نجح وما فشل. */
    private fun setup(ctx: Context): Pair<Int, String> {
        val pkg = ctx.packageName
        val steps = JSONArray()
        fun add(name: String, ok: Boolean, note: String = "") {
            steps.put(JSONObject().put("name", name).put("ok", ok).put("note", note))
        }
        fun step(name: String, cmd: String) {
            val r = runBlocking { Shell.summary(cmd) }
            add(name, r.startsWith("✓"), if (r.startsWith("✓")) "" else r.removePrefix("✗").trim().take(160))
        }

        // 1) الصلاحيات الخطرة المعلنة في ملف التطبيق
        val pm = ctx.packageManager
        val requested = try {
            pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions ?: emptyArray()
        } catch (e: Exception) { emptyArray<String>() }
        val dangerous = requested.filter {
            try {
                val lvl = pm.getPermissionInfo(it, 0).protectionLevel and android.content.pm.PermissionInfo.PROTECTION_MASK_BASE
                lvl == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
            } catch (e: Exception) { false }
        }.filter { Pkg.isSafePerm(it) }
        val failed = ArrayList<String>()
        for (p in dangerous) {
            val r = runBlocking { Shell.summary("pm grant $pkg $p") }
            if (!r.startsWith("✓")) failed.add(p.removePrefix("android.permission."))
        }
        add("الصلاحيات العادية (${dangerous.size - failed.size} من ${dangerous.size})", failed.isEmpty(),
            if (failed.isEmpty()) "" else "تعذّر: " + failed.joinToString("، "))

        // 2) صلاحية تعديل الإعدادات الآمنة (تلزم لتفعيل خدماته)
        step("تعديل الإعدادات الآمنة", "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")

        // 3) الصلاحيات الخاصة عبر appops
        for ((label, op) in listOf(
            "الظهور فوق التطبيقات" to "SYSTEM_ALERT_WINDOW",
            "تعديل إعدادات النظام" to "WRITE_SETTINGS",
            "إحصاءات الاستعمال" to "GET_USAGE_STATS",
            "عرض الشاشة (قد يرفضه النظام)" to "PROJECT_MEDIA",
        )) {
            if (Pkg.isSafeOp(op)) step(label, "appops set $pkg $op allow")
        }

        // 4) الاستثناء من توفير البطارية
        step("استثناؤه من توفير البطارية", "dumpsys deviceidle whitelist +$pkg")

        // 5) خدمة الوصول وقراءة الإشعارات
        fun enableService(label: String, key: String, comp: String, extra: String?) {
            val cur = runBlocking { Shell.run("settings get secure $key") }.out.trim()
            val old = if (cur == "null") "" else cur
            if (!COMPONENT.matches(old)) { add(label, false, "قيمة حالية غير متوقعة"); return }
            if (old.split(':').contains(comp)) { add(label, true, "مفعّلة من قبل"); return }
            val value = if (old.isEmpty()) comp else "$old:$comp"
            val cmd = "settings put secure $key '$value'" + (extra?.let { " && $it" } ?: "")
            step(label, cmd)
        }
        enableService("خدمة الوصول (للتحكم بالشاشة)", "enabled_accessibility_services",
            "$pkg/$pkg.Ctl", "settings put secure accessibility_enabled 1")
        enableService("قراءة الإشعارات", "enabled_notification_listeners", "$pkg/$pkg.NotifService", null)

        val ok = (0 until steps.length()).count { steps.getJSONObject(it).getBoolean("ok") }
        return reply(200, "steps", steps, "ok", ok, "total", steps.length())
    }

    private val screenLock = Any()

    /** يلتقط الشاشة بصلاحيات shell (بلا نافذة موافقة)، يصغّرها ويضغطها JPEG ويعيدها base64. */
    private fun screen(ctx: Context, width: Int, quality: Int): Pair<Int, String> = synchronized(screenLock) {
        val path = "/sdcard/RootLite/.live.png"
        val r = runBlocking { Shell.run("mkdir -p /sdcard/RootLite && screencap -p $path") }
        if (!r.ok) return reason(500, (r.err + r.out).trim().ifEmpty { "تعذّر التقاط الشاشة" })
        var file = java.io.File(path)
        if (!file.canRead()) {
            // التطبيق لا يملك إذن قراءة التخزين: نمنحه عبر shell ثم نعيد المحاولة مرة
            runBlocking { Shell.run("pm grant ${ctx.packageName} android.permission.READ_EXTERNAL_STORAGE") }
            file = java.io.File(path)
        }
        if (!file.canRead()) return reason(500, "تعذّرت قراءة اللقطة من التخزين")
        try {
            val w = width.coerceIn(240, 1920)
            val q = quality.coerceIn(20, 90)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0) return reason(500, "لقطة غير صالحة")
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= w) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = android.graphics.BitmapFactory.decodeFile(path, opts) ?: return reason(500, "تعذّر فك اللقطة")
            val scaled = if (bmp.width > w) {
                android.graphics.Bitmap.createScaledBitmap(bmp, w, bmp.height * w / bmp.width, true)
            } else bmp
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, out)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            return reply(200, "jpg", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
        } finally {
            file.delete()
        }
    }

    private fun saved(list: List<String>): Pair<Int, String> = 200 to JSONArray(list).toString()
}
