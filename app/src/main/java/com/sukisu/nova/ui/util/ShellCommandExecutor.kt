package com.sukisu.nova.ui.util

import com.sukisu.nova.adb.AdbSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs through the active ADB Shell session when available, otherwise through an explicitly granted Root shell.
 */
object ShellCommandExecutor {
    suspend fun execute(command: String, requireRoot: Boolean = false): String = withContext(Dispatchers.IO) {
        require(command.isNotBlank()) { "Command cannot be empty" }
        if (!requireRoot && AdbSessionManager.isConnected()) {
            return@withContext AdbSessionManager.execute(command)
        }
        val shell = getRootShell()
        val identity = shell.newJob().add("id -u").exec()
        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
            "No active ADB Shell session or Root authorization"
        }
        val result = shell.newJob().add(command).exec()
        val output = (result.out + result.err).joinToString("\n")
        check(result.isSuccess) { output.ifBlank { "Shell command failed" } }
        output
    }
}
