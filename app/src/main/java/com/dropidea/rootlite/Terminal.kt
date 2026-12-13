package com.dropidea.rootlite

import android.content.Context
import android.content.Intent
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

