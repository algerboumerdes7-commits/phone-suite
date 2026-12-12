package com.dropidea.rootlite

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager

data class PrivacyApp(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val granted: List<String>
)

object PrivacyRepo {

    /** يفحص كل التطبيقات ويصنّف من يملك كل مجموعة صلاحيات (ممنوحة حاليًا). */
    @Suppress("DEPRECATION")
    fun scanAll(ctx: Context): Map<String, List<PrivacyApp>> {
        val pm = ctx.packageManager
        val result = HashMap<String, ArrayList<PrivacyApp>>()
        for (g in PermGroups.ALL) result[g.id] = ArrayList()

        for (ai in pm.getInstalledApplications(0)) {
            val pi = try {
                pm.getPackageInfo(ai.packageName, PackageManager.GET_PERMISSIONS)
            } catch (e: Exception) {
                continue
            }
            val req = pi.requestedPermissions ?: continue
            val flags = pi.requestedPermissionsFlags ?: continue
            val granted = ArrayList<String>()
            for (i in req.indices) {
                if (i < flags.size && (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0) {
                    granted.add(req[i])
                }
            }
            if (granted.isEmpty()) continue
            val label = pm.getApplicationLabel(ai).toString()
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            for (g in PermGroups.ALL) {
                val hit = granted.filter { it in g.perms }
                if (hit.isNotEmpty()) result[g.id]!!.add(PrivacyApp(ai.packageName, label, system, hit))
            }
        }
        for (list in result.values) list.sortBy { it.label.lowercase() }
        return result
    }

    /** يسحب الصلاحيات المعطاة من تطبيق. */
    suspend fun revoke(pkg: String, perms: List<String>): String {
        if (!Pkg.isSafe(pkg)) return "✗ اسم حزمة غير صالح"
        val errors = ArrayList<String>()
        var done = 0
        for (p in perms) {
            if (!Pkg.isSafePerm(p)) continue
            val r = Shell.summary("pm revoke $pkg $p")
            if (r.startsWith("✓")) done++ else errors.add(r)
        }
        return when {
            errors.isEmpty() -> "✓ تم سحب $done صلاحية"
            done > 0 -> "✓ تم سحب $done، وتعذّر ${errors.size}: ${errors.first()}"
            else -> errors.first()
        }
    }
}
