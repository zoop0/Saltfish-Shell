package com.sukisu.nova.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Restores the ADB Shell session after a reboot when the user enabled
 * "start on boot" and a pairing key already exists.
 *
 * Best-effort: wireless debugging is normally turned off by the system after a
 * reboot, so without a rooted path to re-enable it the reconnect may fail and
 * the user reconnects manually. This receiver never fakes activation — the
 * pairing service still verifies UID 2000 before marking the shell active.
 */
class ShellBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val autostartPrefs = context.getSharedPreferences(PREFS_AUTOSTART, Context.MODE_PRIVATE)
        if (!autostartPrefs.getBoolean(KEY_ENABLED, false)) return

        val keyPrefs = context.getSharedPreferences(ADB_KEY_PREFS, Context.MODE_PRIVATE)
        val hasPairingKey = keyPrefs.getBoolean(KEY_PAIRED, false)
        // Android 10 TCP direct mode has no pairing key; its saved endpoint is
        // enough to attempt a reconnect after reboot (adb tcpip may have reset,
        // in which case the activation page explains how to run it again).
        val hasSavedTcpEndpoint = AdbSavedConnections.load(context).isNotEmpty()
        if (!hasPairingKey && !hasSavedTcpEndpoint) return

        // A reboot ends any in-flight pairing session; clear stale state so the
        // activation screen does not show a phantom "connected" status.
        context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE).edit()
            .putString("state", "idle")
            .remove("found_host")
            .remove("found_port")
            .apply()

        runCatching {
            ContextCompat.startForegroundService(context, AdbPairingService.reconnectIntent(context))
        }.onFailure {
            Log.w("SaltfishShellBoot", "Unable to auto-restore Shell after boot", it)
        }
    }

    companion object {
        const val PREFS_AUTOSTART = "saltfish_shell_boot_autostart"
        const val KEY_ENABLED = "enabled"
        // Reuse the same key store the pairing service writes after a successful
        // pairing, so the marker is always consistent.
        private const val ADB_KEY_PREFS = "saltfish_adb_keys"
        private const val KEY_PAIRED = "paired"
    }
}
