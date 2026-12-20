package com.sukisu.nova.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

class DynamicIslandBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("saltfish_dynamic_island", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false) || !prefs.getBoolean("persistent", false)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) return
        // A reboot ends any in-flight pairing session. Do not restore a stale
        // "connected" or "success" capsule as if the old ADB session still existed.
        context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE).edit()
            .putString("state", "idle")
            .remove("found_port")
            .apply()
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, DynamicIslandOverlayService::class.java))
        }.onFailure {
            Log.w("SaltfishDynamicIsland", "Unable to restore persistent island after boot", it)
        }
    }
}
