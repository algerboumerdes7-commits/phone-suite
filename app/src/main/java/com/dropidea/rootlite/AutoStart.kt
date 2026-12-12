@file:OptIn(ExperimentalMaterial3Api::class)

package com.dropidea.rootlite

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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

@Composable
fun AutoStartScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AutoStartApp>?>(null) }
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch { apps = withContext(Dispatchers.IO) { AutoStartRepo.scan(ctx) } }
    }
    LaunchedEffect(Unit) { reload() }

    val shown = (apps ?: emptyList()).filter { a ->
        (showSystem || !a.system) &&
            (query.isBlank() || a.label.contains(query, true) || a.pkg.contains(query, true))
    }
    val toBlock = shown.filter { it.allowed && !AppRepo.isProtected(ctx, it.pkg) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text(
            "تطبيقات تشتغل وحدها عند إقلاع الهاتف وتبطئه. أوقف ما لا تحتاجه؛ قد تتأخر إشعارات بعض التطبيقات.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp)
        )
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            label = { Text("بحث") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("عرض تطبيقات النظام", Modifier.padding(top = 12.dp))
            Switch(checked = showSystem, onCheckedChange = { showSystem = it })
        }
        if (apps == null) Text("جارٍ الفحص...", style = MaterialTheme.typography.bodySmall)
        Button(
            enabled = !busy && toBlock.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            onClick = { confirmAll = true }
        ) { Text("منع التشغيل التلقائي لكل المعروض (${toBlock.size})") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)

        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.pkg }) { a ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AppIcon(a.pkg)
                    Column(Modifier.weight(1f)) {
                        Text(a.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            a.pkg + "  (" + a.enabledCount + "/" + a.receivers.size + ")",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = a.allowed,
                        enabled = !busy,
                        onCheckedChange = { on ->
                            scope.launch {
                                busy = true
                                msg = if (AppRepo.isProtected(ctx, a.pkg)) {
                                    "✗ حزمة حساسة، تم منع الإجراء"
                                } else {
                                    a.label + ": " + AutoStartRepo.setAllowed(a, on)
                                }
                                busy = false
                                reload()
                            }
                        }
                    )
                }
            }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("منع التشغيل التلقائي") },
            text = { Text("سيُمنع ${toBlock.size} تطبيقًا من العمل عند إقلاع الهاتف. يمكنك السماح لأي منها لاحقًا من هذه الشاشة.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    scope.launch {
                        busy = true
                        var ok = 0
                        var fail = 0
                        for (a in toBlock) {
                            if (AutoStartRepo.setAllowed(a, false).startsWith("✓")) ok++ else fail++
                        }
                        msg = "مُنع $ok" + if (fail > 0) "، وتعذّر $fail" else ""
                        busy = false
                        reload()
                    }
                }) { Text("منع") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("إلغاء") } }
        )
    }
}
