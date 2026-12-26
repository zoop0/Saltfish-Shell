package com.sukisu.nova.adb

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs the two post-activation commands for every activation method:
 * 1. upgrade any installed Shizuku service with its official ADB start script (silently skipped if absent);
 * 2. enable the OEM "Disable permission monitoring" global switch.
 * A bottom toast confirms the Shell permission is ready.
 */
object ShellPostActivation {
    private const val TAG = "ShellPostActivation"
    const val KEY_NOTICE_AT = "post_activation_notice_at"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun runAsync(context: Context, showToast: Boolean = true) {
        val appContext = context.applicationContext
        scope.launch {
            val started = runCatching {
                // 1) Shizuku official ADB start command (v11.2+). Only run when the app is installed.
                val shizukuInstalled = runCatching {
                    AdbSessionManager.execute("pm path moe.shizuku.privileged.api")
                }.getOrDefault("").isNotBlank()
                if (shizukuInstalled) {
                    runCatching {
                        AdbSessionManager.execute(
                            "sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh",
                        )
                    }.onFailure { Log.w(TAG, "Shizuku start command failed", it) }
                }
                // 2) ColorOS / Realme UI: disable permission monitoring for ADB operations.
                runCatching {
                    AdbSessionManager.execute("settings put global ${PermissionMonitor.GLOBAL_KEY} 1")
                }.onFailure { Log.w(TAG, "Unable to enable disable_permission_monitor", it) }
                true
            }.getOrDefault(false)
            if (!started) return@launch
            appContext.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_NOTICE_AT, System.currentTimeMillis())
                .commit()
            if (showToast) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appContext, "已成功获取权限", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
