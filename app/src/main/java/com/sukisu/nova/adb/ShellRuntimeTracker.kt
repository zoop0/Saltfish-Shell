package com.sukisu.nova.adb

import android.content.Context

/**
 * Persists only time during which the authenticated UID 2000 ADB Shell transport
 * is alive. Each read checkpoints elapsed time so a process death cannot turn
 * the disconnected interval into fictitious runtime on the next launch.
 */
object ShellRuntimeTracker {
    private const val PREFS = "saltfish_activation"
    private const val KEY_TOTAL_MS = "shell_runtime_total_ms"
    private const val KEY_STARTED_AT = "shell_runtime_started_at"

    private val lock = Any()

    fun start(context: Context) = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_STARTED_AT, 0L) == 0L) {
            prefs.edit().putLong(KEY_STARTED_AT, System.currentTimeMillis()).apply()
        }
    }

    fun stop(context: Context) = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        if (startedAt > 0L) {
            val elapsed = if (AdbSessionManager.isConnected()) {
                (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            } else 0L
            prefs.edit()
                .putLong(KEY_TOTAL_MS, prefs.getLong(KEY_TOTAL_MS, 0L) + elapsed)
                .remove(KEY_STARTED_AT)
                .apply()
        }
    }

    fun elapsedMillis(context: Context): Long = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val total = prefs.getLong(KEY_TOTAL_MS, 0L)
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        if (startedAt <= 0L) return@synchronized total

        if (!AdbSessionManager.isConnected()) {
            // The transport is gone. Discard the interval since the last
            // checkpoint rather than counting time spent disconnected.
            prefs.edit().remove(KEY_STARTED_AT).apply()
            return@synchronized total
        }

        val now = System.currentTimeMillis()
        val elapsed = (now - startedAt).coerceAtLeast(0L)
        prefs.edit()
            .putLong(KEY_TOTAL_MS, total + elapsed)
            .putLong(KEY_STARTED_AT, now)
            .apply()
        total + elapsed
    }
}
