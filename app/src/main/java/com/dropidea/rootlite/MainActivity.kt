@file:OptIn(ExperimentalMaterial3Api::class)

package com.dropidea.rootlite

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

class RootLiteActivity : ComponentActivity() {

    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shell.init(applicationContext)
        History.init(applicationContext)
        scope.launch { Shell.autoConnect() }

        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) { RootLiteApp() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        scope.launch { Shell.autoConnect() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

@Composable
fun RootLiteApp() {
    var tab by remember { mutableStateOf(0) }
    val titles = listOf("التطبيقات", "الخصوصية", "التشغيل", "السجل", "الأدوات", "الطرفية")
    val icons = listOf("▦", "◉", "⏻", "↺", "⚙", "›_")

    Scaffold(
        bottomBar = {
            NavigationBar {
                titles.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Text(icons[i]) },
                        label = { Text(t) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            StatusCard()
            when (tab) {
                0 -> AppsScreen()
                1 -> PrivacyScreen()
                2 -> AutoStartScreen()
                3 -> HistoryScreen()
                4 -> ToolsScreen()
                else -> TerminalScreen()
            }
        }
    }
}

@Composable
fun StatusCard() {
    val scope = rememberCoroutineScope()
    var portText by remember { mutableStateOf(ConnState.port.toString()) }
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ConnState.connected) {
                Text("✓ متصل بصلاحيات ${iso("shell")} (المنفذ ${iso(ConnState.port.toString())})")
            } else {
                Text(ConnState.status)
                Text(
                    "خطوة لمرة واحدة بعد كل إعادة تشغيل للهاتف: وصّل الهاتف بالحاسوب ونفّذ " +
                        iso("adb tcpip 5555") + " ثم اضغط اتصال، وفي نافذة الهاتف اختر «السماح دائمًا».",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = portText, onValueChange = { portText = it },
                        label = { Text("المنفذ") }, singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = !ConnState.busy,
                        onClick = {
                            portText.toIntOrNull()?.let { ConnState.port = it }
                            scope.launch { Shell.connect() }
                        }
                    ) { Text(if (ConnState.busy) "جارٍ الاتصال..." else "اتصال") }
                }
            }
        }
    }
}

// ───────────────────────── التطبيقات ─────────────────────────

private enum class Filter(val title: String) {
    USER("المثبتة"), SYSTEM("النظام"), DISABLED("المعطّلة"), REMOVED("المحذوفة"), BLOAT("مقترح حذفه"), UNUSED("غير مستعملة")
}

@Composable
fun AppsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(Filter.USER) }
    var selected by remember { mutableStateOf<AppItem?>(null) }
    var message by remember { mutableStateOf("") }
    var selectMode by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batch by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf<Map<String, Long>?>(null) }
    var usageTried by remember { mutableStateOf(false) }
    val nowMs = System.currentTimeMillis()

    fun loadUsage() {
        scope.launch {
            usage = withContext(Dispatchers.IO) { UsageRepo.scan(ctx) }
            usageTried = true
        }
    }
    LaunchedEffect(filter) { if (filter == Filter.UNUSED) loadUsage() }

    fun reload() {
        scope.launch { apps = withContext(Dispatchers.IO) { AppRepo.load(ctx) } }
    }
    LaunchedEffect(Unit) { reload() }

    val shown = apps.filter { a ->
        val byFilter = when (filter) {
            Filter.USER -> !a.system && a.installed
            Filter.SYSTEM -> a.system && a.installed
            Filter.DISABLED -> !a.enabled && a.installed
            Filter.REMOVED -> !a.installed
            Filter.BLOAT -> a.pkg in AppRepo.BLOAT
            Filter.UNUSED -> a.installed && !a.system && usage != null &&
                UsageCalc.isUnused(usage?.get(a.pkg), nowMs, 30)
        }
        byFilter && (query.isBlank() ||
            a.label.contains(query, ignoreCase = true) || a.pkg.contains(query, ignoreCase = true))
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            label = { Text("بحث") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Filter.values().forEach { f ->
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.title) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                selectMode = !selectMode
                picked = emptySet()
            }) { Text(if (selectMode) "إلغاء التحديد" else "تحديد متعدد") }
            if (selectMode) {
                TextButton(onClick = { picked = shown.map { it.pkg }.toSet() }) {
                    Text("تحديد الكل (${shown.size})")
                }
            }
        }
        if (selectMode && picked.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(enabled = !busy, onClick = { batch = "disable" }) { Text("تعطيل (${picked.size})") }
                Button(enabled = !busy, onClick = { batch = "enable" }) { Text("تفعيل") }
                Button(enabled = !busy, onClick = { batch = "remove" }) { Text("حذف") }
                Button(enabled = !busy, onClick = { batch = "restore" }) { Text("استعادة") }
            }
        }
        if (filter == Filter.UNUSED && usage == null && usageTried) {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("لقراءة إحصاءات الاستعمال يلزم منح صلاحية «الوصول لبيانات الاستخدام» للتطبيق.")
                    Button(onClick = {
                        scope.launch {
                            message = UsageRepo.grant(ctx)
                            loadUsage()
                        }
                    }) { Text("منح الصلاحية") }
                }
            }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.pkg }) { a ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (selectMode) {
                            picked = if (a.pkg in picked) picked - a.pkg else picked + a.pkg
                        } else {
                            selected = a
                        }
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectMode) Checkbox(checked = a.pkg in picked, onCheckedChange = null)
                    AppIcon(a.pkg)
                    Column {
                        Text(a.label, style = MaterialTheme.typography.bodyLarge)
                        val tags = buildList {
                            if (a.system) add("نظام")
                            if (!a.enabled) add("معطّل")
                            if (!a.installed) add("محذوف")
                        }.joinToString(" · ")
                        Text(
                            (if (filter == Filter.UNUSED) UsageCalc.label(usage?.get(a.pkg), nowMs, 30) + "  " else "") + a.pkg + if (tags.isNotEmpty()) "  ($tags)" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }

    selected?.let { app ->
        AppActionsDialog(
            app = app,
            onClose = { selected = null },
            onResult = { message = "${app.label}: $it"; reload() }
        )
    }

    batch?.let { action ->
        val verb = when (action) {
            "disable" -> "تعطيل"
            "enable" -> "تفعيل"
            "remove" -> "حذف"
            else -> "استعادة"
        }
        AlertDialog(
            onDismissRequest = { batch = null },
            title = { Text("$verb ${picked.size} تطبيقًا") },
            text = { Text("الحزم الحساسة تُتجاهل تلقائيًا في التعطيل والحذف. يمكنك التراجع من تبويب «السجل».") },
            confirmButton = {
                TextButton(onClick = {
                    batch = null
                    val targets = apps.filter { it.pkg in picked }
                    scope.launch {
                        busy = true
                        var ok = 0
                        var fail = 0
                        var skipped = 0
                        for (a in targets) {
                            if ((action == "disable" || action == "remove") && AppRepo.isProtected(ctx, a.pkg)) {
                                skipped++
                                continue
                            }
                            val r = when (action) {
                                "disable" -> AppRepo.disable(a.pkg)
                                "enable" -> AppRepo.enable(a.pkg)
                                "remove" -> AppRepo.remove(a.pkg)
                                else -> AppRepo.restore(a.pkg)
                            }
                            if (r.startsWith("✓")) ok++ else fail++
                        }
                        message = "$verb: نجح $ok، تعذّر $fail، تُجوهل $skipped"
                        picked = emptySet()
                        busy = false
                        reload()
                    }
                }) { Text("تنفيذ") }
            },
            dismissButton = { TextButton(onClick = { batch = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
fun AppActionsDialog(app: AppItem, onClose: () -> Unit, onResult: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPerms by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    val protectedApp = remember(app.pkg) { AppRepo.isProtected(ctx, app.pkg) }

    fun act(guarded: Boolean = false, block: suspend () -> String) {
        if (guarded && protectedApp) {
            onResult("✗ حزمة حساسة، تم منع هذا الإجراء لحماية الهاتف")
            onClose()
            return
        }
        // نغلق النافذة بعد انتهاء الأمر كي لا يُلغى بإلغاء الـ scope
        scope.launch {
            onResult(block())
            onClose()
        }
    }

    if (showPerms) {
        PermissionsDialog(app = app, onClose = { showPerms = false; onClose() })
        return
    }
    if (showDetails) {
        AppDetailsDialog(app = app, onClose = { showDetails = false; onClose() })
        return
    }

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("إغلاق") } },
        title = { Text(app.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                if (protectedApp) Text("⚠ حزمة حساسة: التعطيل والحذف ممنوعان", color = MaterialTheme.colorScheme.error)
                if (!app.installed) {
                    ActionButton("استعادة التطبيق المحذوف") { act { AppRepo.restore(app.pkg) } }
                } else {
                    ActionButton("إيقاف قسري") { act { AppRepo.forceStop(app.pkg) } }
                    if (app.enabled) ActionButton("تعطيل") { act(true) { AppRepo.disable(app.pkg) } }
                    else ActionButton("تفعيل") { act { AppRepo.enable(app.pkg) } }
                    ActionButton("حذف (للمستخدم الحالي، قابل للاستعادة)") { act(true) { AppRepo.remove(app.pkg) } }
                    ActionButton("مسح البيانات") { act(true) { AppRepo.clearData(app.pkg) } }
                    ActionButton("تفاصيل متقدمة") { showDetails = true }
                    ActionButton("إدارة الصلاحيات") { showPerms = true }
                    if (Build.VERSION.SDK_INT >= 28) {
                        ActionButton("منع العمل في الخلفية") { act { AppRepo.restrictBackground(app.pkg) } }
                        ActionButton("السماح بالعمل في الخلفية") { act { AppRepo.allowBackground(app.pkg) } }
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        ActionButton("حظر الإنترنت عنه") { act(true) { AppRepo.blockNetwork(app.pkg) } }
                        ActionButton("السماح بالإنترنت") { act { AppRepo.allowNetwork(app.pkg) } }
                    }
                    if (Build.VERSION.SDK_INT >= 24) {
                        ActionButton("تجميد (Suspend)") { act(true) { AppRepo.suspendApp(app.pkg) } }
                        ActionButton("إلغاء التجميد") { act { AppRepo.unsuspendApp(app.pkg) } }
                    }
                }
            }
        }
    )
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

@Composable
fun PermissionsDialog(app: AppItem, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var perms by remember { mutableStateOf<List<PermItem>>(emptyList()) }
    var note by remember { mutableStateOf("") }

    fun reload() { perms = AppRepo.dangerousPermissions(ctx, app.pkg) }
    LaunchedEffect(app.pkg) { reload() }

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("إغلاق") } },
        title = { Text("صلاحيات ${app.label}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (perms.isEmpty()) Text("لا توجد صلاحيات خطرة قابلة للتعديل.")
                perms.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(p.name.substringAfterLast('.'), Modifier.weight(1f), fontSize = 13.sp)
                        Switch(checked = p.granted, onCheckedChange = { on ->
                            scope.launch {
                                note = if (on) AppRepo.grant(app.pkg, p.name) else AppRepo.revoke(app.pkg, p.name)
                                reload()
                            }
                        })
                    }
                }
                if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
            }
        }
    )
}

// ───────────────────────── الأدوات ─────────────────────────

private data class Tweak(val title: String, val cmd: String, val hint: String = "", val minSdk: Int = 1)

private val TWEAK_GROUPS: List<Pair<String, List<Tweak>>> = listOf(
    "حجب الإعلانات على مستوى النظام (بدون VPN)" to listOf(
        Tweak(
            "تفعيل DNS لحجب الإعلانات (AdGuard)",
            "settings put global private_dns_mode hostname && settings put global private_dns_specifier dns.adguard-dns.com",
            "يحجب الإعلانات والتتبع في كل التطبيقات (أندرويد 9+)",
            28
        ),
        Tweak("إعادة DNS الافتراضي", "settings put global private_dns_mode opportunistic", minSdk = 28)
    ),
    "الأداء" to listOf(
        Tweak("تسريع الرسوم المتحركة (0.5x)",
            "settings put global window_animation_scale 0.5 && settings put global transition_animation_scale 0.5 && settings put global animator_duration_scale 0.5"),
        Tweak("إيقاف الرسوم المتحركة",
            "settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && settings put global animator_duration_scale 0"),
        Tweak("إعادة الرسوم الافتراضية",
            "settings put global window_animation_scale 1 && settings put global transition_animation_scale 1 && settings put global animator_duration_scale 1"),
        Tweak("تنظيف الكاش لكل التطبيقات", "pm trim-caches 999999999999", "يحرر مساحة التخزين"),
        Tweak("إغلاق كل التطبيقات الخلفية", "am kill-all"),
        Tweak("تحسين التطبيقات (Dexopt)", "cmd package bg-dexopt-job", "قد يستغرق دقائق", 26)
    ),
    "البطارية" to listOf(
        Tweak("تفعيل موفّر البطارية", "settings put global low_power 1"),
        Tweak("إيقاف موفّر البطارية", "settings put global low_power 0"),
        Tweak("إجبار Doze الآن", "dumpsys deviceidle force-idle"),
        Tweak("الخروج من Doze", "dumpsys deviceidle unforce")
    ),
    "الشاشة" to listOf(
        Tweak(
            "لقطة شاشة",
            "mkdir -p /sdcard/RootLite && screencap -p /sdcard/RootLite/shot_\$\$.png",
            "تُحفظ في /sdcard/RootLite"
        ),
        Tweak(
            "تسجيل الشاشة 30 ثانية",
            "mkdir -p /sdcard/RootLite && screenrecord --time-limit 30 /sdcard/RootLite/rec_\$\$.mp4",
            "يستغرق 30 ثانية (أندرويد 4.4+)"
        )
    ),
    "النظام" to listOf(
        Tweak("منح التطبيق صلاحية WRITE_SECURE_SETTINGS",
            "pm grant com.dropidea.rootlite android.permission.WRITE_SECURE_SETTINGS"),
        Tweak("إعادة تشغيل الهاتف", "svc power reboot")
    )
)

@Composable
fun ToolsScreen() {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Tweak?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState())) {
        DeviceInfoSection()
        DisplaySection()
        TWEAK_GROUPS.forEach { (group, allTweaks) ->
            val tweaks = allTweaks.filter { it.minSdk <= Build.VERSION.SDK_INT }
            if (tweaks.isEmpty()) return@forEach
            Text(group, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            tweaks.forEach { t ->
                Column(Modifier.padding(vertical = 2.dp)) {
                    Button(onClick = { pending = t }, modifier = Modifier.fillMaxWidth()) { Text(t.title) }
                    if (t.hint.isNotEmpty()) Text(t.hint, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (result.isNotEmpty()) {
            Text(result, modifier = Modifier.padding(vertical = 12.dp), fontFamily = FontFamily.Monospace)
        }
    }

    pending?.let { t ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(t.title) },
            text = { Text("سيتم تنفيذ:\n${t.cmd}") },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch { result = "${t.title}: " + Shell.summary(t.cmd) }
                }) { Text("تنفيذ") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("إلغاء") } }
        )
    }
}
