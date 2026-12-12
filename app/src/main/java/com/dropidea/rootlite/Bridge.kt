package com.dropidea.rootlite

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * جسر بين صفحة الويب (عبر Api.java) وإمكانات RootLite.
 * كل الدوال حاجزة (blocking) لأن Api.handle يُستدعى من خيط شبكة وليس من الخيط الرئيسي.
 * تعيد [status, json].
 */
object Bridge {
    private val ACTION = Regex("^/api/rl/apps/([^/]+)/(disable|enable|remove|restore|force-stop|suspend|unsuspend|background-restrict|background-allow)$")

    private fun reply(status: Int, vararg kv: Any?): Pair<Int, String> {
        val o = JSONObject()
        var i = 0
        while (i + 1 < kv.size) { o.put(kv[i] as String, kv[i + 1]); i += 2 }
        return status to o.toString()
    }

    private fun ensure(ctx: Context) { Shell.init(ctx); History.init(ctx) }

    @JvmStatic
    fun handle(ctx: Context, method: String, path: String): Pair<Int, String>? {
        if (!path.startsWith("/api/rl/")) return null
        ensure(ctx)
        if (path == "/api/rl/status" && method == "GET") return status()
        if (path == "/api/rl/connect" && method == "POST") {
            val ok = runBlocking { Shell.connect() }
            return reply(if (ok) 200 else 503, "ok", ok, "status", ConnState.status, "reason", ConnState.status)
        }
        if (path == "/api/rl/apps" && method == "GET") return apps(ctx)
        val m = ACTION.matchEntire(path)
        if (m != null && method == "POST") {
            val pkg = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
            return act(ctx, pkg, m.groupValues[2])
        }
        return reply(404, "reason", "عنوان RootLite غير معروف")
    }

    private fun status(): Pair<Int, String> =
        reply(200, "connected", ConnState.connected, "status", ConnState.status, "port", ConnState.port)

    private fun apps(ctx: Context): Pair<Int, String> {
        val arr = JSONArray()
        for (a in AppRepo.load(ctx)) {
            arr.put(JSONObject()
                .put("pkg", a.pkg).put("name", a.label).put("system", a.system)
                .put("enabled", a.enabled).put("installed", a.installed)
                .put("protected", AppRepo.isProtected(ctx, a.pkg)))
        }
        return 200 to arr.toString()
    }

    private fun act(ctx: Context, pkg: String, action: String): Pair<Int, String> {
        if (!Pkg.isSafe(pkg)) return reply(400, "reason", "اسم حزمة غير صالح")
        val destructive = action != "enable" && action != "restore" && action != "unsuspend" &&
            action != "background-allow"
        if (destructive && (pkg == ctx.packageName || AppRepo.isProtected(ctx, pkg)))
            return reply(403, "reason", "تطبيق محمي: لا يُسمح بتعديله من هنا")
        if (!ConnState.connected && !runBlocking { Shell.connect() })
            return reply(503, "reason", "RootLite غير متصل بـ adb: " + ConnState.status)
        val r = runBlocking {
            when (action) {
                "disable" -> AppRepo.disable(pkg)
                "enable" -> AppRepo.enable(pkg)
                "remove" -> AppRepo.remove(pkg)
                "restore" -> AppRepo.restore(pkg)
                "force-stop" -> AppRepo.forceStop(pkg)
                "suspend" -> AppRepo.suspendApp(pkg)
                "unsuspend" -> AppRepo.unsuspendApp(pkg)
                "background-restrict" -> AppRepo.restrictBackground(pkg)
                else -> AppRepo.allowBackground(pkg)
            }
        }
        val ok = r.startsWith("✓")
        return reply(if (ok) 200 else 500, "ok", ok, "message", r, "reason", r)
    }
}
