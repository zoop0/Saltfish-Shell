package com.sukisu.nova.adb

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

    fun install(newClient: AdbClient) {
        synchronized(commandLock) {
            val previous = synchronized(stateLock) {
                client.also { client = newClient }
            }
            previous?.close()
        }
    }

    fun isConnected(): Boolean = synchronized(stateLock) { client != null }

    /**
     * A short legacy-shell echo keeps the wireless ADB transport observable while idle.
     * It does not add user-visible terminal output or alter the persistent interactive session.
     * A failure drops the dead transport so the caller can pause uptime and reconnect.
     */
    fun ping(): Boolean = synchronized(commandLock) {
        val active = synchronized(stateLock) { client } ?: return@synchronized false
        val marker = "__SALTFISH_ADB_HEALTH__"
        val output = StringBuilder()
        try {
            active.shellCommand(
                "echo $marker",
                readTimeoutMs = 8_000,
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

    fun execute(command: String): String = synchronized(commandLock) {
        val active = synchronized(stateLock) {
            checkNotNull(client) { "ADB shell is not connected" }
        }
        val output = ByteArrayOutputStream()
        try {
            active.shellCommand(command) { bytes -> output.write(bytes) }
        } catch (error: Throwable) {
            dropClient(active)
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
            dropClient(active)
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
                dropClient(active)
                throw error
            }
            stdoutDecoder.finish()
            return@synchronized AdbShellExecutionResult(
                stdout = stdout.toString(),
                stderr = "",
                exitCode = null,
            )
        } catch (error: Throwable) {
            dropClient(active)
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
        val active = synchronized(stateLock) {
            client.also { client = null }
        }
        active?.close()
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
