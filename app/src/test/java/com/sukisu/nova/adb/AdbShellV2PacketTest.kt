package com.sukisu.nova.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbShellV2PacketTest {
    private fun frame(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(5 + payload.size)
        out[0] = id.toByte()
        out[1] = (payload.size and 0xff).toByte()
        out[2] = ((payload.size shr 8) and 0xff).toByte()
        out[3] = ((payload.size shr 16) and 0xff).toByte()
        out[4] = ((payload.size shr 24) and 0xff).toByte()
        payload.copyInto(out, 5)
        return out
    }

    @Test
    fun parsesStdoutFrames() {
        val packet = parseAdbShellV2Packet(frame(1, byteArrayOf(0x41, 0x42)))
        assertTrue(packet is AdbShellV2Packet.Output)
        packet as AdbShellV2Packet.Output
        assertFalse(packet.isStderr)
        assertArrayEquals(byteArrayOf(0x41, 0x42), packet.bytes)
    }

    @Test
    fun parsesStderrFrames() {
        val packet = parseAdbShellV2Packet(frame(2, byteArrayOf(0x65, 0x72, 0x72)))
        assertTrue(packet is AdbShellV2Packet.Output)
        packet as AdbShellV2Packet.Output
        assertTrue(packet.isStderr)
        assertArrayEquals(byteArrayOf(0x65, 0x72, 0x72), packet.bytes)
    }

    @Test
    fun parsesExitStatusAsUnsignedByte() {
        val packet = parseAdbShellV2Packet(frame(3, byteArrayOf(0xff.toByte())))
        assertTrue(packet is AdbShellV2Packet.Exit)
        assertEquals(255, (packet as AdbShellV2Packet.Exit).code)
    }

    @Test
    fun preservesUnknownFrameTypes() {
        val packet = parseAdbShellV2Packet(frame(99, byteArrayOf(1, 2)))
        assertEquals(99, (packet as AdbShellV2Packet.Unknown).streamId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyFrame() {
        parseAdbShellV2Packet(byteArrayOf())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExitFrameWithoutStatus() {
        parseAdbShellV2Packet(frame(3, byteArrayOf()))
    }

    @Test
    fun decoderAccumulatesFramesSplitAcrossWrites() {
        val whole = frame(1, "hello".toByteArray())
        val decoder = AdbShellV2Decoder()
        assertTrue(decoder.feed(whole.copyOfRange(0, 3)).isEmpty())
        val frames = decoder.feed(whole.copyOfRange(3, whole.size))
        assertEquals(1, frames.size)
        assertArrayEquals("hello".toByteArray(), (frames[0] as AdbShellV2Packet.Output).bytes)
    }

    @Test
    fun decoderSplitsMultipleFramesInOneWrite() {
        val merged = frame(1, "out".toByteArray()) + frame(2, "err".toByteArray()) + frame(3, byteArrayOf(7))
        val frames = AdbShellV2Decoder().feed(merged)
        assertEquals(3, frames.size)
        assertArrayEquals("out".toByteArray(), (frames[0] as AdbShellV2Packet.Output).bytes)
        assertTrue((frames[1] as AdbShellV2Packet.Output).isStderr)
        assertEquals(7, (frames[2] as AdbShellV2Packet.Exit).code)
    }
}
