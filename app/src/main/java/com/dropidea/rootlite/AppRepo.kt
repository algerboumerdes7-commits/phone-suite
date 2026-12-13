package com.dropidea.rootlite

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo

data class AppItem(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val enabled: Boolean,
    val installed: Boolean
)

data class PermItem(val name: String, val granted: Boolean)

object AppRepo {

    /** حزم معروفة بأنها برمجيات مثبتة مسبقًا ويمكن عادةً إزالتها بأمان (حسب الشركة). */
    val BLOAT: Set<String> = setOf(
        // Facebook
        "com.facebook.appmanager", "com.facebook.services", "com.facebook.system",
        // Samsung
        "com.samsung.android.bixby.wakeup", "com.samsung.android.bixby.agent",
        "com.samsung.android.game.gamehome", "com.samsung.android.app.tips",
        "com.samsung.android.kidsinstaller", "com.samsung.android.stickercenter",
        // Xiaomi
        "com.miui.analytics", "com.miui.msa.global", "com.miui.bugreport",
        "com.xiaomi.mipicks", "com.miui.hybrid", "com.miui.daemon",
        // Huawei / Honor / Oppo / Realme
        "com.huawei.hwid.tools", "com.heytap.market", "com.coloros.gamespace",
        // أخرى
        "com.netflix.partner.activation", "com.amazon.appmanager"
    )

    /** حزم حساسة نمنع تعطيلها أو حذفها كي لا يتعطل الهاتف. */
    private val PROTECTED_PREFIXES = listOf(
        "android", "com.android.systemui", "com.android.phone", "com.android.settings",
        "com.android.providers.", "com.android.server.", "com.android.shell",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.inputmethod", "com.google.android.inputmethod",
        "com.google.android.gms", "com.google.android.gsf", "com.android.vending",
        "moe.shizuku.privileged.api", "com.dropidea.rootlite", "org.phonesuite.helper"
    )

    @Suppress("DEPRECATION")
    fun load(ctx: Context): List<AppItem> {
        val pm = ctx.packageManager
        return pm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES)
            .map { ai ->
                AppItem(
                    pkg = ai.packageName,
                    label = pm.getApplicationLabel(ai).toString(),
                    system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    enabled = ai.enabled,
                    installed = (ai.flags and ApplicationInfo.FLAG_INSTALLED) != 0
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    fun isProtected(ctx: Context, pkg: String): Boolean {
        if (pkg == "android") return true
        if (PROTECTED_PREFIXES.any { it != "android" && (pkg == it || pkg.startsWith(it)) }) return true
        // لا نلمس تطبيق الشاشة الرئيسية الحالي
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcher = ctx.packageManager
            .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        return pkg == launcher
    }

    @Suppress("DEPRECATION")
    fun dangerousPermissions(ctx: Context, pkg: String): List<PermItem> {
        val pm = ctx.packageManager
        val pi = try {
            pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
        } catch (e: Exception) {
            return emptyList()
        }
        val req = pi.requestedPermissions ?: return emptyList()
        val flags = pi.requestedPermissionsFlags ?: IntArray(req.size)
        val result = ArrayList<PermItem>()
        for (i in req.indices) {
            val info = try { pm.getPermissionInfo(req[i], 0) } catch (e: Exception) { continue }
            val base = info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
            if (base == PermissionInfo.PROTECTION_DANGEROUS) {
                result.add(
                    PermItem(req[i], (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0)
                )
            }
        }
        return result
    }

    // ---- أوامر التحكم (تُنفَّذ كلها عبر Shell بصمت، بعد التحقق من اسم الحزمة) ----
    private suspend fun cmd(pkg: String, command: String): String =
        if (Pkg.isSafe(pkg)) Shell.summary(command) else "✗ اسم حزمة غير صالح"

    suspend fun disable(pkg: String): String {
        val r = cmd(pkg, "pm disable-user --user 0 $pkg")
        if (r.startsWith("✓")) History.applied(pkg, ChangeKind.DISABLED)
        return r
    }

    suspend fun enable(pkg: String): String {
        val r = cmd(pkg, "pm enable $pkg")
        if (r.startsWith("✓")) History.reverted(pkg, "تفعيل")
        return r
    }

    suspend fun remove(pkg: String): String {
        val r = cmd(pkg, "pm uninstall -k --user 0 $pkg")
        if (r.startsWith("✓")) History.applied(pkg, ChangeKind.REMOVED)
        return r
    }

    suspend fun restore(pkg: String): String {
        val r = cmd(pkg, "pm install-existing $pkg")
        if (r.startsWith("✓")) History.reverted(pkg, "استعادة")
        return r
    }

    suspend fun forceStop(pkg: String) = cmd(pkg, "am force-stop $pkg")
    suspend fun clearData(pkg: String) = cmd(pkg, "pm clear $pkg")
    suspend fun suspendApp(pkg: String) = cmd(pkg, "pm suspend $pkg")
    suspend fun unsuspendApp(pkg: String) = cmd(pkg, "pm unsuspend $pkg")
    suspend fun restrictBackground(pkg: String) =
        cmd(pkg, "cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore && am set-standby-bucket $pkg restricted")
    suspend fun allowBackground(pkg: String) =
        cmd(pkg, "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow && am set-standby-bucket $pkg active")
    suspend fun blockNetwork(pkg: String) =
        cmd(pkg, "cmd connectivity set-package-networking-enabled false $pkg")
    suspend fun allowNetwork(pkg: String) =
        cmd(pkg, "cmd connectivity set-package-networking-enabled true $pkg")
    suspend fun grant(pkg: String, perm: String) =
        if (Pkg.isSafePerm(perm)) cmd(pkg, "pm grant $pkg $perm") else "✗ اسم صلاحية غير صالح"
    suspend fun revoke(pkg: String, perm: String) =
        if (Pkg.isSafePerm(perm)) cmd(pkg, "pm revoke $pkg $perm") else "✗ اسم صلاحية غير صالح"
}
