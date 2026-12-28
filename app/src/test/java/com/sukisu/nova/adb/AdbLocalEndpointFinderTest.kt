package com.sukisu.nova.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class AdbLocalEndpointFinderTest {
    @Test
    fun parsesWirelessDebugSettingIntoThreeStates() {
        assertEquals(1, AdbLocalEndpointFinder.parseWirelessDebugSetting("1"))
        assertEquals(1, AdbLocalEndpointFinder.parseWirelessDebugSetting(" true "))
        assertEquals(0, AdbLocalEndpointFinder.parseWirelessDebugSetting("0"))
        assertEquals(0, AdbLocalEndpointFinder.parseWirelessDebugSetting("false"))
        assertNull(AdbLocalEndpointFinder.parseWirelessDebugSetting(null))
        assertNull(AdbLocalEndpointFinder.parseWirelessDebugSetting(""))
        assertNull(AdbLocalEndpointFinder.parseWirelessDebugSetting("garbage"))
    }

    @Test
    fun scanOnExplicitHostHonorsCancellation() {
        val started = System.nanoTime()
        val found = AdbLocalEndpointFinder.scanEphemeralPortsOn(
            host = "127.0.0.1",
            range = 32768..60999,
            shouldCancel = { true },
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("cancelled scan must return no ports, got $found", found.isEmpty())
        assertTrue("cancelled scan still ran for ${elapsedMs}ms", elapsedMs < 500)
    }

    @Test
    fun scanOnExplicitHostFindsLoopbackListener() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            assertTrue("expected ephemeral port, got $port", port in 32768..60999)
            val found = AdbLocalEndpointFinder.scanEphemeralPortsOn(
                host = "127.0.0.1",
                range = port..port,
            )
            assertTrue("listener $port not found in $found", found.contains(port))
        }
    }

    @Test
    fun parsesOnlyListeningTcpPorts() {
        val procNetTcp = """
            sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
             0: 0100007F:AE1B 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000        0 12345 1
             1: 00000000:0016 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0           0 12346 1
             2: 0100007F:1F90 0100007F:C350 01 00000000:00000000 00:00000000 00000000 2000        0 12347 1
             3: 00000000000000000000000000000000:1F91 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 12348 1
        """.trimIndent()

        // 0xAE1B = 44571 (adb wireless connect port), 0x0016 = 22,
        // 0x1F91 = 8081 over IPv6; the ESTABLISHED 0x1F90 (8080) row is skipped.
        assertEquals(listOf(44571, 22, 8081), AdbLocalEndpointFinder.parseListeningPorts(procNetTcp))
    }

    @Test
    fun ignoresMalformedLinesAndInvalidPorts() {
        val data = """
            header line
            0: garbage 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000 0 1 1
            1: 0100007F:0000 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000 0 1 1
            2: 0100007F:FFFFF 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000 0 1 1
            3: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000 0 1 1
        """.trimIndent()

        assertEquals(listOf(8080), AdbLocalEndpointFinder.parseListeningPorts(data))
    }

    @Test
    fun fastEphemeralScanFindsOpenLoopbackListener() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            assertTrue("expected ephemeral port, got $port", port in 32768..60999)
            val started = System.nanoTime()
            val found = AdbLocalEndpointFinder.scanEphemeralPorts(port..port)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("listener $port not found in $found", found.contains(port))
            assertTrue("single-port scan took ${elapsedMs}ms", elapsedMs < 2000)
        }
    }

    @Test
    fun fullRangeScanIsFastAndSkipsClosedPorts() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            assertTrue("expected ephemeral port, got $port", port in 32768..60999)
            val started = System.nanoTime()
            val found = AdbLocalEndpointFinder.scanEphemeralPorts(32768..60999)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("listener $port not found in full scan", found.contains(port))
            val closed = (32768..60999).first { it !in found }
            assertTrue("closed port $closed reported as open", closed !in found)
            assertTrue("full scan took ${elapsedMs}ms", elapsedMs < 3000)
        }
    }
}
