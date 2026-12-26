package com.sukisu.nova.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class AdbLocalEndpointFinderTest {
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
}