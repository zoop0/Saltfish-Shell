/* Adapted from RikkaApps/Shizuku (Apache-2.0); see LICENSE and upstream source attribution. */
package com.sukisu.nova.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder

class AdbMessage(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val dataLength: Int,
    val dataChecksum: Int,
    val magic: Int,
    val data: ByteArray?,
) {
    constructor(command: Int, arg0: Int, arg1: Int, data: String) :
        this(command, arg0, arg1, "$data\u0000".toByteArray())

    constructor(command: Int, arg0: Int, arg1: Int, data: ByteArray?) :
        this(command, arg0, arg1, data?.size ?: 0, checksum(data),
            (command.toLong() xor 0xFFFFFFFFL).toInt(), data)

    fun validateOrThrow() {
        require(command == (magic xor -1)) { "Invalid ADB packet magic" }
        require(dataLength in 0..MAX_DATA_LENGTH) { "Invalid ADB packet length: $dataLength" }
        require(dataLength == (data?.size ?: 0)) { "ADB packet payload length mismatch" }
        require(dataLength == 0 || checksum(data) == dataChecksum) { "Invalid ADB packet checksum" }
    }

    fun toByteArray(): ByteArray = ByteBuffer.allocate(HEADER_LENGTH + (data?.size ?: 0))
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(command).putInt(arg0).putInt(arg1).putInt(dataLength)
        .putInt(dataChecksum).putInt(magic).apply { data?.let { put(it) } }.array()

    companion object {
        const val HEADER_LENGTH = 24
        const val MAX_DATA_LENGTH = 1024 * 1024

        private fun checksum(data: ByteArray?): Int =
            data?.fold(0) { sum, byte -> sum + (byte.toInt() and 0xff) } ?: 0
    }
}
