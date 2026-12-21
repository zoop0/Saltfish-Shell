package com.sukisu.nova.adb

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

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
     * Close outside commandLock so the socket can be interrupted while a long
     * running shell command is blocked waiting for its next output packet.
     */
    fun close() {
        val active = synchronized(stateLock) {
            client.also { client = null }
        }
        active?.close()
    }
}
