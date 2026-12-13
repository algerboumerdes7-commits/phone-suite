
package com.dropidea.rootlite

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BootReceiver(val cls: String, val enabled: Boolean)

data class AutoStartApp(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val receivers: List<BootReceiver>
) {
    val allowed: Boolean get() = receivers.any { it.enabled }
    val enabledCount: Int get() = receivers.count { it.enabled }
}

object AutoStartRepo {
    private val ACTIONS = listOf(
        Intent.ACTION_BOOT_COMPLETED,
        "android.intent.action.QUICKBOOT_POWERON",
        "com.htc.intent.action.QUICKBOOT_POWERON"
    )

    /** يفحص التطبيقات التي تسجّل مستقبِلات تعمل عند إقلاع الهاتف. */
    @Suppress("DEPRECATION")
    fun scan(ctx: Context): List<AutoStartApp> {
        val pm = ctx.packageManager
        val byPkg = LinkedHashMap<String, LinkedHashMap<String, Boolean>>()
        val appInfo = HashMap<String, ApplicationInfo>()

        for (action in ACTIONS) {
            val list = try {
                pm.queryBroadcastReceivers(Intent(action), PackageManager.GET_DISABLED_COMPONENTS)
            } catch (e: Exception) {
                continue
            }
            for (ri in list) {
                val ai = ri.activityInfo ?: continue
                val enabled = try {
                    when (pm.getComponentEnabledSetting(ComponentName(ai.packageName, ai.name))) {
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
                        else -> ai.enabled
                    }
                } catch (e: Exception) {
                    ai.enabled
                }
                byPkg.getOrPut(ai.packageName) { LinkedHashMap() }[ai.name] = enabled
                ai.applicationInfo?.let { appInfo[ai.packageName] = it }
            }
        }

        return byPkg.map { (pkg, map) ->
            val info = appInfo[pkg]
            AutoStartApp(
                pkg = pkg,
                label = info?.let { pm.getApplicationLabel(it).toString() } ?: pkg,
                system = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                receivers = map.map { BootReceiver(it.key, it.value) }
            )
        }.sortedBy { it.label.lowercase() }
    }

    /** يفعّل أو يعطّل كل مستقبِلات الإقلاع في تطبيق. */
    suspend fun setAllowed(app: AutoStartApp, allow: Boolean): String {
        if (!Pkg.isSafe(app.pkg)) return "✗ اسم حزمة غير صالح"
        var done = 0
        var failed = 0
        var last = ""
        for (r in app.receivers) {
            if (r.enabled == allow) continue
            if (!Pkg.isSafeClass(r.cls)) { failed++; continue }
            val verb = if (allow) "enable" else "disable"
            val res = Shell.summary("pm $verb '" + app.pkg + "/" + r.cls + "'")
            if (res.startsWith("✓")) done++ else { failed++; last = res }
        }
        return when {
            failed == 0 -> "✓ " + (if (allow) "سُمح" else "مُنع") + " ($done)"
            done > 0 -> "✓ $done، وتعذّر $failed: $last"
            else -> last.ifEmpty { "✗ تعذّر" }
        }
    }
}

