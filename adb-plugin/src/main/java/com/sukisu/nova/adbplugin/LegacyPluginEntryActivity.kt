package com.sukisu.nova.adbplugin

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * 老版本插件桌面图标/快捷方式的兼容入口。
 * 新版本不再声明 LAUNCHER，因此桌面不会出现图标；如果旧图标仍被启动，
 * 这里直接跳转 Saltfish Shell，找不到主应用也不闪退。
 */
class LegacyPluginEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchIntent = packageManager.getLaunchIntentForPackage(MAIN_APP_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (launchIntent != null) {
            runCatching { startActivity(launchIntent) }
                .onFailure { Toast.makeText(this, "咸鱼 ADB 服务插件已改为后台运行，请打开 Saltfish Shell 使用。", Toast.LENGTH_LONG).show() }
        } else {
            Toast.makeText(
                this,
                "咸鱼 ADB 服务插件已改为后台运行。请打开 Saltfish Shell，在配对页面中使用插件。",
                Toast.LENGTH_LONG,
            ).show()
        }
        finish()
    }

    private companion object {
        const val MAIN_APP_PACKAGE = "com.sukisu.nova"
    }
}