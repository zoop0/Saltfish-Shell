package com.sukisu.nova.adb

import com.sukisu.nova.adbplugin.AdbPluginManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit

data class AdbShellExecutionResult(
    val stdout: String,
    val stderr: String,
    /** Null only when the daemon requires the legacy shell protocol. */
    val exitCode: Int?,
)

/**
 * Keeps either the verified ADB TLS transport or a real Root (su) transport alive.
 * Commands are serialized because ADB packets share one socket / root processes
 * are executed one at a time.
 */
object AdbSessionManager {
    private val stateLock = Any()
    private val commandLock = Any()
    private var client: AdbClient? = null
    private var rootActive = false
    private var rootPermanent = false
    private var pluginActive = false
    private var pluginPingFailures = 0
    @Volatile
    private var activeRootProcess: Process? = null

    /** 使用「咸鱼 ADB 服务插件」的已验证连接作为 Shell 通道。 */
    fun installPluginSession() {
        synchronized(stateLock) { pluginPingFailures = 0 }
        synchronized(commandLock) {
            destroyRootProcess()
            val previous = synchronized(stateLock) {
                rootActive = false
                rootPermanent = false
                pluginActive = true
                client.also { client = null }
            }
            previous?.close()
        }
    }

    fun install(newClient: AdbClient) {
        synchronized(commandLock) {
            destroyRootProcess()
            val wasPlugin = synchronized(stateLock) { pluginActive }
            if (wasPlugin) AdbPluginManager.disconnectAsync()
            val previous = synchronized(stateLock) {
                rootActive = false
                rootPermanent = false
                pluginActive = false
                client.also { client = newClient }
            }
            previous?.close()
        }
    }

    /** Switches the active command transport to the device's real `su` binary. */
    fun installRoot(permanent: Boolean) {
        synchronized(commandLock) {
            destroyRootProcess()
            val wasPlugin = synchronized(stateLock) { pluginActive }
            if (wasPlugin) AdbPluginManager.disconnectAsync()
            val previous = synchronized(stateLock) {
                val old = client
                client = null
                pluginActive = false
                rootActive = true
                rootPermanent = permanent
                old
            }
            previous?.close()
        }
    }

    fun isConnected(): Boolean = synchronized(stateLock) { client != null || rootActive || pluginActive }

    fun isRootBackend(): Boolean = synchronized(stateLock) { rootActive }

    fun isPermanentRootBackend(): Boolean = synchronized(stateLock) { rootActive && rootPermanent }

    /**
     * A short legacy-shell echo keeps the wireless ADB transport observable while idle.
     * It does not add user-visible terminal output or alter the persistent interactive session.
     *
     * The probe is deliberately non-destructive: a slow or timed-out echo under heavy CPU
     * load (for example while the Shell permission scanner is reading APK dex files) must
     * never tear down a healthy transport. A genuinely dead socket is dropped by the next
     * real command after its echo verification fails as well.
     */
    /**
     * A short legacy-shell echo keeps the wireless ADB transport observable while idle.
     * It does not add user-visible terminal output or alter the persistent interactive session.
     *
     * ADB's legacy shell stream has no request ids, so a timed-out probe would leave stale
     * packets behind and corrupt the next command: on a real timeout the socket is dropped
     * and can be reconnected. Callers avoid probing while the CPU-heavy permission scan is
     * running (ShellTargetScanner.isScanning), which was the original false-timeout trigger.
     */
    /** 任意一次真实命令成功都说明传输存活，重置连续失败计数，避免授权/执行期间被误判断开。 */
    fun markAlive() {
        synchronized(stateLock) { pluginPingFailures = 0 }
    }

    fun ping(): Boolean = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) return@synchronized true
        if (synchronized(stateLock) { pluginActive }) {
            var ok = false
            // 插件进程被系统回收/ADB 空闲断线时，插件端会自动用上次端口重连；
            // 这里给两次机会，不能一次 echo 超时就永久把 Shell 判成断开。
            for (attempt in 0 until 2) {
                val command = if (attempt == 0) "echo __SALTFISH_ADB_HEALTH__" else "id"
                val result = AdbPluginManager.executeBlocking(command, if (attempt == 0) 15_000L else 20_000L)
                val detail = result.json?.optString("stdout").orEmpty()
                ok = if (attempt == 0) {
                    result.ok && detail.contains("__SALTFISH_ADB_HEALTH__")
                } else {
                    result.ok && detail.contains("uid=2000")
                }
                if (ok) break
                runCatching { Thread.sleep(180L) }
            }
            if (ok) {
                synchronized(stateLock) { pluginPingFailures = 0 }
                return@synchronized true
            }
            val failures = synchronized(stateLock) {
                pluginPingFailures += 1
                pluginPingFailures
            }
            // 插件会在真实命令失败时按已保存端口自动重连。保活探测偶发失败
            // （例如权限变更、设备负载高或扫描期间）不能撤销已授予的 Shell 会话；
            // 只有用户明确执行“断开连接”时才清除 pluginActive。
            Log.w("AdbSessionManager", "Plugin keep-alive probe failed ($failures); preserving activation")
            return@synchronized true
        }
        val active = synchronized(stateLock) { client } ?: return@synchronized false
        val marker = "__SALTFISH_ADB_HEALTH__"
        val output = StringBuilder()
        try {
            active.shellCommand(
                "echo $marker",
                readTimeoutMs = 20_000,
                listener = { bytes -> output.append(String(bytes, Charsets.UTF_8)) },
            )
            check(output.contains(marker)) { "ADB health check returned no marker" }
            true
        } catch (_: Throwable) {
            runCatching { active.close() }
            synchronized(stateLock) { if (client === active) client = null }
            false
        }
    }

    /**
     * A failed shell command does not necessarily mean the ADB transport died.
     * Verify with a tiny echo first; only drop the socket when that probe fails
     * too, so a single command error never turns into a false disconnect.
     */
    private fun dropIfTransportDead(active: AdbClient): Boolean {
        val marker = "__SALTFISH_ALIVE__"
        val output = StringBuilder()
        val alive = runCatching {
            active.shellCommand(
                "echo $marker",
                readTimeoutMs = 8_000,
                listener = { bytes -> output.append(String(bytes, Charsets.UTF_8)) },
            )
            output.contains(marker)
        }.getOrDefault(false)
        if (!alive) dropClient(active)
        return alive
    }

    private fun dropClientIfDead(active: AdbClient) {
        // Always probe after an error; a healthy socket must survive command failures.
        dropIfTransportDead(active)
    }

    fun execute(command: String): String = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) {
            return@synchronized runRootCommand(command)
        }
        if (synchronized(stateLock) { pluginActive }) {
            val output = runPluginCommand(command)
            markAlive()
            return@synchronized output
        }
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val output = ByteArrayOutputStream()
        try {
            active.shellCommand(command) { bytes -> output.write(bytes) }
        } catch (error: Throwable) {
            dropClientIfDead(active)
            throw error
        }
        String(output.toByteArray(), Charsets.UTF_8)
    }

    /** Drops a transport that actually failed a command so the UI unlocks for re-activation. */
    private fun dropClient(active: AdbClient) {
        runCatching { active.close() }
        synchronized(stateLock) { if (client === active) client = null }
    }

    /**
     * Streams decoded text chunks rather than rebuilding the entire accumulated
     * output for every ADB packet. The stateful decoder preserves UTF-8 characters
     * that happen to be split across packet boundaries.
     */
    fun executeStreaming(command: String, onOutput: (String) -> Unit): String = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) {
            val result = runRootStreamingWithExit(command, onStdout = onOutput, onStderr = onOutput)
            return@synchronized result.stdout + result.stderr
        }
        if (synchronized(stateLock) { pluginActive }) {
            val result = AdbPluginManager.executeBlocking(command, 120_000L)
            if (!result.ok) error(result.message.ifBlank { "ADB shell 执行失败" })
            val json = result.json
            val text = json?.optString("stdout").orEmpty() + json?.optString("stderr").orEmpty()
            markAlive()
            if (text.isNotEmpty()) onOutput(text)
            return@synchronized text
        }
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val output = ByteArrayOutputStream()
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        var pending = ByteArray(0)

        try {
            active.shellCommand(command) { bytes ->
                output.write(bytes)
                val combined = ByteArray(pending.size + bytes.size)
                pending.copyInto(combined)
                bytes.copyInto(combined, pending.size)
                val input = ByteBuffer.wrap(combined)
                val chars = CharBuffer.allocate((combined.size * decoder.maxCharsPerByte()).toInt() + 2)
                decoder.decode(input, chars, false)
                pending = combined.copyOfRange(input.position(), combined.size)
                chars.flip()
                if (chars.hasRemaining()) onOutput(chars.toString())
            }
        } catch (error: Throwable) {
            dropClientIfDead(active)
            throw error
        }

        val finalInput = ByteBuffer.wrap(pending)
        val finalChars = CharBuffer.allocate((pending.size * decoder.maxCharsPerByte()).toInt() + 2)
        decoder.decode(finalInput, finalChars, true)
        decoder.flush(finalChars)
        finalChars.flip()
        if (finalChars.hasRemaining()) onOutput(finalChars.toString())

        String(output.toByteArray(), Charsets.UTF_8)
    }

    /**
     * Preferred terminal path: ADB shell v2 exposes stderr and the real process
     * exit code. Older daemons fall back to the legacy merged output stream.
     */
    fun executeStreamingWithExit(
        command: String,
        onOutput: (isStderr: Boolean, text: String) -> Unit,
    ): AdbShellExecutionResult = synchronized(commandLock) {
        if (synchronized(stateLock) { rootActive }) {
            return@synchronized runRootStreamingWithExit(command, onStdout = { onOutput(false, it) }, onStderr = { onOutput(true, it) })
        }
        if (synchronized(stateLock) { pluginActive }) {
            val result = AdbPluginManager.executeBlocking(command, 120_000L)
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
                exitCode = json?.optInt("exitCode", -1),
            )
        }
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val stdoutDecoder = Utf8StreamDecoder { text ->
            stdout.append(text)
            onOutput(false, text)
        }
        val stderrDecoder = Utf8StreamDecoder { text ->
            stderr.append(text)
            onOutput(true, text)
        }

        val exitCode = try {
            active.shellCommandV2(
                command = command,
                onStdout = stdoutDecoder::append,
                onStderr = stderrDecoder::append,
            )
        } catch (_: AdbShellV2UnsupportedException) {
            try {
                active.shellCommand(command, stdoutDecoder::append)
            } catch (error: Throwable) {
                dropClientIfDead(active)
                throw error
            }
            stdoutDecoder.finish()
            return@synchronized AdbShellExecutionResult(
                stdout = stdout.toString(),
                stderr = "",
                exitCode = null,
            )
        } catch (error: Throwable) {
            dropClientIfDead(active)
            throw error
        }
        stdoutDecoder.finish()
        stderrDecoder.finish()
        AdbShellExecutionResult(stdout.toString(), stderr.toString(), exitCode)
    }

    /**
     * Aborts the command that currently owns the transport.
     *
     * Closing the stream keeps the verified session alive; when no stream is open
     * the whole connection has to be dropped.
     *
     * @return true when only the running stream was closed and the verified
     * session survives; false when the whole transport had to be dropped.
     */
    fun cancelActiveCommand(): Boolean {
        if (synchronized(stateLock) { rootActive }) {
            runCatching { activeRootProcess?.destroy() }
            return true
        }
        if (synchronized(stateLock) { pluginActive }) return false
        val active = synchronized(stateLock) { client } ?: return false
        if (active.cancelOpenStream()) return true
        // No open stream to close, so the only way to interrupt a blocked read is
        // to drop the connection; the session is gone afterwards.
        active.close()
        synchronized(stateLock) { if (client === active) client = null }
        return false
    }

    /**
     * Close outside commandLock so the socket can be interrupted while a long
     * running shell command is blocked waiting for its next output packet.
     * The session is gone afterwards, so the UI must report a disconnect instead
     * of pretending the command stopped while the process keeps running.
     */
    fun close() {
        val wasPlugin = synchronized(stateLock) {
            rootActive = false
            rootPermanent = false
            pluginPingFailures = 0
            val was = pluginActive
            pluginActive = false
            was
        }
        if (wasPlugin) AdbPluginManager.disconnectAsync()
        val active = synchronized(stateLock) {
            client.also { client = null }
        }
        active?.close()
        destroyRootProcess()
    }

    private fun runPluginCommand(command: String): String {
        val result = AdbPluginManager.executeBlocking(command, 120_000L)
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
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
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
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(false)
            .start()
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
                        synchronized(callbackLock) {
                            stderr.append(chunk)
                            onStderr(chunk)
                        }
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
                    synchronized(callbackLock) {
                        stdout.append(chunk)
                        onStdout(chunk)
                    }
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

    private class Utf8StreamDecoder(private val onText: (String) -> Unit) {
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private var pending = ByteArray(0)
        private var finished = false

        fun append(bytes: ByteArray) {
            if (bytes.isEmpty() || finished) return
            val combined = ByteArray(pending.size + bytes.size)
            pending.copyInto(combined)
            bytes.copyInto(combined, pending.size)
            val input = ByteBuffer.wrap(combined)
            val chars = CharBuffer.allocate((combined.size * decoder.maxCharsPerByte()).toInt() + 2)
            decoder.decode(input, chars, false)
            pending = combined.copyOfRange(input.position(), combined.size)
            chars.flip()
            if (chars.hasRemaining()) onText(chars.toString())
        }

        fun finish() {
            if (finished) return
            val input = ByteBuffer.wrap(pending)
            val chars = CharBuffer.allocate((pending.size * decoder.maxCharsPerByte()).toInt() + 2)
            decoder.decode(input, chars, true)
            decoder.flush(chars)
            chars.flip()
            if (chars.hasRemaining()) onText(chars.toString())
            pending = ByteArray(0)
            finished = true
        }
    }
}
