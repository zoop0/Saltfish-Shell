package com.sukisu.nova.ui.screen.settings

import android.content.Context
import android.os.Process
import com.sukisu.nova.ui.util.createRootShell
import com.sukisu.nova.ui.util.getKsuDaemonPath
import com.sukisu.nova.ui.util.shellQuote
import com.sukisu.nova.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Installs one app-owned module for boot launch. The four bundled scripts keep
 * permanent-root and KernelSU temporary-root handling explicit and isolated.
 */
object RootStartupManager {
    private const val MODULE_DIR = "/data/adb/modules/saltfish_shell_autostart"
    private const val PREFS = "saltfish_root_startup"
    private const val KEY_ENABLED = "enabled"

    suspend fun isEnabled(context: Context): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        runCatching {
            createRootShell().use { shell ->
                val identity = shell.newJob().add("id -u").exec()
                if (!identity.isSuccess || identity.out.lastOrNull()?.trim() != "0") {
                    return@runCatching prefs.getBoolean(KEY_ENABLED, false)
                }
                val result = shell.newJob()
                    .add("[ -s ${MODULE_DIR}/module.prop ] && [ -x ${MODULE_DIR}/service.sh ] && [ ! -e ${MODULE_DIR}/disable ] && [ ! -e ${MODULE_DIR}/remove ]")
                    .exec()
                val enabled = result.isSuccess
                prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
                enabled
            }
        }.getOrElse { prefs.getBoolean(KEY_ENABLED, false) }
    }

    suspend fun setEnabled(enabled: Boolean, packageName: String, context: Context) = withContext(Dispatchers.IO) {
        require(packageName.matches(Regex("[A-Za-z0-9_.]+"))) { "Invalid application package name" }
        createRootShell().use { shell ->
            val identity = shell.newJob().add("id -u").exec()
            check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
                context.getString(R.string.settings_root_autostart_root_required)
            }

            val uid = Process.myUid()
            val daemonPath = getKsuDaemonPath()
            val managerProbe = shell.newJob().add("${daemonPath.shellQuote()} module list").exec()
            check(managerProbe.isSuccess) {
                context.getString(R.string.settings_root_autostart_manager_unsupported)
            }
            val temporaryStatusResult = shell.newJob()
                .add("${daemonPath.shellQuote()} temporary-root status $uid").exec()
            check(temporaryStatusResult.isSuccess) {
                context.getString(R.string.settings_root_autostart_status_unavailable)
            }
            val temporaryStatus = temporaryStatusResult.out.lastOrNull()?.trim().orEmpty()
            check(temporaryStatus.isNotBlank() && temporaryStatus != "unknown") {
                context.getString(R.string.settings_root_autostart_status_unknown)
            }
            val temporaryRoot = temporaryStatus == "timed" || temporaryStatus == "boot"
            check(!enabled || temporaryStatus != "timed") {
                context.getString(R.string.settings_root_autostart_timed_root)
            }
            val assetName = when {
                enabled && temporaryRoot -> "scripts/enable_temporary_root.sh"
                !enabled && temporaryRoot -> "scripts/disable_temporary_root.sh"
                enabled -> "scripts/enable_normal_root.sh"
                else -> "scripts/disable_normal_root.sh"
            }
            val args = when (assetName) {
                "scripts/enable_temporary_root.sh" ->
                    listOf(packageName, daemonPath, uid.toString())
                "scripts/disable_temporary_root.sh" ->
                    listOf(daemonPath, uid.toString())
                "scripts/enable_normal_root.sh" -> listOf(packageName)
                else -> emptyList()
            }

            val script = File.createTempFile("saltfish-root-startup-", ".sh", context.cacheDir)
            try {
                context.assets.open(assetName).use { input ->
                    script.outputStream().use { output -> input.copyTo(output) }
                }
                val command = (listOf("sh", script.absolutePath) + args).joinToString(" ") { it.shellQuote() }
                val result = shell.newJob().add(command).exec()
                check(result.isSuccess) {
                    result.err.joinToString("\n").ifBlank {
                        context.getString(R.string.settings_root_autostart_script_failed, result.code)
                    }
                }

                val verifyCommand = if (enabled) {
                    "[ -s ${MODULE_DIR}/module.prop ] && [ -x ${MODULE_DIR}/service.sh ] && [ ! -e ${MODULE_DIR}/disable ] && [ ! -e ${MODULE_DIR}/remove ]"
                } else {
                    "[ ! -e ${MODULE_DIR} ]"
                }
                val verify = shell.newJob().add(verifyCommand).exec()
                check(verify.isSuccess) {
                    context.getString(if (enabled) R.string.settings_root_autostart_verify_failed else R.string.settings_root_autostart_cleanup_failed)
                }
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, enabled).apply()
            } finally {
                script.delete()
            }
        }
    }
}
