/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Source: https://github.com/roro2239/Stellar (MPL-2.0)
 * Modified for Saltfish Shell: package renamed to
 * com.sukisu.nova.stellaradb / com.sukisu.nova.adbplugin, Android/Compose
 * integration and Saltfish's UI/theme flow.
 */
package com.sukisu.nova.stellaradb

import android.util.Log
import com.sukisu.nova.stellaradb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import com.sukisu.nova.stellaradb.AdbProtocol.ADB_AUTH_SIGNATURE
import com.sukisu.nova.stellaradb.AdbProtocol.ADB_AUTH_TOKEN
import com.sukisu.nova.stellaradb.AdbProtocol.A_AUTH
import com.sukisu.nova.stellaradb.AdbProtocol.A_CLSE
import com.sukisu.nova.stellaradb.AdbProtocol.A_CNXN
import com.sukisu.nova.stellaradb.AdbProtocol.A_MAXDATA
import com.sukisu.nova.stellaradb.AdbProtocol.A_OKAY
import com.sukisu.nova.stellaradb.AdbProtocol.A_OPEN
import com.sukisu.nova.stellaradb.AdbProtocol.A_STLS
import com.sukisu.nova.stellaradb.AdbProtocol.A_STLS_VERSION
import com.sukisu.nova.stellaradb.AdbProtocol.A_VERSION
import com.sukisu.nova.stellaradb.AdbProtocol.A_WRTE
import com.sukisu.nova.stellaradb.compat.BuildUtils
import java.io.Closeable
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

private const val TAG = "AdbClient"
private const val CONNECT_TIMEOUT_MILLIS = 3_000
private const val AUTH_TIMEOUT_MILLIS = 5_000

class AdbClient(
    private val host: String,
    private val port: Int,
    private val key: AdbKey,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val authTimeoutMillis: Int = AUTH_TIMEOUT_MILLIS,
) : Closeable {

    private lateinit var socket: Socket
    private lateinit var plainInputStream: DataInputStream
    private lateinit var plainOutputStream: DataOutputStream

    private var useTls = false
    @Volatile
    private var openLocalId: Int = 0
    @Volatile
    private var openRemoteId: Int = 0
    private val nextLocalId = java.util.concurrent.atomic.AtomicInteger(1)

    private lateinit var tlsSocket: SSLSocket
    private lateinit var tlsInputStream: DataInputStream
    private lateinit var tlsOutputStream: DataOutputStream

    private val inputStream get() = if (useTls) tlsInputStream else plainInputStream
    private val outputStream get() = if (useTls) tlsOutputStream else plainOutputStream

    fun connect(allowAuthPrompt: Boolean = true) {
        socket = Socket()
        socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
        socket.tcpNoDelay = true
        socket.soTimeout = authTimeoutMillis
        plainInputStream = DataInputStream(socket.getInputStream())
        plainOutputStream = DataOutputStream(socket.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")

        var message = read()
        if (message.command == A_STLS) {
            if (!BuildUtils.atLeast29) {
                error("Android 9 之前不支持通过 TLS 连接 adb")
            }
            write(A_STLS, A_STLS_VERSION, 0)

            val sslContext = key.sslContext
            tlsSocket = sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
            tlsSocket.soTimeout = authTimeoutMillis
            tlsSocket.startHandshake()
            Log.d(TAG, "握手成功")

            tlsInputStream = DataInputStream(tlsSocket.inputStream)
            tlsOutputStream = DataOutputStream(tlsSocket.outputStream)
            useTls = true

            message = read()
        } else if (message.command == A_AUTH) {
            if (message.command != A_AUTH && message.arg0 != ADB_AUTH_TOKEN) error("不是 A_AUTH ADB_AUTH_TOKEN")
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))

            message = read()
            if (message.command != A_CNXN) {
                if (!allowAuthPrompt) throw AdbAuthRequiredException()
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                message = read()
            }
        }

        if (message.command != A_CNXN) error("不是 A_CNXN")

        socket.soTimeout = 0
        if (useTls) tlsSocket.soTimeout = 0
    }

    fun shellCommand(command: String, listener: ((ByteArray) -> Unit)?) {
        val localId = 1
        write(A_OPEN, localId, 0, "shell:$command")

        var message = read()
        when (message.command) {
            A_OKAY -> {
                while (true) {
                    message = read()
                    val remoteId = message.arg0
                    if (message.command == A_WRTE) {
                        if (message.data_length > 0) {
                            listener?.invoke(message.data!!)
                        }
                        write(A_OKAY, localId, remoteId)
                    } else if (message.command == A_CLSE) {
                        write(A_CLSE, localId, remoteId)
                        break
                    } else {
                        error("不是 A_WRTE 或 A_CLSE")
                    }
                }
            }
            A_CLSE -> {
                val remoteId = message.arg0
                write(A_CLSE, localId, remoteId)
            }
            else -> {
                error("不是 A_OKAY 或 A_CLSE")
            }
        }
    }

    fun cancelOpenStream(): Boolean {
        val localId = openLocalId
        val remoteId = openRemoteId
        if (localId == 0) return false
        return runCatching {
            write(A_CLSE, localId, remoteId)
            true
        }.getOrDefault(false)
    }

    private fun allocateLocalId(): Int {
        var id = nextLocalId.getAndIncrement()
        if (id <= 0 || id > 0x7fffffff) {
            nextLocalId.set(1)
            id = nextLocalId.getAndIncrement()
        }
        return id
    }

    private fun setOpenStream(localId: Int, remoteId: Int) {
        openLocalId = localId
        openRemoteId = remoteId
    }

    private fun clearOpenStream(localId: Int) {
        if (openLocalId == localId) {
            openLocalId = 0
            openRemoteId = 0
        }
    }

    /**
     * Executes a command through ADB shell protocol v2 (stdout/stderr/exit code separated).
     */
    fun shellCommandV2(
        command: String,
        onStdout: (ByteArray) -> Unit,
        onStderr: (ByteArray) -> Unit,
        readTimeoutMs: Int = DEFAULT_SHELL_V2_TIMEOUT_MS,
    ): Int {
        require(command.isNotBlank()) { "Command must not be blank" }
        val timeout = if (readTimeoutMs > 0) readTimeoutMs else DEFAULT_SHELL_V2_TIMEOUT_MS
        runCatching { socket.soTimeout = timeout }
        runCatching { if (useTls) tlsSocket.soTimeout = timeout }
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
                        return exitCode ?: EXIT_STATUS_UNKNOWN
                    }
                    else -> throw IOException("Unexpected ADB shell v2 packet 0x${message.command.toString(16)}")
                }
            }
        } finally {
            clearOpenStream(localId)
            runCatching { socket.soTimeout = 0 }
            runCatching { if (useTls) tlsSocket.soTimeout = 0 }
        }
    }

    fun root(listener: ((ByteArray) -> Unit)?) {
        val localId = 1
        write(A_OPEN, localId, 0, "root:")

        var message = read()
        when (message.command) {
            A_OKAY -> {
                while (true) {
                    message = read()
                    val remoteId = message.arg0
                    if (message.command == A_WRTE) {
                        if (message.data_length > 0) {
                            listener?.invoke(message.data!!)
                        }
                        write(A_OKAY, localId, remoteId)
                    } else if (message.command == A_CLSE) {
                        write(A_CLSE, localId, remoteId)
                        break
                    } else {
                        error("不是 A_WRTE 或 A_CLSE")
                    }
                }
            }

            else -> {
                Log.e(TAG, "不是A_OKAY响应")
                error("不是 A_OKAY")
            }
        }
    }

    fun tcpip(port: Int, listener: ((ByteArray) -> Unit)?) {
        val localId = 1
        write(A_OPEN, localId, 0, "tcpip:$port")

        var message = read()
        when (message.command) {
            A_OKAY -> {
                while (true) {
                    message = read()
                    val remoteId = message.arg0
                    if (message.command == A_WRTE) {
                        if (message.data_length > 0) {
                            listener?.invoke(message.data!!)
                        }
                        write(A_OKAY, localId, remoteId)
                    } else if (message.command == A_CLSE) {
                        write(A_CLSE, localId, remoteId)
                        break
                    } else {
                        error("不是 A_WRTE 或 A_CLSE")
                    }
                }
            }

            else -> {
                Log.e(TAG, "not A_OKAY")
                error("不是 A_OKAY")
            }
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) = write(
        AdbMessage(command, arg0, arg1, data)
    )

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) = write(
        AdbMessage(
            command,
            arg0,
            arg1,
            data
        )
    )

    private fun write(message: AdbMessage) {
        outputStream.write(message.toByteArray())
        outputStream.flush()
        Log.d(TAG, "写入 ${message.toStringShort()}")
    }

    private fun read(): AdbMessage {
        val buffer = ByteBuffer.allocate(AdbMessage.HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)

        inputStream.readFully(buffer.array(), 0, 24)

        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val checksum = buffer.int
        val magic = buffer.int
        
        val data: ByteArray?
        if (dataLength >= 0) {
            data = ByteArray(dataLength)
            inputStream.readFully(data, 0, dataLength)
        } else {
            data = null
        }
        
        val message = AdbMessage(command, arg0, arg1, dataLength, checksum, magic, data)
        message.validateOrThrow()
        Log.d(TAG, "读取 ${message.toStringShort()}")
        return message
    }

    companion object {
        const val EXIT_STATUS_UNKNOWN = -1
        const val DEFAULT_SHELL_V2_TIMEOUT_MS = 120_000
    }

    override fun close() {
        runCatching { plainInputStream.close() }
        runCatching { plainOutputStream.close() }
        runCatching { socket.close() }

        if (useTls) {
            runCatching { tlsInputStream.close() }
            runCatching { tlsOutputStream.close() }
            runCatching { tlsSocket.close() }
        }
    }
}



class AdbShellV2UnsupportedException(message: String) : IOException(message)
class AdbAuthRequiredException(message: String = "ADB key is not authorized on this device") : IOException(message)

sealed interface AdbShellV2Packet {
    data class Output(val isStderr: Boolean, val bytes: ByteArray) : AdbShellV2Packet
    data class Exit(val code: Int) : AdbShellV2Packet
    data class Unknown(val streamId: Int) : AdbShellV2Packet
}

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
                3 -> if (payload.isNotEmpty()) frames.add(AdbShellV2Packet.Exit(payload[0].toInt() and 0xff))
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
