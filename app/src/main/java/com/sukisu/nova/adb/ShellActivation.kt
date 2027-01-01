package com.sukisu.nova.adb

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Single source of truth for whether the verified Shell (ADB uid 2000 or real
 * Root uid 0) session is active. Uses the same rules as the home hero card and
 * activation screen: the activation marker must exist, the backend must still
 * be connected, and the recorded boot must match so a stale entry cannot
 * unlock Shell pages.
 */
object ShellActivation {
    fun backendLabel(context: Context): String {
        if (AdbSessionManager.isShizukuBackend()) return "UID 2000 · Shizuku 激活"
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        return when (prefs.getString("backend", "adb_shell")) {
            "root" -> "UID 0 · Root 模式"
            "jailbreak" -> "UID 0 · 越狱模式"
            else -> "UID 2000 · 后端 ADB Shell"
        }
    }

    fun uidLabel(context: Context): String {
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        return when (prefs.getString("backend", "adb_shell")) {
            "root", "jailbreak" -> "UID 0"
            else -> "UID 2000"
        }
    }

    fun isActive(context: Context): Boolean {
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("activated", false)) return false
        val backend = prefs.getString("backend", "")
        if (backend != "adb_shell" && backend != "root" && backend != "jailbreak") return false
        if (!AdbSessionManager.isConnected()) return false
        val shellUid = prefs.getInt("shell_uid", -1)
        when (backend) {
            "adb_shell" -> if (shellUid != 2000) return false
            "root", "jailbreak" -> {
                if (shellUid != 0) return false
                if (!AdbSessionManager.isRootBackend()) return false
            }
        }
        val started = prefs.getLong("activated_elapsed_realtime", 0L)
        if (started <= 0L || started > SystemClock.elapsedRealtime()) return false
        val savedBoot = prefs.getInt("activation_boot_count", -1)
        val currentBoot = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        return (currentBoot < 0 && savedBoot < 0) || savedBoot == currentBoot
    }
}