package com.dropidea.rootlite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

data class DeviceSnapshot(
    val error: String?,
    val battery: BatteryInfo?,
    val mem: MemInfo?,
    val storage: String,
    val procs: List<ProcMem>
)

object DeviceRepo {
    suspend fun snapshot(): DeviceSnapshot {
        val bat = Shell.run("dumpsys battery")
        if (bat.code == -1) return DeviceSnapshot(bat.err, null, null, "", emptyList())
        val mem = Shell.run("cat /proc/meminfo")
        val df = Shell.run("df /data /sdcard 2>&1")
        val ps = Shell.run("dumpsys meminfo")
        return DeviceSnapshot(
            error = null,
            battery = DeviceParse.battery(bat.out),
            mem = DeviceParse.memInfo(mem.out),
            storage = df.out.trim(),
            procs = DeviceParse.topProcesses(ps.out, 8)
        )
    }
}

@Composable
fun DeviceInfoSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    fun refresh() {
        scope.launch {
            busy = true
            snap = DeviceRepo.snapshot()
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("معلومات الجهاز", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Button(enabled = !busy, onClick = { refresh() }) { Text(if (busy) "جارٍ..." else "تحديث") }
        }
        val s = snap
        if (s == null) {
            Text("اضغط تحديث لعرض البطارية والذاكرة والمساحة.", style = MaterialTheme.typography.bodySmall)
        } else if (s.error != null) {
            Text("✗ " + s.error, style = MaterialTheme.typography.bodySmall)
        } else {
            s.battery?.let { b ->
                Text(
                    "البطارية: " + b.level + "% · " + iso("%.1f".format(b.tempC) + "°C") + " · " +
                        b.healthText + (if (b.charging) " · تُشحن" else ""),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            s.mem?.let { m ->
                Text(
                    "الذاكرة: المستعمل " + m.usedMb + " من " + m.totalMb + " MB (المتاح " + m.availableMb + " MB)",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (s.storage.isNotEmpty()) {
                Text("المساحة:", style = MaterialTheme.typography.bodyMedium)
                Text(s.storage, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            if (s.procs.isNotEmpty()) {
                Text("أثقل التطبيقات على الذاكرة:", style = MaterialTheme.typography.bodyMedium)
                s.procs.forEach { p ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyMedium)
                            Text((p.kb / 1024).toString() + " MB", style = MaterialTheme.typography.bodySmall)
                        }
                        if (Pkg.isSafe(p.pkg) && !AppRepo.isProtected(ctx, p.pkg)) {
                            OutlinedButton(enabled = !busy, onClick = {
                                scope.launch {
                                    busy = true
                                    msg = p.pkg + ": " + AppRepo.forceStop(p.pkg)
                                    busy = false
                                    refresh()
                                }
                            }) { Text("إيقاف") }
                        }
                    }
                }
            }
            if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
        }
    }
}
