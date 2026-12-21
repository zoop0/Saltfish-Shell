package com.sukisu.nova.adb

import java.io.ByteArrayOutputStream

/**
 * Keeps the verified ADB TLS transport alive while the pairing foreground service runs.
 * Commands are serialized because ADB packets share one socket.
 */
object AdbSessionManager {
    private val lock = Any()
    private var client: AdbClient? = null

    fun install(newClient: AdbClient) {
        synchronized(lock) {
            client?.close()
            client = newClient
        }
    }

    fun isConnected(): Boolean = synchronized(lock) { client != null }

    fun execute(command: String): String = synchronized(lock) {
        val active = checkNotNull(client) { "ADB shell is not connected" }
        val output = ByteArrayOutputStream()
        active.shellCommand(command) { bytes -> output.write(bytes) }
        String(output.toByteArray(), Charsets.UTF_8)
    }

    fun executeStreaming(command: String, onOutput: (String) -> Unit): String = synchronized(lock) {
        val active = checkNotNull(client) { "ADB shell is not connected" }
        val output = ByteArrayOutputStream()
        active.shellCommand(command) { bytes ->
            output.write(bytes)
            onOutput(String(output.toByteArray(), Charsets.UTF_8))
        }
        String(output.toByteArray(), Charsets.UTF_8)
    }

    fun close() {
        synchronized(lock) {
            client?.close()
            client = null
        }
    }
}
