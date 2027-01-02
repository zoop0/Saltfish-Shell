package com.sukisu.nova.adb

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** The three activation modes shown beside the Shell tag on the home card. */
enum class ShellMode(val label: String) {
    ADB("ADB"),
    ROOT("Root"),
    JAILBREAK("越狱模式"),
}

data class RootProbeResult(
    val available: Boolean,
    val permanent: Boolean,
    val mode: ShellMode,
    val suPath: String = "",
    val version: String = "",
    val summary: String,
)

/**
 * Real device scan: executes `su -c id -u` and inspects the root manager /
 * binary location. Permanent Magisk / KernelSU / APatch installs are labelled
 * Root; temporary root (e.g. obtained through wireless debugging) is labelled
 * 越狱模式; no usable root means ADB mode.
 */
object RootAccess {
    private const val AVAILABLE_CACHE_MS = 7_000L
    private const val UNAVAILABLE_CACHE_MS = 60_000L

    private var cachedAt = 0L
    private var cached: RootProbeResult? = null

    @Synchronized
    fun invalidate() {
        cached = null
        cachedAt = 0L
    }

    @Synchronized
    fun probe(force: Boolean = false): RootProbeResult {
        val now = SystemClock.elapsedRealtime()
        val existing = cached
        if (!force && existing != null) {
            val ttl = if (existing.available) AVAILABLE_CACHE_MS else UNAVAILABLE_CACHE_MS
            if (now - cachedAt < ttl) return existing
        }
        val fresh = probeUncached()
        cached = fresh
        cachedAt = SystemClock.elapsedRealtime()
        return fresh
    }

    private fun probeUncached(): RootProbeResult {
        // One single su invocation gathers uid + root manager details. This is
        // the same fast shape as Stellar's Shell.getShell().isRoot check while
        // still giving us the permanent/temporary classification for the UI.
        val details = runSuCommand(
            "echo __SF_UID__; id -u; " +
                "echo __SF_PATH__; command -v su 2>/dev/null || which su 2>/dev/null; " +
                "readlink -f \$(command -v su 2>/dev/null) 2>/dev/null; " +
                "echo __SF_VER__; su -v 2>/dev/null; su --version 2>/dev/null; " +
                "echo __SF_IND__; " +
                "pm list packages 2>/dev/null | grep -Ei 'magisk|kernelsu|apatch|sukisu|superuser'; " +
                "ls -d /data/adb/magisk /data/adb/modules /data/adb/ksu /data/adb/ap /data/adb/ksud " +
                "/sbin/.magisk /data/local/tmp/ksu* /data/local/tmp/ksud* /data/local/tmp/su* 2>/dev/null",
            8_000L,
        ).orEmpty()
        fun section(name: String): String {
            val start = details.indexOf(name)
            if (start < 0) return ""
            val after = details.substring(start + name.length)
            val next = Regex("__SF_(UID|PATH|VER|IND)__").find(after)?.range?.first ?: after.length
            return after.substring(0, next)
        }
        val uid = section("__SF_UID__").lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.toIntOrNull()
        if (uid != 0) {
            return RootProbeResult(
                available = false,
                permanent = false,
                mode = ShellMode.ADB,
                summary = "未检测到可用 Root（su 不存在或尚未授权），当前标识 ADB",
            )
        }
        val suPath = section("__SF_PATH__").lineSequence().map { it.trim() }.filter { it.isNotBlank() }
            .distinct().joinToString(" ")
        val version = section("__SF_VER__").lineSequence().map { it.trim() }.filter { it.isNotBlank() }
            .joinToString(" · ")
        val indicators = section("__SF_IND__")

        val combined = listOf(suPath, version, indicators).joinToString("\n")
        val tempSignal = Regex(
            "(/data/local/tmp|/tmp/|temporary|临时|ksu_tmp|tmp_root|tmp-ksu)",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(combined)
        val managerSignal = Regex(
            "(magisk|kernelsu|apatch|superuser|sukisu|/data/adb/modules|/data/adb/magisk|/data/adb/ksu|/data/adb/ap)",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(combined)
        val systemSu = suPath.split(Regex("\\s+")).any { path ->
            path.startsWith("/system/") || path.startsWith("/vendor/") ||
                path.startsWith("/product/") || path.startsWith("/sbin/")
        }
        val permanent = !tempSignal && (managerSignal || systemSu)
        val mode = if (permanent) ShellMode.ROOT else ShellMode.JAILBREAK
        val summary = if (permanent) {
            val label = when {
                version.contains("magisk", true) || indicators.contains("magisk", true) -> "Magisk"
                version.contains("kernelsu", true) || indicators.contains("ksu", true) -> "KernelSU"
                version.contains("apatch", true) || indicators.contains("/data/adb/ap", true) -> "APatch"
                else -> "系统 Root"
            }
            "检测到永久 Root（$label），标识 Root" + if (version.isNotBlank()) " · ${version.take(60)}" else ""
        } else {
            "检测到临时 Root，标识 越狱模式" + if (version.isNotBlank()) " · ${version.take(60)}" else ""
        }
        return RootProbeResult(
            available = true,
            permanent = permanent,
            mode = mode,
            suPath = suPath,
            version = version,
            summary = summary,
        )
    }

    private fun runSuCommand(command: String, timeoutMs: Long): String? {
        return runCatching {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count <= 0) break
                            output.append(buffer, 0, count)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                return@runCatching null
            }
            readerThread.join(500L)
            output.toString()
        }.getOrNull()
    }
}

/** Determines which of the three badges to show on the home hero card. */
object ShellModeDetector {
    fun detect(context: Context, force: Boolean = false): ShellMode {
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        val backend = prefs.getString("backend", "adb_shell")
        // Root activated through the ADB plugin belongs to the plugin only.
        // Never probe `su` from the main app process here: that would pop a
        // second Root prompt for Saltfish Shell and misreport the mode as ADB.
        if (prefs.getBoolean("root_via_plugin", false) && (backend == "root" || backend == "jailbreak")) {
            return if (backend == "root") ShellMode.ROOT else ShellMode.JAILBREAK
        }
        // Probe real root capability first. Previously the stored backend was
        // checked first, so after obtaining temporary root through the KSU
        // flow (while the transport was still marked adb_shell) the home card
        // kept claiming ADB mode even though `su -c id` returned uid=0.
        val probe = RootAccess.probe(force)
        if (probe.available) {
            val detected = if (probe.permanent) "root" else "jailbreak"
            if (backend in setOf("root", "jailbreak") && backend != detected) {
                prefs.edit().putString("backend", detected).apply()
            }
            return probe.mode
        }
        if (backend != "root" && backend != "jailbreak") return ShellMode.ADB
        // The temporary/permanent root transport really disappeared (su no
        // longer works). Drop the dead session honestly and fall back to ADB.
        if (AdbSessionManager.isRootBackend()) {
            AdbSessionManager.close()
            prefs.edit()
                .putBoolean("activated", false)
                .putBoolean("root_via_plugin", false)
                .putString("backend", "adb_shell")
                .putInt("shell_uid", -1)
                .putLong("activated_elapsed_realtime", 0L)
                .apply()
        }
        return ShellMode.ADB
    }
}

/**
 * Activates the real root transport (`su`) after probing the device. A failed
 * probe never fakes success and leaves the current ADB mode untouched.
 */
object RootActivation {
    suspend fun activate(context: Context): Result<ShellMode> = withContext(Dispatchers.IO) {
        runCatching {
            RootAccess.invalidate()
            val probe = RootAccess.probe(force = true)
            if (!probe.available) {
                error("未检测到可用 Root：su 不存在或未授权。无线调试模式请继续使用 ADB，临时 Root 需先在设备上取得后再扫描。")
            }
            AdbSessionManager.installRoot(permanent = probe.permanent)
            val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
            val bootCount = runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
            prefs.edit()
                .putBoolean("activated", true)
                .putString("backend", if (probe.permanent) "root" else "jailbreak")
                .putInt("shell_uid", 0)
                .apply()
            ShellUptime.start(prefs, bootCount)
            StellarCompatService.ensureRunningAsync(context)
            probe.mode
        }
    }
}

/** Marks a temporary-root shell session as active so the UI reports 越狱模式. */
object RootSessionMarker {
    fun markJailbreakActive(context: Context) {
        AdbSessionManager.installRoot(permanent = false)
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        val bootCount = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        prefs.edit()
            .putBoolean("activated", true)
            .putString("backend", "jailbreak")
            .putString("transport", "root")
            .putInt("shell_uid", 0)
            .apply()
        ShellUptime.start(prefs, bootCount)
        StellarCompatService.ensureRunningAsync(context)
    }
}
