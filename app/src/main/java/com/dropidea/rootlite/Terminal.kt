package com.dropidea.rootlite

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** تخزين الأوامر المحفوظة في SharedPreferences. */
object SavedStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("rootlite", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<String> =
        SavedCommands.decode(prefs(ctx).getString("saved_cmds", "") ?: "")

    private fun save(ctx: Context, list: List<String>): List<String> {
        prefs(ctx).edit().putString("saved_cmds", SavedCommands.encode(list)).apply()
        return list
    }

    fun add(ctx: Context, cmd: String): List<String> = save(ctx, SavedCommands.add(load(ctx), cmd))
    fun remove(ctx: Context, cmd: String): List<String> = save(ctx, SavedCommands.remove(load(ctx), cmd))
}

@Composable
fun TerminalScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var cmd by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(SavedStore.load(ctx)) }
    var filter by remember { mutableStateOf("") }

    fun runCmd(c: String) {
        scope.launch {
            busy = true
            val r = Shell.run(c)
            output = buildString {
                append("exit=${r.code}\n")
                if (r.out.isNotEmpty()) append(r.out).append('\n')
                if (r.err.isNotEmpty()) append("[stderr] ").append(r.err)
            }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "أوامر ${iso("shell")} بصلاحيات ${iso("ADB")} (غير روت). استعمل بحذر.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = cmd, onValueChange = { cmd = it },
            label = { Text("الأمر، مثال: " + iso("pm list packages -d")) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && cmd.isNotBlank(), onClick = { runCmd(cmd) }) {
                Text(if (busy) "جارٍ التنفيذ..." else "تنفيذ")
            }
            OutlinedButton(enabled = cmd.isNotBlank(), onClick = { saved = SavedStore.add(ctx, cmd) }) {
                Text("حفظ الأمر")
            }
        }

        if (saved.isNotEmpty()) {
            Text("أوامري المحفوظة", style = MaterialTheme.typography.titleSmall)
            saved.forEach { c ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        c,
                        modifier = Modifier.weight(1f).clickable { cmd = c }.padding(top = 10.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                    TextButton(enabled = !busy, onClick = { cmd = c; runCmd(c) }) { Text("تشغيل") }
                    TextButton(onClick = { saved = SavedStore.remove(ctx, c) }) { Text("حذف") }
                }
            }
        }

        Text("سجل النظام (logcat)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        OutlinedTextField(
            value = filter, onValueChange = { filter = it },
            label = { Text("تصفية بكلمة (اختياري)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    val r = Shell.run("logcat -d -v time -t 2000")
                    output = if (r.ok || r.out.isNotEmpty()) {
                        LogFilter.apply(r.out, filter, 300).ifEmpty { "لا توجد أسطر مطابقة." }
                    } else {
                        "✗ " + r.err.ifEmpty { r.out }
                    }
                    busy = false
                }
            }) { Text("عرض آخر 300 سطر") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = output.isNotEmpty(), onClick = {
                clipboard.setText(AnnotatedString(output))
            }) { Text("نسخ الناتج") }
            OutlinedButton(enabled = output.isNotEmpty(), onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, output.takeLast(100_000))
                }
                ctx.startActivity(Intent.createChooser(send, "مشاركة").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("مشاركة") }
        }

        Text(
            output,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
