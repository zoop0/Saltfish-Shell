package com.sukisu.nova.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbShellV2PacketTest {
    @Test
    fun parsesStdoutFrames() {
        val packet = parseAdbShellV2Packet(byteArrayOf(1, 0x41, 0x42))
        assertTrue(packet is AdbShellV2Packet.Output)
        packet as AdbShellV2Packet.Output
        assertFalse(packet.isStderr)
        assertArrayEquals(byteArrayOf(0x41, 0x42), packet.bytes)
    }

    @Test
    fun parsesStderrFrames() {
        val packet = parseAdbShellV2Packet(byteArrayOf(2, 0x65, 0x72, 0x72))
        assertTrue(packet is AdbShellV2Packet.Output)
        packet as AdbShellV2Packet.Output
        assertTrue(packet.isStderr)
        assertArrayEquals(byteArrayOf(0x65, 0x72, 0x72), packet.bytes)
    }

    @Test
    fun parsesExitStatusAsUnsignedByte() {
        val packet = parseAdbShellV2Packet(byteArrayOf(3, 0xff.toByte()))
        assertTrue(packet is AdbShellV2Packet.Exit)
        assertEquals(255, (packet as AdbShellV2Packet.Exit).code)
    }

    @Test
    fun preservesUnknownFrameTypes() {
        val packet = parseAdbShellV2Packet(byteArrayOf(99, 1, 2))
        assertEquals(99, (packet as AdbShellV2Packet.Unknown).streamId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyFrame() {
        parseAdbShellV2Packet(byteArrayOf())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExitFrameWithoutStatus() {
        parseAdbShellV2Packet(byteArrayOf(3))
    }
}
