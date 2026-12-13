package com.dropidea.rootlite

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

