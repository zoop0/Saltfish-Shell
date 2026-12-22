/* Adapted from RikkaApps/Shizuku (Apache-2.0); see LICENSE and upstream source attribution. */
package com.sukisu.nova.adb

import android.os.Build
import android.util.Log
import com.sukisu.nova.adb.AdbProtocol.A_AUTH
import com.sukisu.nova.adb.AdbProtocol.A_CNXN
import com.sukisu.nova.adb.AdbProtocol.A_STLS
import com.sukisu.nova.adb.AdbProtocol.A_VERSION
import com.sukisu.nova.adb.AdbProtocol.A_MAXDATA
import com.sukisu.nova.adb.AdbProtocol.A_STLS_VERSION
import com.sukisu.nova.adb.AdbProtocol.ADB_AUTH_TOKEN
import com.sukisu.nova.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import com.sukisu.nova.adb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import com.sukisu.nova.adb.AdbProtocol.A_OPEN
import com.sukisu.nova.adb.AdbProtocol.A_OKAY
import com.sukisu.nova.adb.AdbProtocol.A_WRTE
import com.sukisu.nova.adb.AdbProtocol.A_CLSE
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

class AdbShellV2UnsupportedException(message: String) : IOException(message)

sealed interface AdbShellV2Packet {
    data class Output(val isStderr: Boolean, val bytes: ByteArray) : AdbShellV2Packet
    data class Exit(val code: Int) : AdbShellV2Packet
    data class Unknown(val streamId: Int) : AdbShellV2Packet
}

internal fun parseAdbShellV2Packet(data: ByteArray): AdbShellV2Packet {
    require(data.isNotEmpty()) { "ADB shell v2 packet has no stream identifier" }
    val streamId = data[0].toInt() and 0xff
    val payload = data.copyOfRange(1, data.size)
    return when (streamId) {
        1 -> AdbShellV2Packet.Output(isStderr = false, bytes = payload)
        2 -> AdbShellV2Packet.Output(isStderr = true, bytes = payload)
        3 -> {
            require(payload.isNotEmpty()) { "ADB shell v2 returned an empty exit status" }
            AdbShellV2Packet.Exit(payload[0].toInt() and 0xff)
        }
        else -> AdbShellV2Packet.Unknown(streamId)
    }
}

class AdbClient(
    private val host: String,
    private val port: Int,
    private val key: AdbKey,
) : Closeable {
    private var socket: Socket? = null
    private var plainInput: DataInputStream? = null
    private var plainOutput: DataOutputStream? = null
    private var tlsSocket: SSLSocket? = null
    private var tlsInput: DataInputStream? = null
    private var tlsOutput: DataOutputStream? = null
    private var useTls = false
    private val writeLock = Any()

    private val input get() = if (useTls) requireNotNull(tlsInput) else requireNotNull(plainInput)
    private val output get() = if (useTls) requireNotNull(tlsOutput) else requireNotNull(plainOutput)

    fun connect() {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { "Wireless ADB TLS requires Android 11 or later" }
        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(host, port), 8_000)
        raw.soTimeout = 12_000
        socket = raw
        plainInput = DataInputStream(raw.getInputStream())
        plainOutput = DataOutputStream(raw.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
        var message = read()
        if (message.command == A_STLS) {
            write(A_STLS, A_STLS_VERSION, 0)
            val tls = key.sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.soTimeout = 12_000
            tls.startHandshake()
            tlsSocket = tls
            tlsInput = DataInputStream(tls.inputStream)
            tlsOutput = DataOutputStream(tls.outputStream)
            useTls = true
            message = read()
        }
        if (message.command == A_AUTH && message.arg0 == ADB_AUTH_TOKEN) {
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))
            message = read()
            if (message.command != A_CNXN) {
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                message = read()
            }
        }
        check(message.command == A_CNXN) { "ADB connection handshake was rejected (command=0x${message.command.toString(16)})" }
        Log.i(TAG, "ADB TLS connection established to $host:$port")
    }

    fun shellCommand(command: String, listener: ((ByteArray) -> Unit)? = null) =
        shellCommand(command, readTimeoutMs = 0, listener = listener)

    fun shellCommand(
        command: String,
        readTimeoutMs: Int,
        listener: ((ByteArray) -> Unit)? = null,
    ) {
        require(command.isNotBlank()) { "Command must not be blank" }
        runCatching { socket?.soTimeout = readTimeoutMs }
        runCatching { tlsSocket?.soTimeout = readTimeoutMs }
        try {
            val localId = 1
            write(A_OPEN, localId, 0, "shell:$command")
            var message = read()
            when (message.command) {
                A_OKAY -> {
                    val remoteId = message.arg0
                    while (true) {
                        message = read()
                        when (message.command) {
                            A_WRTE -> {
                                if (message.dataLength > 0) message.data?.let { listener?.invoke(it) }
                                write(A_OKAY, localId, remoteId)
                            }
                            A_CLSE -> {
                                write(A_CLSE, localId, remoteId)
                                break
                            }
                            else -> error("Unexpected ADB shell packet 0x${message.command.toString(16)}")
                        }
                    }
                }
                A_CLSE -> write(A_CLSE, localId, message.arg0)
                else -> error("ADB shell channel was not opened")
            }
        } finally {
            runCatching { socket?.soTimeout = 0 }
            runCatching { tlsSocket?.soTimeout = 0 }
        }
    }

    fun newConnection(): AdbClient = AdbClient(host, port, key)

    /**
     * Opens a dedicated long-lived shell,v2,raw stream. Unlike executeStreamingWithExit,
     * this keeps one /system/bin/sh process alive so cwd and environment survive commands.
     */
    fun openInteractiveShellV2(): AdbInteractiveShellSession {
        val localId = 1
        write(A_OPEN, localId, 0, "shell,v2,raw:/system/bin/sh")
        val opened = read()
        if (opened.command == A_CLSE) {
            write(A_CLSE, localId, opened.arg0)
            throw AdbShellV2UnsupportedException("ADB daemon does not support interactive shell v2")
        }
        check(opened.command == A_OKAY) { "Interactive ADB shell channel was not opened" }
        val remoteId = opened.arg0
        runCatching { socket?.soTimeout = 0 }
        runCatching { tlsSocket?.soTimeout = 0 }
        val pendingAck = AtomicReference<CountDownLatch?>(null)

        return AdbInteractiveShellSession(
            sendBytes = { bytes ->
                var offset = 0
                while (offset < bytes.size) {
                    val size = minOf(1024, bytes.size - offset)
                    val ack = CountDownLatch(1)
                    check(pendingAck.compareAndSet(null, ack)) { "ADB shell input is already being acknowledged" }
                    val packet = ByteArray(size + 1)
                    packet[0] = 0 // SHELL_V2_STDIN
                    bytes.copyInto(packet, destinationOffset = 1, startIndex = offset, endIndex = offset + size)
                    try {
                        write(A_WRTE, localId, remoteId, packet)
                        if (!ack.await(10, TimeUnit.SECONDS)) {
                            throw SocketTimeoutException("Timed out waiting for ADB shell stdin acknowledgement")
                        }
                    } finally {
                        pendingAck.compareAndSet(ack, null)
                    }
                    offset += size
                }
            },
            readOutput = { onOutput ->
                var exitCode: Int? = null
                var closed = false
                while (!closed) {
                    val message = read()
                    when (message.command) {
                        A_WRTE -> {
                            val packet = message.data
                            if (packet != null && packet.isNotEmpty()) {
                                when (val frame = parseAdbShellV2Packet(packet)) {
                                    is AdbShellV2Packet.Output -> if (frame.bytes.isNotEmpty()) {
                                        onOutput(frame.isStderr, frame.bytes)
                                    }
                                    is AdbShellV2Packet.Exit -> exitCode = frame.code
                                    is AdbShellV2Packet.Unknown -> Log.d(TAG, "Ignoring interactive shell v2 stream ${frame.streamId}")
                                }
                            }
                            write(A_OKAY, localId, remoteId)
                        }
                        A_OKAY -> pendingAck.getAndSet(null)?.countDown()
                        A_CLSE -> {
                            pendingAck.getAndSet(null)?.countDown()
                            write(A_CLSE, localId, remoteId)
                            closed = true
                        }
                        else -> error("Unexpected interactive ADB shell packet 0x${message.command.toString(16)}")
                    }
                }
                exitCode ?: error("ADB shell v2 closed without an exit status")
            },
            closeSession = { close() },
        )
    }

    /**
     * Executes a command through ADB shell protocol v2. Unlike the legacy shell
     * stream, v2 keeps stdout, stderr and the process exit status separate.
     */
    fun shellCommandV2(
        command: String,
        onStdout: (ByteArray) -> Unit,
        onStderr: (ByteArray) -> Unit,
    ): Int {
        require(command.isNotBlank()) { "Command must not be blank" }
        runCatching { socket?.soTimeout = 0 }
        runCatching { tlsSocket?.soTimeout = 0 }
        val localId = 1
        write(A_OPEN, localId, 0, "shell,v2,raw:$command")
        val opened = read()
        if (opened.command == A_CLSE) {
            write(A_CLSE, localId, opened.arg0)
            throw AdbShellV2UnsupportedException("ADB daemon does not support shell protocol v2")
        }
        check(opened.command == A_OKAY) { "ADB shell v2 channel was not opened" }
        val remoteId = opened.arg0
        // Treat 30 seconds without any ADB packet as an execution timeout.
        // Do not disable socket timeouts here: a silent/hung command must not
        // leave the terminal waiting forever.
        socket?.soTimeout = 30_000
        tlsSocket?.soTimeout = 30_000
        var exitCode: Int? = null
        try {
        while (true) {
            val message = read()
            when (message.command) {
                A_WRTE -> {
                    val packet = message.data
                    if (packet != null && packet.isNotEmpty()) {
                        when (val frame = parseAdbShellV2Packet(packet)) {
                            is AdbShellV2Packet.Output -> if (frame.bytes.isNotEmpty()) {
                                if (frame.isStderr) onStderr(frame.bytes) else onStdout(frame.bytes)
                            }
                            is AdbShellV2Packet.Exit -> exitCode = frame.code
                            is AdbShellV2Packet.Unknown -> Log.d(TAG, "Ignoring unknown ADB shell v2 stream ${frame.streamId}")
                        }
                    }
                    write(A_OKAY, localId, remoteId)
                }
                A_CLSE -> {
                    write(A_CLSE, localId, remoteId)
                    return exitCode ?: error("ADB shell v2 closed without an exit status")
                }
                else -> error("Unexpected ADB shell v2 packet 0x${message.command.toString(16)}")
            }
        }
        } finally {
            // Restore the persistent transport's idle timeout after this command.
            socket?.soTimeout = 0
            tlsSocket?.soTimeout = 0
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        synchronized(writeLock) {
            output.write(message.toByteArray())
            output.flush()
        }
    }

    private fun read(): AdbMessage {
        val header = ByteArray(AdbMessage.HEADER_LENGTH)
        input.readFully(header)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val checksum = buffer.int
        val magic = buffer.int
        require(dataLength in 0..AdbMessage.MAX_DATA_LENGTH) { "Invalid ADB packet length: $dataLength" }
        val data = if (dataLength == 0) null else ByteArray(dataLength).also { input.readFully(it) }
        return AdbMessage(command, arg0, arg1, dataLength, checksum, magic, data).also { it.validateOrThrow() }
    }

    override fun close() {
        runCatching { tlsInput?.close() }
        runCatching { tlsOutput?.close() }
        runCatching { tlsSocket?.close() }
        runCatching { plainInput?.close() }
        runCatching { plainOutput?.close() }
        runCatching { socket?.close() }
    }


    companion object {
        private const val TAG = "SaltfishAdbClient"
    }
}

class AdbInteractiveShellSession internal constructor(
    private val sendBytes: (ByteArray) -> Unit,
    private val readOutput: ((Boolean, ByteArray) -> Unit) -> Int,
    private val closeSession: () -> Unit,
) : Closeable {
    private val sendLock = Any()

    fun sendInput(text: String) {
        if (text.isNotEmpty()) synchronized(sendLock) {
            ShellMonitorEventBus.publish("交互终端", text.trimEnd())
            sendBytes(text.toByteArray(Charsets.UTF_8))
        }
    }

    fun readLoop(onOutput: (isStderr: Boolean, text: String) -> Unit): Int =
        readOutput { isStderr, bytes ->
            val text = String(bytes, Charsets.UTF_8)
            ShellMonitorEventBus.publish(if (isStderr) "stderr" else "stdout", text, isError = isStderr)
            onOutput(isStderr, text)
        }

    override fun close() = closeSession()
}
