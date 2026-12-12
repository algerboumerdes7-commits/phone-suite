package com.dropidea.rootlite

import android.app.usage.UsageStatsManager
import android.content.Context

object UsageRepo {
    /** آخر وقت استعمال لكل حزمة خلال 30 يومًا، أو null إن لم تُمنح الصلاحية. */
    fun scan(ctx: Context): Map<String, Long>? {
        return try {
            val m = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val list = m.queryUsageStats(UsageStatsManager.INTERVAL_BEST, now - 30L * 86_400_000L, now)
            if (list.isNullOrEmpty()) return null
            val out = HashMap<String, Long>()
            for (u in list) {
                if (u.lastTimeUsed <= 0) continue
                val old = out[u.packageName]
                if (old == null || u.lastTimeUsed > old) out[u.packageName] = u.lastTimeUsed
            }
            out
        } catch (e: Exception) { null }
    }

    suspend fun grant(ctx: Context): String =
        Shell.summary("appops set ${ctx.packageName} GET_USAGE_STATS allow")
}
