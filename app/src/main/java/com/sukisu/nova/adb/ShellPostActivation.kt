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
 * Runs the single fast post-activation command:
 * enable the OEM "Disable permission monitoring" global switch so ADB Shell
 * operations are not blocked on ColorOS / Realme UI.
 *
 * The old Shizuku `start.sh` step was removed: that script keeps the Shizuku
 * server process alive, so executing it through our ADB shell held the shared
 * command lock (and tied Shizuku's lifetime to our session). Saltfish Shell
 * has its own Shell backend and must never block activation on Shizuku.
 */
object ShellPostActivation {
    private const val TAG = "ShellPostActivation"
    const val KEY_NOTICE_AT = "post_activation_notice_at"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun runAsync(context: Context, showToast: Boolean = true) {
        val appContext = context.applicationContext
        scope.launch {
            val started = runCatching {
                // ColorOS / Realme UI: disable permission monitoring for ADB operations.
                AdbSessionManager.execute("settings put global ${PermissionMonitor.GLOBAL_KEY} 1")
                true
            }.onFailure { Log.w(TAG, "Unable to enable disable_permission_monitor", it) }.getOrDefault(false)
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
