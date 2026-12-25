package com.sukisu.nova.adb

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Long-running monitor for the verified ADB Shell session.
 *
 * It reads the real system logcat through the shell (uid 2000) connection and keeps
 * permission-related events in memory for the monitoring terminal. It never invents
 * events: every line shown in the terminal comes either from this polling loop or from
 * a shell command that was actually executed by [ShellPermissionManager].
 */
object ShellMonitor {
    data class Entry(
        val id: Long,
        val timestamp: Long,
        val kind: String,
        val packageName: String?,
        val message: String,
    )

    private const val MAX_ENTRIES = 300
    private const val POLL_INTERVAL_MS = 2_000L
    private const val LOGCAT_LINES = 160

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var nextId = 1L
    private val seenLines = LinkedHashSet<String>()

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Synchronized
    fun start(@Suppress("UNUSED_PARAMETER") context: Context) {
        if (job?.isActive == true) return
        job = scope.launch { pollLoop() }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _running.value = false
    }

    fun log(message: String, packageName: String? = null, kind: String = "INFO") {
        push(Entry(nextId++, System.currentTimeMillis(), kind, packageName, message))
    }

    fun clear() {
        synchronized(seenLines) { seenLines.clear() }
        _entries.value = emptyList()
    }

    private fun push(entry: Entry) {
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
    }

    private suspend fun pollLoop() {
        var wasConnected = false
        while (currentCoroutineContext().isActive) {
            try {
                if (!AdbSessionManager.isConnected()) {
                    if (wasConnected || _running.value) {
                        _running.value = false
                        log("Shell 会话已断开，等待重新激活", kind = "SESSION")
                    }
                    wasConnected = false
                    delay(1_000L)
                    continue
                }
                if (!wasConnected) {
                    wasConnected = true
                    log("监控终端已连接 ADB Shell（UID 2000），开始持续监测权限请求", kind = "SESSION")
                }
                _running.value = true
                val output = withContext(Dispatchers.IO) {
                    AdbSessionManager.execute("logcat -d -v brief -t $LOGCAT_LINES")
                }
                parseLogcat(output)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                _running.value = false
                delay(1_000L)
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun parseLogcat(output: String) {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines) {
            val hash = line.hashCode().toString() + ":" + line.length
            val isNew = synchronized(seenLines) { seenLines.add(hash) }
            if (!isNew) continue
            if (!looksLikePermissionEvent(line)) continue
            val pkg = extractPackage(line)
            val lower = line.lowercase(Locale.US)
            val state = when {
                lower.contains("granted=true") || lower.contains("grant runtime permission") ||
                    lower.contains("granted permission") || lower.contains("permission granted") -> "已授予"
                lower.contains("granted=false") || lower.contains("denied") ||
                    lower.contains("revoke") || lower.contains("permission denied") -> "未授予"
                else -> "请求权限"
            }
            val summary = line.substringAfter(": ", line).take(180)
            val display = if (pkg.isNullOrBlank()) "$state · $summary" else "$state · $pkg · $summary"
            log(display, pkg, kind = "PERM")
        }
        synchronized(seenLines) {
            while (seenLines.size > 800) {
                seenLines.remove(seenLines.first())
            }
        }
    }

    private fun looksLikePermissionEvent(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        if (!lower.contains("permission")) return false
        val tags = listOf(
            "grantpermissionsactivity", "permissioncontroller", "permissionmanager",
            "permissionmanagerService".lowercase(Locale.US), "permissioncache", "appops",
            "grantpermission", "revokepermission", "packagepermission",
        )
        return tags.any { lower.contains(it) }
    }

    private val packageRegex = Regex("\\b([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)\\b")
    private val packagePrefixes = listOf("com.", "org.", "io.", "me.", "cn.", "net.", "app.", "dev.", "tv.", "top.", "xyz.")

    private fun extractPackage(line: String): String? {
        return packageRegex.findAll(line)
            .map { it.groupValues[1] }
            .firstOrNull { candidate ->
                val lower = candidate.lowercase(Locale.US)
                packagePrefixes.any { lower.startsWith(it) } &&
                    !lower.startsWith("android.") &&
                    !lower.startsWith("com.android.") &&
                    !lower.startsWith("com.google.") &&
                    !lower.contains(".permission") &&
                    !lower.contains("permission.") &&
                    !lower.contains("perm.") &&
                    !lower.endsWith(".permission")
            }
    }

    fun formatTime(timestamp: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
}