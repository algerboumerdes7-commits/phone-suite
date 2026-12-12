package com.dropidea.rootlite

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** يحفظ ما عطّلته أو حذفته، وسجلًا بالعمليات، ليمكن استعادته لاحقًا. */
object History {
    private var ctx: Context? = null
    private var prefs: SharedPreferences? = null

    var changes by mutableStateOf<List<Change>>(emptyList())
        private set
    var log by mutableStateOf<List<LogEntry>>(emptyList())
        private set

    fun init(c: Context) {
        ctx = c.applicationContext
        val p = c.applicationContext.getSharedPreferences("rootlite_history", Context.MODE_PRIVATE)
        prefs = p
        changes = HistoryCodec.decodeChanges(p.getString("changes", "") ?: "")
        log = HistoryCodec.decodeLog(p.getString("log", "") ?: "")
    }

    @Suppress("DEPRECATION")
    private fun labelOf(pkg: String): String = try {
        val pm = ctx!!.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.GET_UNINSTALLED_PACKAGES)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun save() {
        prefs?.edit()
            ?.putString("changes", HistoryCodec.encodeChanges(changes))
            ?.putString("log", HistoryCodec.encodeLog(log))
            ?.apply()
    }

    private fun addLog(action: String, pkg: String, label: String) {
        log = (listOf(LogEntry(System.currentTimeMillis(), action, pkg, label)) + log).take(200)
    }

    /** بعد نجاح تعطيل أو حذف. */
    @Synchronized
    fun applied(pkg: String, kind: ChangeKind) {
        if (ctx == null) return
        val label = labelOf(pkg)
        changes = changes.filter { it.pkg != pkg } + Change(pkg, label, kind)
        addLog(if (kind == ChangeKind.DISABLED) "تعطيل" else "حذف", pkg, label)
        save()
    }

    /** بعد نجاح تفعيل أو استعادة. */
    @Synchronized
    fun reverted(pkg: String, action: String) {
        if (ctx == null) return
        val label = labelOf(pkg)
        changes = changes.filter { it.pkg != pkg }
        addLog(action, pkg, label)
        save()
    }
}
