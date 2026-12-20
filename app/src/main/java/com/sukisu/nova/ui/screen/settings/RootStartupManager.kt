package com.sukisu.nova.ui.screen.settings

import com.sukisu.nova.ui.util.getRootShell
import com.sukisu.nova.ui.util.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Installs a small, dedicated KernelSU module whose service.sh launches the
 * manager after boot. The module is isolated from other modules and can be
 * removed completely from this setting.
 */
object RootStartupManager {
    private const val MODULE_DIR = "/data/adb/modules/saltfish_shell_autostart"

    suspend fun isEnabled(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val shell = getRootShell()
            if (!shell.isRoot) return@runCatching false
            val result = shell.newJob()
                .add("[ -f ${MODULE_DIR}/module.prop ] && [ -x ${MODULE_DIR}/service.sh ] && [ ! -e ${MODULE_DIR}/disable ] && [ ! -e ${MODULE_DIR}/remove ] && echo enabled")
                .exec()
            result.isSuccess && result.out.any { it.trim() == "enabled" }
        }.getOrDefault(false)
    }

    suspend fun setEnabled(enabled: Boolean, packageName: String) = withContext(Dispatchers.IO) {
        require(packageName.matches(Regex("[A-Za-z0-9_.]+"))) { "Invalid application package name" }
        val shell = getRootShell()
        val identity = shell.newJob().add("id -u").exec()
        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
            "Root permission was not granted"
        }

        val command = if (enabled) {
            val moduleProp = listOf(
                "id=saltfish_shell_autostart",
                "name=Saltfish Shell Boot Startup",
                "version=1.0",
                "versionCode=1",
                "author=Saltfish Shell",
                "description=Launch Saltfish Shell after system boot",
            )
            val service = listOf(
                "#!/system/bin/sh",
                "# Dedicated Saltfish Shell boot launcher",
                "( sleep 20; am start -n ${packageName}/.ui.MainActivity >/dev/null 2>&1 ) >/dev/null 2>&1 &",
            )
            "mkdir -p ${MODULE_DIR.shellQuote()} && rm -f ${"${MODULE_DIR}/disable".shellQuote()} ${"${MODULE_DIR}/remove".shellQuote()} && " +
                "printf '%s\\n' ${moduleProp.joinToString(" ") { it.shellQuote() }} > ${"${MODULE_DIR}/module.prop".shellQuote()} && " +
                "printf '%s\\n' ${service.joinToString(" ") { it.shellQuote() }} > ${"${MODULE_DIR}/service.sh".shellQuote()} && " +
                "chmod 0755 ${"${MODULE_DIR}/service.sh".shellQuote()} && " +
                "touch ${"${MODULE_DIR}/skip_mount".shellQuote()} && " +
                "test -s ${"${MODULE_DIR}/module.prop".shellQuote()} && test -x ${"${MODULE_DIR}/service.sh".shellQuote()}"
        } else {
            "rm -rf ${MODULE_DIR.shellQuote()} && test ! -e ${MODULE_DIR.shellQuote()}"
        }

        val result = shell.newJob().add(command).exec()
        check(result.isSuccess) {
            result.err.joinToString("\n").ifBlank { "Unable to update the KernelSU boot module" }
        }
        if (enabled) {
            val verify = shell.newJob()
                .add("[ -f ${MODULE_DIR}/module.prop ] && [ -x ${MODULE_DIR}/service.sh ] && [ ! -e ${MODULE_DIR}/disable ] && [ ! -e ${MODULE_DIR}/remove ]")
                .exec()
            check(verify.isSuccess) { "Boot module verification failed" }
        }
    }
}
