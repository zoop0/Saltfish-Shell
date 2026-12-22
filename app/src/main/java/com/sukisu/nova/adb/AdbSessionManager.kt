package com.sukisu.nova.adb

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class AdbShellExecutionResult(
    val stdout: String,
    val stderr: String,
    /** Null only when the daemon requires the legacy shell protocol. */
    val exitCode: Int?,
)

/**
 * Keeps the verified ADB TLS transport alive while the pairing foreground service runs.
 * Commands are serialized because ADB packets share one socket.
 */
object AdbSessionManager {
    private val stateLock = Any()
    private val commandLock = Any()
    private var client: AdbClient? = null
    private var appContext: Context? = null
    private val interactiveSessions = mutableSetOf<AdbInteractiveShellSession>()

    fun install(newClient: AdbClient, context: Context) {
        synchronized(commandLock) {
            val previous = synchronized(stateLock) {
                appContext = context.applicationContext
                val oldClient = client.also { client = newClient }
                val oldSessions = interactiveSessions.toList()
                interactiveSessions.clear()
                oldClient to oldSessions
            }
            previous.first?.close()
            previous.second.forEach { runCatching { it.close() } }
        }
    }

    fun isConnected(): Boolean = synchronized(stateLock) { client != null }

    /**
     * A short legacy-shell echo keeps the wireless ADB transport observable while idle.
     * It does not add user-visible terminal output or alter the persistent interactive session.
     */
    fun ping(): Boolean = synchronized(commandLock) healthCheck@{
        val active = synchronized(stateLock) { client } ?: return@healthCheck false
        if (synchronized(stateLock) { client !== active }) return@healthCheck false
        val marker = "__SALTFISH_ADB_HEALTH__"
        val output = StringBuilder()
        try {
            active.shellCommand(
                "echo $marker",
                listener = { bytes -> output.append(String(bytes, Charsets.UTF_8)) },
                readTimeoutMs = 3_000,
            )
            check(output.contains(marker)) { "ADB health check returned no marker" }
            true
        } catch (error: Throwable) {
            invalidateTransport(active, error)
            false
        }
    }


    fun openInteractiveShellV2(): AdbInteractiveShellSession = synchronized(commandLock) {
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val dedicatedClient = active.newConnection()
        try {
            dedicatedClient.connect()
            val session = dedicatedClient.openInteractiveShellV2()
            synchronized(stateLock) {
                if (client !== active) {
                    session.close()
                    error("ADB shell disconnected while opening the interactive terminal")
                }
                interactiveSessions.add(session)
            }
            session
        } catch (error: Throwable) {
            dedicatedClient.close()
            throw error
        }
    }

    fun releaseInteractiveShellV2(session: AdbInteractiveShellSession) {
        synchronized(stateLock) { interactiveSessions.remove(session) }
        session.close()
    }

    fun execute(command: String): String = synchronized(commandLock) {
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val output = ByteArrayOutputStream()
        active.shellCommand(command) { bytes -> output.write(bytes) }
        String(output.toByteArray(), Charsets.UTF_8)
    }

    /**
     * Streams decoded text chunks rather than rebuilding the entire accumulated
     * output for every ADB packet. The stateful decoder preserves UTF-8 characters
     * that happen to be split across packet boundaries.
     */
    fun executeStreaming(command: String, onOutput: (String) -> Unit): String = synchronized(commandLock) {
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val output = ByteArrayOutputStream()
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        var pending = ByteArray(0)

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
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        ShellMonitorEventBus.publish("命令", "$ $command")
        val stdoutDecoder = Utf8StreamDecoder { text ->
            stdout.append(text)
            onOutput(false, text)
            ShellMonitorEventBus.publish("stdout", text)
        }
        val stderrDecoder = Utf8StreamDecoder { text ->
            stderr.append(text)
            onOutput(true, text)
            ShellMonitorEventBus.publish("stderr", text, isError = true)
        }

        // Always send one shell command to adbd; let /system/bin/sh parse
        // the normalized multiline script so shell,v2 can deliver its EXIT frame.
        val wrappedCommand = AdbShellScript.adbCommand(command)
        val exitCode = try {
            active.shellCommandV2(
                command = wrappedCommand,
                onStdout = stdoutDecoder::append,
                onStderr = stderrDecoder::append,
            )
        } catch (_: AdbShellV2UnsupportedException) {
            ShellMonitorEventBus.publish("协议", "设备不支持 shell v2，已降级到兼容模式", isError = true)
            try {
                active.shellCommand(wrappedCommand, stdoutDecoder::append)
                stdoutDecoder.finish()
            } catch (error: Throwable) {
                invalidateTransport(active, error)
                throw error
            }
            return@synchronized AdbShellExecutionResult(
                stdout = stdout.toString(),
                stderr = "",
                exitCode = null,
            )
        } catch (error: Throwable) {
            invalidateTransport(active, error)
            throw error
        }
        stdoutDecoder.finish()
        stderrDecoder.finish()
        ShellMonitorEventBus.publish("完成", "命令执行结束，退出码：$exitCode", isError = exitCode != 0)
        AdbShellExecutionResult(stdout.toString(), stderr.toString(), exitCode)
    }

    private fun invalidateTransport(active: AdbClient, error: Throwable) {
        val context = appContext
        // Stop the timer while the last connection is still marked active so elapsed
        // time is checkpointed up to the moment the heartbeat detects the disconnect.
        context?.let { ShellRuntimeTracker.stop(it) }
        val sessions = synchronized(stateLock) {
            if (client === active) client = null
            interactiveSessions.toList().also { interactiveSessions.clear() }
        }
        active.close()
        sessions.forEach { runCatching { it.close() } }
        context?.let {
            it.getSharedPreferences("saltfish_activation", Context.MODE_PRIVATE).edit {
                putBoolean("activated", false)
                remove("backend")
                remove("shell_uid")
                remove("activation_boot_count")
                remove("activated_elapsed_realtime")
            }
            it.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE).edit {
                putString("state", "idle")
            }
            runCatching {
                ContextCompat.startForegroundService(
                    it,
                    Intent(it, AdbPairingService::class.java).setAction(AdbPairingService.ACTION_RECONNECT),
                )
            }.onFailure {
                ShellMonitorEventBus.publish("自动重连", it.message ?: "无法启动自动重连", isError = true)
            }
        }
        ShellMonitorEventBus.publish(
            "连接异常",
            error.message?.takeIf { it.isNotBlank() } ?: "ADB 连接断开",
            isError = true,
        )
    }

    /**
     * Close outside commandLock so the socket can be interrupted while a long
     * running shell command is blocked waiting for its next output packet.
     */
    fun close() {
        val closing = synchronized(stateLock) {
            val active = client.also { client = null }
            val sessions = interactiveSessions.toList()
            interactiveSessions.clear()
            active to sessions
        }
        closing.first?.close()
        closing.second.forEach { runCatching { it.close() } }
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
