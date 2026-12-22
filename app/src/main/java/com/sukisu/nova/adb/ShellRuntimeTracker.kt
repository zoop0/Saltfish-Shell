package com.sukisu.nova.adb

import android.content.Context

/**
 * Persists the accumulated time during which a verified UID 2000 ADB Shell
 * session is alive. Wall-clock timestamps survive app process recreation while
 * the foreground pairing service keeps the transport alive.
 */
object ShellRuntimeTracker {
    private const val PREFS = "saltfish_activation"
    private const val KEY_TOTAL_MS = "shell_runtime_total_ms"
    private const val KEY_STARTED_AT = "shell_runtime_started_at"

    fun start(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_STARTED_AT, 0L) == 0L) {
            prefs.edit().putLong(KEY_STARTED_AT, System.currentTimeMillis()).apply()
        }
    }

    fun stop(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        if (startedAt > 0L) {
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            prefs.edit()
                .putLong(KEY_TOTAL_MS, prefs.getLong(KEY_TOTAL_MS, 0L) + elapsed)
                .remove(KEY_STARTED_AT)
                .apply()
        }
    }

    fun elapsedMillis(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val total = prefs.getLong(KEY_TOTAL_MS, 0L)
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        return total + if (startedAt > 0L) {
            (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
        } else 0L
    }
}
