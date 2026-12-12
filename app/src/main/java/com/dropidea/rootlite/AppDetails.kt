package com.dropidea.rootlite

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

@Composable
fun AppDetailsDialog(app: AppItem, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf<AppDetails?>(null) }
    var ops by remember { mutableStateOf<List<AppOp>>(emptyList()) }
    var opsNote by remember { mutableStateOf("") }
    var doze by remember { mutableStateOf<Boolean?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val protectedApp = remember(app.pkg) { AppRepo.isProtected(ctx, app.pkg) }
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    fun loadOps() {
        scope.launch {
            busy = true
            val (list, err) = AppDetailsRepo.loadOps(app.pkg)
            ops = list
            opsNote = err ?: if (list.isEmpty()) "لا توجد عمليات مسجّلة لهذا التطبيق." else ""
            busy = false
        }
    }

    LaunchedEffect(app.pkg) {
        details = withContext(Dispatchers.IO) { AppDetailsRepo.load(ctx, app.pkg) }
        doze = AppDetailsRepo.isDozeWhitelisted(app.pkg)
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        AppIcon(app.pkg, 48.dp)
                        Column {
                            Text(app.label, style = MaterialTheme.typography.titleLarge)
                            Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton(onClick = onClose) { Text("إغلاق") }
                }

                val d = details
                if (d == null) {
                    Text("جارٍ التحميل...", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("الإصدار: " + iso(d.versionName) + " (" + d.versionCode + ")  ·  الهدف: API " + d.targetSdk)
                    Text("التثبيت: " + fmt.format(Date(d.installed)) + "  ·  آخر تحديث: " + fmt.format(Date(d.updated)))
                    Text("المثبّت: " + d.installer.ifEmpty { "غير معروف" } + "  ·  الحجم: " + (d.sizeBytes / 1024 / 1024) + " MB")
                    Text("الصلاحيات المطلوبة: ${d.requested} (الممنوحة ${d.granted})")
                    Text(
                        "المكونات: ${d.activities} نشاط، ${d.services} خدمة، ${d.receivers} مستقبِل، ${d.providers} مزوّد",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (d.trackers.isEmpty()) {
                        Text("لم تُكتشف مكتبات إعلانات أو تتبع من القائمة المعروفة.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("مكتبات إعلانات/تتبع معروفة:", style = MaterialTheme.typography.titleSmall)
                        d.trackers.forEach { Text("• " + it.name + " (" + it.kind + ")", style = MaterialTheme.typography.bodyMedium) }
                    }
                    Text(
                        "الكشف يعتمد على قائمة جزئية لأسماء المكونات، فغيابها لا يعني خلو التطبيق منها.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val launchIntent = remember(app.pkg) { ctx.packageManager.getLaunchIntentForPackage(app.pkg) }
                    if (launchIntent != null) {
                        OutlinedButton(onClick = { ctx.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("تشغيل") }
                    }
                    OutlinedButton(onClick = {
                        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg))
                        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("إعدادات النظام") }
                    val dir = details?.sourceDir ?: ""
                    OutlinedButton(enabled = !busy && dir.isNotEmpty(), onClick = {
                        scope.launch {
                            busy = true
                            msg = AppDetailsRepo.copyApk(app.pkg, dir)
                            busy = false
                        }
                    }) { Text("نسخ APK") }
                }

                Text("استثناء من توفير البطارية (Doze)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "يسمح للتطبيق بالعمل في الخلفية دون تقييد توفير الطاقة (مفيد للمراسلة).",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = doze == true,
                        enabled = !busy && doze != null,
                        onCheckedChange = { on ->
                            scope.launch {
                                busy = true
                                msg = AppDetailsRepo.setDozeWhitelisted(app.pkg, on)
                                doze = AppDetailsRepo.isDozeWhitelisted(app.pkg)
                                busy = false
                            }
                        }
                    )
                }

                Text("أذونات التشغيل المتقدمة (App Ops)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Button(enabled = !busy, onClick = { loadOps() }) { Text(if (ops.isEmpty()) "تحميل" else "تحديث") }
                if (opsNote.isNotEmpty()) Text(opsNote, style = MaterialTheme.typography.bodySmall)
                ops.forEach { op ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(iso(op.name), style = MaterialTheme.typography.bodyMedium)
                            Text(op.mode, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = op.mode == "allow",
                            enabled = !busy,
                            onCheckedChange = { on ->
                                scope.launch {
                                    if (protectedApp) {
                                        msg = "✗ حزمة حساسة، تم منع الإجراء"
                                    } else {
                                        busy = true
                                        msg = op.name + ": " + AppDetailsRepo.setOp(app.pkg, op.name, if (on) "allow" else "ignore")
                                        busy = false
                                        loadOps()
                                    }
                                }
                            }
                        )
                    }
                }

                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
