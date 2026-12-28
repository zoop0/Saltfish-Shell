package com.sukisu.nova.adbplugin

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Binder as AndroidBinder
import android.os.IBinder
import android.os.Process
import java.lang.SecurityException

/**
 * 兼容服务：个别 ROM 会在跨应用 signature 权限绑定时误判，导致主应用无法绑定
 * AdbPluginService。此时回退到此导出服务。它不声明 android:permission，
 * 但每个 Binder 事务都会校验调用方签名必须与插件自身一致（等同于签名级授权）。
 */
class AdbPluginCompatService : AdbPluginService() {
    override fun onBind(intent: Intent?): IBinder {
        val base = super.onBind(intent) as? IAdbPlugin.Stub
            ?: return super.onBind(intent)
        return object : Binder() {
            override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                if (!trustedCaller(AndroidBinder.getCallingUid())) {
                    reply?.writeException(SecurityException("caller signature is not trusted"))
                    return true
                }
                return base.onTransact(code, data, reply, flags)
            }
        }
    }

    private fun trustedCaller(uid: Int): Boolean {
        if (uid == Process.myUid()) return true
        val pm = applicationContext.packageManager
        val packages = pm.getPackagesForUid(uid) ?: return false
        return packages.any { pkg ->
            runCatching { pm.checkSignatures(packageName, pkg) == PackageManager.SIGNATURE_MATCH }.getOrDefault(false)
        }
    }
}
