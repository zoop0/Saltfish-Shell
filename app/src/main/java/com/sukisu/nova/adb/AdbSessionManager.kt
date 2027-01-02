package com.sukisu.nova.adb

import com.sukisu.nova.adbplugin.AdbPluginManager
import org.json.JSONObject

data class AdbShellExecutionResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int?,
)

/**
 * Shell 会话门面：ADB 无线调试全部由插件的 Stellar 无线调试框架承载，
 * 本类只保留“插件会话 / Root 会话”两种真实通道，不再保存自有 ADB socket。
 */
object AdbSessionManager {
    const val EXIT_STATUS_UNKNOWN = -1
    private val stateLock = Any()
    private val commandLock = Any()
    private var rootActive = false
    private var rootPermanent = false
    private var rootViaPlugin = false
    private var pluginActive = false
    private var shizukuActive = false
    private var pluginPingFailures = 0
    @Volatile
    private var activeRootProcess: Process? = null

    fun installPluginSession() {
        synchronized(stateLock) { pluginPingFailures = 0 }
        synchronized(commandLock) {
            destroyRootProcess()
            synchronized(stateLock) {
                rootActive = false
                rootPermanent = false
                rootViaPlugin = false
                shizukuActive = false
                pluginActive = true
            }
        }
    }

    fun installRoot(permanent: Boolean, viaPlugin: Boolean = false) {
        synchronized(commandLock) {
            destroyRootProcess()
            val wasPlugin = synchronized(stateLock) { pluginActive }
            if (wasPlugin) AdbPluginManager.disconnectAsync()
            synchronized(stateLock) {
                pluginActive = false
                shizukuActive = false
                rootActive = true
                rootPermanent = permanent
                rootViaPlugin = viaPlugin
            }
        }
    }

    /** 通过已安装并授权的 Shizuku 服务获取 shell 通道。 */
    fun installShizukuSession() {
        synchronized(commandLock) {
            destroyRootProcess()
            synchronized(stateLock) {
                rootActive = false
                rootPermanent = false
                rootViaPlugin = false
                pluginActive = false
                shizukuActive = true
            }
        }
    }

    fun isConnected(): Boolean = synchronized(stateLock) { rootActive || pluginActive || shizukuActive }
    fun isRootBackend(): Boolean = synchronized(stateLock) { rootActive }
    fun isRootViaPlugin(): Boolean = synchronized(stateLock) { rootActive && rootViaPlugin }
    fun isShizukuBackend(): Boolean = synchronized(stateLock) { shizukuActive }
    fun isPermanentRootBackend(): Boolean = synchronized(stateLock) { rootActive && rootPermanent }
    fun markAlive() { synchronized(stateLock) { pluginPingFailures = 0 } }

    fun ping(): Boolean = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) return@synchronized true
        if (synchronized(stateLock) { shizukuActive }) {
            val alive = runCatching { ShizukuShell.checkPermission() && ShizukuShell.pingBinder() }.getOrDefault(false)
            if (!alive) synchronized(stateLock) { shizukuActive = false }
            return@synchronized alive
        }
        if (synchronized(stateLock) { pluginActive }) {
            val probe = AdbPluginManager.executeBlocking("id", 12_000L)
            val realUid = Regex("uid=(\\d+)")
                .find(probe.json?.optString("stdout").orEmpty())
                ?.groupValues?.get(1)?.toIntOrNull()
            if (probe.ok && realUid == 2000) {
                synchronized(stateLock) { pluginPingFailures = 0 }
                return@synchronized true
            }
            val failures = synchronized(stateLock) {
                pluginPingFailures += 1
                if (pluginPingFailures >= 3 && pluginActive) pluginActive = false
                pluginPingFailures
            }
            return@synchronized failures < 3
        }
        false
    }

    fun execute(command: String): String = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) return@synchronized runRootCommand(command)
        if (synchronized(stateLock) { shizukuActive }) return@synchronized ShizukuShell.exec(command)
        if (synchronized(stateLock) { pluginActive }) {
            val output = runPluginCommand(command)
            markAlive()
            return@synchronized output
        }
        error("ADB shell is not connected")
    }

    fun executeStreaming(command: String, onOutput: (String) -> Unit): String = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) {
            val result = runRootStreamingWithExit(command, onStdout = onOutput, onStderr = onOutput)
            return@synchronized result.stdout + result.stderr
        }
        if (synchronized(stateLock) { shizukuActive }) {
            val result = ShizukuShell.execStreaming(command, onStdout = onOutput, onStderr = onOutput)
            return@synchronized result.stdout + result.stderr
        }
        if (synchronized(stateLock) { pluginActive }) {
            val result = AdbPluginManager.executeBlocking(command, 200_000L)
            if (!result.ok) error(result.message.ifBlank { "ADB shell 执行失败" })
            val json = result.json
            val text = json?.optString("stdout").orEmpty() + json?.optString("stderr").orEmpty()
            markAlive()
            if (text.isNotEmpty()) onOutput(text)
            return@synchronized text
        }
        error("ADB shell is not connected")
    }

    fun executeStreamingWithExit(
        command: String,
        onOutput: (isStderr: Boolean, text: String) -> Unit,
    ): AdbShellExecutionResult = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) {
            return@synchronized runRootStreamingWithExit(command, onStdout = { onOutput(false, it) }, onStderr = { onOutput(true, it) })
        }
        if (synchronized(stateLock) { shizukuActive }) {
            return@synchronized ShizukuShell.execStreaming(command, onStdout = { onOutput(false, it) }, onStderr = { onOutput(true, it) })
        }
        if (synchronized(stateLock) { pluginActive }) {
            val result = AdbPluginManager.executeBlocking(command, 200_000L)
            if (!result.ok) error(result.message.ifBlank { "ADB shell 执行失败" })
            val json = result.json
            val stdout = json?.optString("stdout").orEmpty()
            val stderr = json?.optString("stderr").orEmpty()
            markAlive()
            if (stdout.isNotEmpty()) onOutput(false, stdout)
            if (stderr.isNotEmpty()) onOutput(true, stderr)
            return@synchronized AdbShellExecutionResult(
                stdout = stdout,
                stderr = stderr,
                exitCode = json?.optInt("exitCode", EXIT_STATUS_UNKNOWN),
            )
        }
        error("ADB shell is not connected")
    }

    fun cancelActiveCommand(): Boolean {
        if (synchronized(stateLock) { rootActive }) {
            runCatching { activeRootProcess?.destroy() }
            return true
        }
        return false
    }

    fun close() {
        val wasPlugin = synchronized(stateLock) {
            rootActive = false
            rootPermanent = false
            rootViaPlugin = false
            shizukuActive = false
            pluginPingFailures = 0
            val was = pluginActive
            pluginActive = false
            was
        }
        if (wasPlugin) AdbPluginManager.disconnectAsync()
        destroyRootProcess()
    }

    private fun runPluginCommand(command: String): String {
        val result = AdbPluginManager.executeBlocking(command, 200_000L)
        if (!result.ok) error(result.message.ifBlank { "ADB shell 执行失败" })
        val json = result.json
        return json?.optString("stdout").orEmpty() + json?.optString("stderr").orEmpty()
    }

    private fun destroyRootProcess() {
        val process = activeRootProcess
        activeRootProcess = null
        runCatching { process?.destroy() }
    }

    private fun runRootCommand(command: String): String {
        if (synchronized(stateLock) { rootViaPlugin }) {
            val result = AdbPluginManager.executeRootBlocking(command, 200_000L)
            if (!result.ok) error(result.message.ifBlank { "插件 Root 执行失败" })
            val json = result.json
            return json?.optString("stdout").orEmpty() + json?.optString("stderr").orEmpty()
        }
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        activeRootProcess = process
        return try {
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            process.waitFor()
            output
        } finally {
            if (activeRootProcess === process) activeRootProcess = null
            runCatching { process.destroy() }
        }
    }

    private fun runRootStreamingWithExit(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): AdbShellExecutionResult {
        if (synchronized(stateLock) { rootViaPlugin }) {
            val result = AdbPluginManager.executeRootBlocking(
                command,
                200_000L,
                onOutput = { line -> onStdout("$line\n") },
            )
            if (!result.ok) error(result.message.ifBlank { "插件 Root 执行失败" })
            val json = result.json
            val pluginStdout = json?.optString("stdout").orEmpty()
            val pluginStderr = json?.optString("stderr").orEmpty()
            if (pluginStderr.isNotEmpty()) onStderr(pluginStderr)
            return AdbShellExecutionResult(
                stdout = pluginStdout,
                stderr = pluginStderr,
                exitCode = json?.optInt("exitCode", EXIT_STATUS_UNKNOWN),
            )
        }
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(false).start()
        activeRootProcess = process
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val callbackLock = Any()
        val stderrThread = Thread {
            runCatching {
                process.errorStream.reader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count <= 0) break
                        val chunk = String(buffer, 0, count)
                        synchronized(callbackLock) { stderr.append(chunk); onStderr(chunk) }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            process.inputStream.reader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(2048)
                while (true) {
                    val count = reader.read(buffer)
                    if (count <= 0) break
                    val chunk = String(buffer, 0, count)
                    synchronized(callbackLock) { stdout.append(chunk); onStdout(chunk) }
                }
            }
            val exit = process.waitFor()
            stderrThread.join(1_000L)
            return AdbShellExecutionResult(stdout.toString(), stderr.toString(), exit)
        } finally {
            if (activeRootProcess === process) activeRootProcess = null
            runCatching { process.destroy() }
        }
    }
}
