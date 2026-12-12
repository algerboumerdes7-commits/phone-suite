@file:OptIn(ExperimentalMaterial3Api::class)

package com.dropidea.rootlite

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val EXPORT_PATH = "/sdcard/RootLite/changes.txt"

// ───────────────────────── السجل والاستعادة ─────────────────────────

@Composable
fun HistoryScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var importPlan by remember { mutableStateOf<List<Pair<ChangeKind, String>>?>(null) }

    suspend fun revert(c: Change): String =
        if (c.kind == ChangeKind.DISABLED) AppRepo.enable(c.pkg) else AppRepo.restore(c.pkg)

    Column(
        Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("التغييرات الحالية (${History.changes.size})", style = MaterialTheme.typography.titleMedium)
        if (History.changes.isEmpty()) {
            Text("لم تعطّل أو تحذف أي تطبيق بعد.", style = MaterialTheme.typography.bodySmall)
        }
        History.changes.forEach { ch ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(ch.label, style = MaterialTheme.typography.bodyLarge)
                    Text(ch.kind.title + " · " + ch.pkg, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        msg = ch.label + ": " + revert(ch)
                        busy = false
                    }
                }) { Text("استعادة") }
            }
        }

        if (History.changes.isNotEmpty()) {
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                scope.launch {
                    busy = true
                    var ok = 0
                    var fail = 0
                    for (c in History.changes.toList()) {
                        if (revert(c).startsWith("✓")) ok++ else fail++
                    }
                    msg = "استُعيد $ok" + if (fail > 0) "، وتعذّر $fail" else ""
                    busy = false
                }
            }) { Text("استعادة الكل") }
        }

        Text("نسخة احتياطية", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        Text(
            "تُحفظ في الهاتف: $EXPORT_PATH . بعد إعادة ضبط المصنع أو تثبيت التطبيق من جديد يمكنك استيرادها وتطبيقها كلها بضغطة.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy && History.changes.isNotEmpty(), onClick = {
                scope.launch {
                    busy = true
                    msg = Shell.writeFile(EXPORT_PATH, ExportFormat.build(History.changes))
                    busy = false
                }
            }) { Text("تصدير") }
            OutlinedButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    val r = Shell.run("cat $EXPORT_PATH")
                    if (!r.ok) {
                        msg = "✗ لا يوجد ملف نسخة احتياطية"
                    } else {
                        val plan = ExportFormat.parse(r.out)
                        if (plan.isEmpty()) msg = "✗ الملف لا يحوي تغييرات صالحة" else importPlan = plan
                    }
                    busy = false
                }
            }) { Text("استيراد وتطبيق") }
        }

        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium)

        Text("السجل", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        if (History.log.isEmpty()) Text("لا توجد عمليات مسجّلة.", style = MaterialTheme.typography.bodySmall)
        val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
        History.log.forEach { e ->
            Text(
                fmt.format(Date(e.time)) + "  " + e.action + "  " + e.label,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    importPlan?.let { plan ->
        val dis = plan.count { it.first == ChangeKind.DISABLED }
        val rem = plan.count { it.first == ChangeKind.REMOVED }
        AlertDialog(
            onDismissRequest = { importPlan = null },
            title = { Text("تطبيق النسخة الاحتياطية") },
            text = { Text("سيتم تعطيل $dis وحذف $rem تطبيقًا. الحزم الحساسة تُتجاهل تلقائيًا.") },
            confirmButton = {
                TextButton(onClick = {
                    importPlan = null
                    scope.launch {
                        busy = true
                        var ok = 0
                        var fail = 0
                        var skipped = 0
                        for ((kind, pkg) in plan) {
                            if (AppRepo.isProtected(ctx, pkg)) {
                                skipped++
                                continue
                            }
                            val r = if (kind == ChangeKind.DISABLED) AppRepo.disable(pkg) else AppRepo.remove(pkg)
                            if (r.startsWith("✓")) ok++ else fail++
                        }
                        msg = "طُبّق $ok، تعذّر $fail، تُجوهل $skipped"
                        busy = false
                    }
                }) { Text("تطبيق") }
            },
            dismissButton = { TextButton(onClick = { importPlan = null }) { Text("إلغاء") } }
        )
    }
}

// ───────────────────────── لوحة الخصوصية ─────────────────────────

@Composable
fun PrivacyScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<Map<String, List<PrivacyApp>>?>(null) }
    var groupId by remember { mutableStateOf(PermGroups.ALL.first().id) }
    var showSystem by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch { data = withContext(Dispatchers.IO) { PrivacyRepo.scanAll(ctx) } }
    }
    LaunchedEffect(Unit) { reload() }

    fun visible(id: String): List<PrivacyApp> =
        (data?.get(id) ?: emptyList()).filter { showSystem || !it.system }

    suspend fun revokeOne(a: PrivacyApp): String =
        if (AppRepo.isProtected(ctx, a.pkg)) "✗ حزمة حساسة، تم منع الإجراء"
        else PrivacyRepo.revoke(a.pkg, a.granted)

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PermGroups.ALL.forEach { g ->
                FilterChip(
                    selected = groupId == g.id,
                    onClick = { groupId = g.id },
                    label = { Text(g.title + " (" + visible(g.id).size + ")") }
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("عرض تطبيقات النظام", Modifier.padding(top = 12.dp))
            Switch(checked = showSystem, onCheckedChange = { showSystem = it })
        }
        val list = visible(groupId)
        if (data == null) Text("جارٍ الفحص...", style = MaterialTheme.typography.bodySmall)
        Button(
            enabled = !busy && list.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            onClick = { confirmAll = true }
        ) { Text("سحب من كل التطبيقات المعروضة (${list.size})") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)

        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.pkg }) { a ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AppIcon(a.pkg)
                    Column(Modifier.weight(1f)) {
                        Text(a.label, style = MaterialTheme.typography.bodyLarge)
                        Text(a.pkg, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true
                            msg = a.label + ": " + revokeOne(a)
                            busy = false
                            reload()
                        }
                    }) { Text("سحب") }
                }
            }
        }
    }

    if (confirmAll) {
        val targets = visible(groupId)
        val title = PermGroups.ALL.firstOrNull { it.id == groupId }?.title ?: ""
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("سحب صلاحية $title") },
            text = { Text("سيُسحب من ${targets.size} تطبيقًا. قد يطلب التطبيق الصلاحية مجددًا عند استعماله.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    scope.launch {
                        busy = true
                        var ok = 0
                        var fail = 0
                        for (a in targets) {
                            if (revokeOne(a).startsWith("✓")) ok++ else fail++
                        }
                        msg = "سُحبت من $ok" + if (fail > 0) "، وتعذّر $fail" else ""
                        busy = false
                        reload()
                    }
                }) { Text("سحب") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("إلغاء") } }
        )
    }
}
