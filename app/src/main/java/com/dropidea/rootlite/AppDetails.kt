package com.dropidea.rootlite

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AppDetails(
    val versionName: String,
    val versionCode: Int,
    val targetSdk: Int,
    val installed: Long,
    val updated: Long,
    val installer: String,
    val sourceDir: String,
    val sizeBytes: Long,
    val requested: Int,
    val granted: Int,
    val activities: Int,
    val services: Int,
    val receivers: Int,
    val providers: Int,
    val trackers: List<Tracker>
)

object AppDetailsRepo {
    @Suppress("DEPRECATION")
    fun load(ctx: Context, pkg: String): AppDetails? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val pi = try { pm.getPackageInfo(pkg, flags) } catch (e: Exception) { return null }
        val ai: ApplicationInfo = pi.applicationInfo ?: return null
        val req = pi.requestedPermissions ?: emptyArray()
        val rf = pi.requestedPermissionsFlags ?: IntArray(0)
        var granted = 0
        for (i in req.indices) {
            if (i < rf.size && (rf[i] and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0) granted++
        }
        val names = ArrayList<String>()
        pi.activities?.forEach { names.add(it.name) }
        pi.services?.forEach { names.add(it.name) }
        pi.receivers?.forEach { names.add(it.name) }
        pi.providers?.forEach { names.add(it.name) }
        return AppDetails(
            versionName = pi.versionName ?: "",
            versionCode = pi.versionCode,
            targetSdk = ai.targetSdkVersion,
            installed = pi.firstInstallTime,
            updated = pi.lastUpdateTime,
            installer = try { pm.getInstallerPackageName(pkg) ?: "" } catch (e: Exception) { "" },
            sourceDir = ai.sourceDir ?: "",
            sizeBytes = try { File(ai.sourceDir ?: "").length() } catch (e: Exception) { 0L },
            requested = req.size,
            granted = granted,
            activities = pi.activities?.size ?: 0,
            services = pi.services?.size ?: 0,
            receivers = pi.receivers?.size ?: 0,
            providers = pi.providers?.size ?: 0,
            trackers = TrackerDb.detect(names)
        )
    }

    suspend fun loadOps(pkg: String): Pair<List<AppOp>, String?> {
        if (!Pkg.isSafe(pkg)) return emptyList<AppOp>() to "اسم حزمة غير صالح"
        val r = Shell.run("appops get $pkg")
        if (!r.ok) return emptyList<AppOp>() to r.err.ifEmpty { r.out }
        return AppOpsParse.parse(r.out) to null
    }

    suspend fun setOp(pkg: String, op: String, mode: String): String {
        if (!Pkg.isSafe(pkg) || !Pkg.isSafeOp(op) || mode !in setOf("allow", "ignore", "deny", "default")) {
            return "✗ قيمة غير صالحة"
        }
        return Shell.summary("appops set $pkg $op $mode")
    }

    suspend fun isDozeWhitelisted(pkg: String): Boolean {
        val r = Shell.run("dumpsys deviceidle whitelist")
        return r.ok && DozeParse.isWhitelisted(r.out, pkg)
    }

    suspend fun setDozeWhitelisted(pkg: String, on: Boolean): String {
        if (!Pkg.isSafe(pkg)) return "✗ اسم حزمة غير صالح"
        return Shell.summary("dumpsys deviceidle whitelist " + (if (on) "+" else "-") + pkg)
    }

    suspend fun copyApk(pkg: String, sourceDir: String): String {
        if (!Pkg.isSafe(pkg) || !Pkg.isSafePath(sourceDir)) return "✗ مسار غير صالح"
        val dest = "/sdcard/RootLite/apk/$pkg.apk"
        val r = Shell.summary("mkdir -p /sdcard/RootLite/apk && cat '$sourceDir' > '$dest'")
        return if (r.startsWith("✓")) "✓ نُسخ إلى $dest" else r
    }
}

