package com.sukisu.nova.adbplugin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机或插件更新后恢复前台保活服务；只有存在已保存的无线调试会话时才启动。 */
class AdbBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences("adb_plugin_keys", Context.MODE_PRIVATE)
        val savedPort = prefs.getString("tcpip_port", "").orEmpty().toIntOrNull() ?: -1
        val hasSession = prefs.getInt("last_connect_port", -1) in 1..65535 ||
            savedPort in 1..65535
        if (hasSession) AdbKeepAliveService.start(context)
    }
}
