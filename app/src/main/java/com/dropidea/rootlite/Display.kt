package com.dropidea.rootlite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** تغيير حجم العناصر على الشاشة (wm density) مع زر رجوع دائم. */
@Composable
fun DisplaySection() {
    val scope = rememberCoroutineScope()
    var physical by remember { mutableStateOf<Int?>(null) }
    var current by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    fun read() {
        scope.launch {
            busy = true
            val r = Shell.run("wm density")
            if (r.ok) {
                val (p, o) = DisplayParse.density(r.out)
                physical = p
                current = o ?: p
                msg = if (p == null) "✗ تعذّر قراءة الدقة" else ""
            } else {
                msg = "✗ " + r.err.ifEmpty { r.out }
            }
            busy = false
        }
    }

    fun apply(percent: Int) {
        val p = physical ?: return
        scope.launch {
            busy = true
            msg = Shell.summary("wm density " + DisplayCalc.scale(p, percent))
            busy = false
            read()
        }
    }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("حجم العناصر على الشاشة", style = MaterialTheme.typography.titleMedium)
        Text(
            "تصغير العناصر يعطي مساحة أكبر على الشاشات الصغيرة. إن صار الاستعمال صعبًا فاضغط «الافتراضي».",
            style = MaterialTheme.typography.bodySmall
        )
        if (physical != null) {
            Text(
                "الحالي: " + iso(current.toString()) + " dpi · الأصلي: " + iso(physical.toString()) + " dpi",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(enabled = !busy, onClick = { read() }) { Text("قراءة") }
            Button(enabled = !busy && physical != null, onClick = { apply(85) }) { Text("أصغر 85%") }
            Button(enabled = !busy && physical != null, onClick = { apply(115) }) { Text("أكبر 115%") }
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    msg = Shell.summary("wm density reset")
                    busy = false
                    read()
                }
            }) { Text("الافتراضي") }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }
}
