package com.sukisu.nova.adb

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import java.util.Locale

/**
 * ColorOS / Realme UI / OxygenOS expose "Disable permission monitoring" through the
 * global setting `disable_permission_monitor` (1 = enabled). When it is off, ADB
 * shell commands such as `pm grant` can be rejected by the OEM security center.
 */
object PermissionMonitor {
    const val GLOBAL_KEY = "disable_permission_monitor"

    fun isOplusDevice(): Boolean {
        val identity = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.PRODUCT}".lowercase(Locale.ROOT)
        return listOf("oppo", "realme", "oneplus", "oplus").any(identity::contains)
    }

    fun isDisabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, GLOBAL_KEY, 0) == 1
    }.getOrDefault(false)

    /** Only Oplus devices have this developer switch. */
    fun shouldWarn(context: Context): Boolean = isOplusDevice() && !isDisabled(context)

    fun openDeveloperOptions(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }
}
