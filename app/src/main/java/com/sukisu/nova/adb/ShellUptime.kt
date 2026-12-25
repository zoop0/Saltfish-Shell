package com.sukisu.nova.adb

import android.content.SharedPreferences
import android.os.SystemClock

/**
 * Pure uptime arithmetic, kept separate from SharedPreferences so it can be
 * unit tested on the JVM.
 *
 * Product rules:
 *  - the clock starts once a session is verified (UID 2000) and pauses when the
 *    session ends, so a disconnect stops the counter,
 *  - reconnecting continues from the accumulated value instead of restarting it,
 *  - the accumulated value is persisted, so leaving the app does not lose time,
 *  - a run recorded in a previous boot never leaks into the current one, because
 *    [SystemClock.elapsedRealtime] restarts at zero on every boot.
 */
object ShellUptimeMath {
    data class Snapshot(
        /** True only while the session that started the clock is still live. */
        val running: Boolean,
        /** Accumulated time of previous runs plus the current run, in ms. */
        val elapsedMs: Long,
        /** Time folded in by previous runs, in ms. */
        val accumulatedMs: Long,
        /** Start of the current run, 0 when no run is in progress. */
        val startedAt: Long,
    )

    fun accumulateTotal(accumulated: Long, started: Long, now: Long): Long {
        val safeAccumulated = accumulated.coerceAtLeast(0L)
        return if (started > 0L && now >= started) {
            safeAccumulated + (now - started)
        } else {
            safeAccumulated
        }
    }

    fun resolve(
        accumulated: Long,
        started: Long,
        storedBoot: Int,
        currentBoot: Int,
        now: Long,
    ): Snapshot {
        val safeAccumulated = accumulated.coerceAtLeast(0L)
        val sameBoot = currentBoot < 0 || storedBoot < 0 || storedBoot == currentBoot
        val running = started > 0L && sameBoot && now >= started
        val elapsed = if (running) safeAccumulated + (now - started) else safeAccumulated
        return Snapshot(
            running = running,
            elapsedMs = elapsed,
            accumulatedMs = safeAccumulated,
            startedAt = if (running) started else 0L,
        )
    }
}

/**
 * Persists the Shell session uptime. See [ShellUptimeMath] for the rules.
 */
object ShellUptime {
    const val PREFS = "saltfish_activation"

    private const val KEY_STARTED = "activated_elapsed_realtime"
    private const val KEY_ACCUMULATED = "uptime_accumulated_ms"
    private const val KEY_BOOT = "activation_boot_count"

    /** A session just became usable: remember when it started. */
    fun start(
        prefs: SharedPreferences,
        bootCount: Int,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ) {
        prefs.edit()
            .putLong(KEY_STARTED, nowElapsed)
            .putInt(KEY_BOOT, bootCount)
            .apply()
    }

    /** The session ended: fold the current run into the accumulated total. */
    fun stop(
        prefs: SharedPreferences,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long {
        val total = ShellUptimeMath.accumulateTotal(
            accumulated = prefs.getLong(KEY_ACCUMULATED, 0L),
            started = prefs.getLong(KEY_STARTED, 0L),
            now = nowElapsed,
        )
        prefs.edit()
            .putLong(KEY_ACCUMULATED, total)
            .remove(KEY_STARTED)
            .apply()
        return total
    }

    /** Forget every counter; used when the ADB identity is invalidated. */
    fun reset(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_STARTED)
            .remove(KEY_ACCUMULATED)
            .remove(KEY_BOOT)
            .apply()
    }

    /** Current counter for display. */
    fun snapshot(
        prefs: SharedPreferences,
        currentBootCount: Int,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): ShellUptimeMath.Snapshot = ShellUptimeMath.resolve(
        accumulated = prefs.getLong(KEY_ACCUMULATED, 0L),
        started = prefs.getLong(KEY_STARTED, 0L),
        storedBoot = prefs.getInt(KEY_BOOT, -1),
        currentBoot = currentBootCount,
        now = nowElapsed,
    )
}
