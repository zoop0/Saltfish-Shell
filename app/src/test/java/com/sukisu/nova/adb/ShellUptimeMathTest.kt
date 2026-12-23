package com.sukisu.nova.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellUptimeMathTest {

    @Test
    fun firstRunCountsFromStart() {
        val snapshot = ShellUptimeMath.resolve(
            accumulated = 0L,
            started = 1_000L,
            storedBoot = 7,
            currentBoot = 7,
            now = 61_000L,
        )
        assertTrue(snapshot.running)
        assertEquals(60_000L, snapshot.elapsedMs)
    }

    @Test
    fun stopFoldsRunIntoAccumulated() {
        val total = ShellUptimeMath.accumulateTotal(accumulated = 30_000L, started = 100_000L, now = 130_000L)
        assertEquals(60_000L, total)
    }

    @Test
    fun restartContinuesInsteadOfResetting() {
        // 60s from the first run, 20s into the second run: the counter keeps both.
        val snapshot = ShellUptimeMath.resolve(
            accumulated = 60_000L,
            started = 500_000L,
            storedBoot = 3,
            currentBoot = 3,
            now = 520_000L,
        )
        assertTrue(snapshot.running)
        assertEquals(80_000L, snapshot.elapsedMs)
    }

    @Test
    fun afterDisconnectRunIsPaused() {
        val snapshot = ShellUptimeMath.resolve(
            accumulated = 60_000L,
            started = 0L,
            storedBoot = 3,
            currentBoot = 3,
            now = 999_000L,
        )
        assertFalse(snapshot.running)
        assertEquals(60_000L, snapshot.elapsedMs)
        assertEquals(0L, snapshot.startedAt)
    }

    @Test
    fun previousBootIsNotCounted() {
        val snapshot = ShellUptimeMath.resolve(
            accumulated = 60_000L,
            started = 900_000L,
            storedBoot = 3,
            currentBoot = 4,
            now = 950_000L,
        )
        assertFalse(snapshot.running)
        assertEquals(60_000L, snapshot.elapsedMs)
    }

    @Test
    fun clockThatWentBackwardsDoesNotOverflow() {
        val total = ShellUptimeMath.accumulateTotal(accumulated = 10_000L, started = 90_000L, now = 70_000L)
        assertEquals(10_000L, total)
    }
}
