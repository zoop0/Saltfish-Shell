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
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

class AdbShellV2UnsupportedException(message: String) : IOException(message)
class AdbAuthRequiredException(message: String = "ADB key is not authorized on this device") : IOException(message)

sealed interface AdbShellV2Packet {
    data class Output(val isStderr: Boolean, val bytes: ByteArray) : AdbShellV2Packet
    data class Exit(val code: Int) : AdbShellV2Packet
    data class Unknown(val streamId: Int) : AdbShellV2Packet
}

/**
 * ADB shell protocol v2 的 A_WRTE 载荷是带 5 字节包头的帧流：
 *   [id:1][length:4 little-endian][payload:length]
 * adbd 可能把多个帧合并进一次 WRTE，也可能把一帧拆到多次 WRTE，
 * 因此必须按字节流累积后再拆帧；不能假设“一个 WRTE 恰好是一个完整包”。
 */
internal class AdbShellV2Decoder {
    private var buffer = ByteArray(0)

    fun feed(data: ByteArray): List<AdbShellV2Packet> {
        if (data.isEmpty()) return emptyList()
        val merged = ByteArray(buffer.size + data.size)
        buffer.copyInto(merged)
        data.copyInto(merged, buffer.size)
        var offset = 0
        val frames = ArrayList<AdbShellV2Packet>()
        while (merged.size - offset >= V2_HEADER_SIZE) {
            val streamId = merged[offset].toInt() and 0xff
            val length = (merged[offset + 1].toInt() and 0xff) or
                ((merged[offset + 2].toInt() and 0xff) shl 8) or
                ((merged[offset + 3].toInt() and 0xff) shl 16) or
                ((merged[offset + 4].toInt() and 0xff) shl 24)
            if (length < 0 || length > V2_MAX_FRAME_SIZE) {
                throw IOException("Invalid ADB shell v2 frame length: $length")
            }
            if (merged.size - offset - V2_HEADER_SIZE < length) break
            val start = offset + V2_HEADER_SIZE
            val payload = merged.copyOfRange(start, start + length)
            when (streamId) {
                1 -> frames.add(AdbShellV2Packet.Output(isStderr = false, bytes = payload))
                2 -> frames.add(AdbShellV2Packet.Output(isStderr = true, bytes = payload))
                3 -> if (payload.isNotEmpty()) {
                    frames.add(AdbShellV2Packet.Exit(payload[0].toInt() and 0xff))
                }
                else -> frames.add(AdbShellV2Packet.Unknown(streamId))
            }
            offset += V2_HEADER_SIZE + length
        }
        buffer = if (offset >= merged.size) ByteArray(0) else merged.copyOfRange(offset, merged.size)
        return frames
    }

    companion object {
        const val V2_HEADER_SIZE = 5
        const val V2_MAX_FRAME_SIZE = 4 * 1024 * 1024
    }
}

internal fun parseAdbShellV2Packet(data: ByteArray): AdbShellV2Packet {
    val frames = AdbShellV2Decoder().feed(data)
    require(frames.size == 1) { "Expected one complete ADB shell v2 frame, got ${frames.size}" }
    return frames.first()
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

    /**
     * ADB streams are identified by a local id that must be unique per open
     * stream: reusing one id for every command makes a second stream collide
     * with the first one on the same connection.
     */
    private var nextLocalId = MIN_LOCAL_ID

    private val writeLock = Any()

    /** localId to remoteId of the stream that is currently open, if any. */
    private var openStream: Pair<Int, Int>? = null

    private fun allocateLocalId(): Int {
        val allocated = nextLocalId
        nextLocalId = if (allocated >= MAX_LOCAL_ID) MIN_LOCAL_ID else allocated + 1
        return allocated
    }

    private val input get() = if (useTls) requireNotNull(tlsInput) else requireNotNull(plainInput)
    private val output get() = if (useTls) requireNotNull(tlsOutput) else requireNotNull(plainOutput)

    fun connect(allowAuthPrompt: Boolean = true) {
        // Android 11+ wireless debugging starts with CNXN and upgrades to TLS
        // when adbd replies A_STLS. Android 10 and below (adb tcpip 5555) use
        // the classic plaintext CNXN -> AUTH RSA -> CNXN flow. Negotiate from
        // the daemon's reply instead of rejecting old systems before talking.
        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(host, port), HANDSHAKE_CONNECT_TIMEOUT_MS)
        raw.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
        socket = raw
        plainInput = DataInputStream(raw.getInputStream())
        plainOutput = DataOutputStream(raw.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
        var message = read()
        if (message.command == A_STLS) {
            write(A_STLS, A_STLS_VERSION, 0)
            val tls = key.sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
            tls.startHandshake()
            tlsSocket = tls
            tlsInput = DataInputStream(tls.inputStream)
            tlsOutput = DataOutputStream(tls.outputStream)
            useTls = true
            message = read()
        }
        var authGuard = 0
        while (message.command == A_AUTH && message.arg0 == ADB_AUTH_TOKEN && authGuard < 3) {
            authGuard++
            if (authGuard == 1) {
                // First token: present the signature of our persisted key.
                write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))
                message = read()
                continue
            }
            if (!allowAuthPrompt) {
                throw AdbAuthRequiredException()
            }
            // Unknown key: send the public key and wait for the user to
            // accept "Allow USB debugging?" on the phone. Give the dialog
            // enough time instead of timing out after 12 seconds.
            write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
            runCatching { socket?.soTimeout = AUTH_PROMPT_TIMEOUT_MS }
            runCatching { tlsSocket?.soTimeout = AUTH_PROMPT_TIMEOUT_MS }
            message = read()
        }
        if (message.command != A_CNXN) {
            runCatching { socket?.soTimeout = HANDSHAKE_READ_TIMEOUT_MS }
            runCatching { tlsSocket?.soTimeout = HANDSHAKE_READ_TIMEOUT_MS }
            error("ADB connection handshake was rejected (command=0x${message.command.toString(16)})")
        }
        runCatching { socket?.soTimeout = HANDSHAKE_READ_TIMEOUT_MS }
        runCatching { tlsSocket?.soTimeout = HANDSHAKE_READ_TIMEOUT_MS }
        Log.i(TAG, "ADB connection established to $host:$port (tls=$useTls)")
    }

    /**
     * Lightweight ADB endpoint probe for the Moonbow-style "检测 ADB 端口" step.
     * It stops right after CNXN/A_STLS/A_AUTH is observed, never waits for the
     * 60-second on-device authorization prompt, and always closes its socket.
     */
    fun probeEndpoint(
        connectTimeoutMs: Int = 650,
        readTimeoutMs: Int = 1_000,
    ): Boolean {
        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            socket = raw
            plainInput = DataInputStream(raw.getInputStream())
            plainOutput = DataOutputStream(raw.getOutputStream())
            write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
            var message = read()
            if (message.command == A_STLS) {
                write(A_STLS, A_STLS_VERSION, 0)
                val tls = key.sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
                tls.soTimeout = readTimeoutMs
                tls.startHandshake()
                tlsSocket = tls
                tlsInput = DataInputStream(tls.inputStream)
                tlsOutput = DataOutputStream(tls.outputStream)
                useTls = true
                message = read()
            }
            return message.command == A_AUTH || message.command == A_CNXN
        } catch (_: Throwable) {
            return false
        } finally {
            close()
        }
    }

    fun shellCommand(command: String, listener: ((ByteArray) -> Unit)? = null) =
        shellCommand(command, readTimeoutMs = 0, listener = listener)

    fun shellCommand(
        command: String,
        readTimeoutMs: Int,
        listener: ((ByteArray) -> Unit)? = null,
    ) {
        require(command.isNotBlank()) { "Command must not be blank" }
        // Shell commands may legitimately run longer than the connection
        // handshake timeout. The session manager can close this socket to cancel.
        runCatching { socket?.soTimeout = readTimeoutMs }
        runCatching { tlsSocket?.soTimeout = readTimeoutMs }
        try {
            val localId = allocateLocalId()
            write(A_OPEN, localId, 0, "shell:$command")
            var message = read()
            when (message.command) {
                A_OKAY -> {
                    val remoteId = message.arg0
                    setOpenStream(localId, remoteId)
                    try {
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
                                else -> {
                                    Log.w(TAG, "Ignoring unexpected ADB shell packet 0x${message.command.toString(16)}")
                                    write(A_CLSE, localId, remoteId)
                                    break
                                }
                            }
                        }
                    } finally {
                        clearOpenStream(localId)
                    }
                }
                A_CLSE -> {
                    write(A_CLSE, localId, message.arg0)
                    clearOpenStream(localId)
                }
                else -> throw IOException("ADB shell channel was not opened (command=0x${message.command.toString(16)})")
            }
        } finally {
            runCatching { socket?.soTimeout = 0 }
            runCatching { tlsSocket?.soTimeout = 0 }
        }
    }

    /**
     * Executes a command through ADB shell protocol v2. Unlike the legacy shell
     * stream, v2 keeps stdout, stderr and the process exit status separate.
     *
     * A command that is killed, or a daemon that closes the channel before it
     * emits the exit-status frame, is not an error: the output already streamed
     * to the caller is valid, so the unknown status is reported as
     * [EXIT_STATUS_UNKNOWN] instead of throwing.
     */
    fun shellCommandV2(
        command: String,
        onStdout: (ByteArray) -> Unit,
        onStderr: (ByteArray) -> Unit,
        readTimeoutMs: Int = DEFAULT_SHELL_V2_TIMEOUT_MS,
    ): Int {
        require(command.isNotBlank()) { "Command must not be blank" }
        val timeout = if (readTimeoutMs > 0) readTimeoutMs else DEFAULT_SHELL_V2_TIMEOUT_MS
        runCatching { socket?.soTimeout = timeout }
        runCatching { tlsSocket?.soTimeout = timeout }
        val localId = allocateLocalId()
        var remoteId = 0
        var exitCode: Int? = null
        try {
            write(A_OPEN, localId, 0, "shell,v2,raw:$command")
            val opened = read()
            if (opened.command == A_CLSE) {
                write(A_CLSE, localId, opened.arg0)
                throw AdbShellV2UnsupportedException("ADB daemon does not support shell protocol v2")
            }
            if (opened.command != A_OKAY) {
                throw IOException("ADB shell v2 channel was not opened (command=0x${opened.command.toString(16)})")
            }
            remoteId = opened.arg0
            setOpenStream(localId, remoteId)
            val decoder = AdbShellV2Decoder()
            while (true) {
                val message = read()
                when (message.command) {
                    A_WRTE -> {
                        val packet = message.data
                        if (packet != null && packet.isNotEmpty()) {
                            for (frame in decoder.feed(packet)) {
                                when (frame) {
                                    is AdbShellV2Packet.Output -> if (frame.bytes.isNotEmpty()) {
                                        if (frame.isStderr) onStderr(frame.bytes) else onStdout(frame.bytes)
                                    }
                                    is AdbShellV2Packet.Exit -> exitCode = frame.code
                                    is AdbShellV2Packet.Unknown -> Log.d(TAG, "Ignoring unknown ADB shell v2 stream ${frame.streamId}")
                                }
                            }
                        }
                        write(A_OKAY, localId, remoteId)
                    }
                    A_CLSE -> {
                        write(A_CLSE, localId, remoteId)
                        val code = exitCode
                        if (code == null) {
                            // The shell channel can close without an exit frame when the
                            // command is signalled, the daemon restarts, or the session is
                            // cancelled. The command output stays usable, so surface an
                            // unknown status rather than failing the whole execution.
                            Log.w(TAG, "ADB shell v2 channel closed before an exit status arrived")
                        }
                        return code ?: EXIT_STATUS_UNKNOWN
                    }
                    else -> throw IOException("Unexpected ADB shell v2 packet 0x${message.command.toString(16)}")
                }
            }
        } finally {
            clearOpenStream(localId)
            runCatching { socket?.soTimeout = 0 }
            runCatching { tlsSocket?.soTimeout = 0 }
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        // A cancel request can be written from another thread, so all writes to
        // the shared socket stay serialized.
        synchronized(writeLock) {
            output.write(message.toByteArray())
            output.flush()
        }
    }

    /**
     * Closes the stream that is currently open, without dropping the whole ADB
     * connection: the daemon answers with A_CLSE and the blocked read returns.
     *
     * @return false when no stream was open (the caller then has to close the
     * connection to interrupt whatever is going on).
     */
    fun cancelOpenStream(): Boolean {
        val stream = synchronized(writeLock) { openStream } ?: return false
        return runCatching {
            write(A_CLSE, stream.first, stream.second)
            true
        }.getOrDefault(false)
    }

    private fun setOpenStream(localId: Int, remoteId: Int) {
        synchronized(writeLock) { openStream = localId to remoteId }
    }

    private fun clearOpenStream(localId: Int) {
        synchronized(writeLock) { if (openStream?.first == localId) openStream = null }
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
        private const val HANDSHAKE_CONNECT_TIMEOUT_MS = 3_500
        private const val HANDSHAKE_READ_TIMEOUT_MS = 5_000
        private const val TAG = "SaltfishAdbClient"

        // Local ids start at 1 (0 is reserved) and stay inside the positive
        // 31-bit range used by the wire format.
        private const val MIN_LOCAL_ID = 1
        private const val MAX_LOCAL_ID = 0x3fffffff
        private const val AUTH_PROMPT_TIMEOUT_MS = 60_000
        private const val DEFAULT_SHELL_V2_TIMEOUT_MS = 180_000

        /**
         * Reported when the daemon closes a shell v2 channel without sending the
         * exit-status frame. Real exit codes are 0..255, so this value is
         * unambiguous, and callers can show "退出码未知" instead of crashing.
         */
        const val EXIT_STATUS_UNKNOWN = -1
    }
}
