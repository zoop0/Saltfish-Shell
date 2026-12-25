package com.sukisu.nova.adb

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Single source of truth for whether the verified Shell (uid 2000) session is active.
 * Uses the same rules as the home hero card and activation screen: the activation
 * marker must exist, the backend must still be connected, and the recorded boot
 * must match the current boot so a stale prefs entry cannot unlock Shell pages.
 */
object ShellActivation {
    fun isActive(context: Context): Boolean {
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("activated", false)) return false
        val backendAlive = when (prefs.getString("backend", "")) {
            "adb_shell" -> AdbSessionManager.isConnected()
            "root" -> true
            else -> false
        }
        if (!backendAlive) return false
        val started = prefs.getLong("activated_elapsed_realtime", 0L)
        if (started <= 0L || started > SystemClock.elapsedRealtime()) return false
        val savedBoot = prefs.getInt("activation_boot_count", -1)
        val currentBoot = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        return (currentBoot < 0 && savedBoot < 0) || savedBoot == currentBoot
    }
}