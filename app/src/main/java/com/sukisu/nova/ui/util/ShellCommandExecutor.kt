package com.sukisu.nova.ui.util

import com.sukisu.nova.adb.AdbSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Executes ordinary commands only through the verified ADB Shell session.
 * Operations that truly need UID 0 must opt in with requireRoot = true.
 */
object ShellCommandExecutor {
    suspend fun execute(command: String, requireRoot: Boolean = false): String = withContext(Dispatchers.IO) {
        require(command.isNotBlank()) { "Command cannot be empty" }

        if (!requireRoot) {
            check(AdbSessionManager.isConnected()) {
                "ADB Shell permission is not active. Activate Shell first."
            }
            return@withContext AdbSessionManager.execute(command)
        }

        val rootShell = getRootShell()
        val identity = rootShell.newJob().add("id -u").exec()
        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
            "This operation requires an explicitly authorized Root shell"
        }
        val result = rootShell.newJob().add(command).exec()
        val output = (result.out + result.err).joinToString("\n")
        check(result.isSuccess) { output.ifBlank { "Root command failed" } }
        output
    }
}
