package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.AllFilesAccess
import com.sukisu.nova.ui.util.AllFilesAccessCard
import com.sukisu.nova.ui.util.ShellCommandExecutor
import com.sukisu.nova.ui.util.rememberAllFilesAccessGranted
import com.sukisu.nova.ui.util.rememberAllFilesAccessRequester
import kotlinx.coroutines.launch

/**
 * Releases background processes and cached files through the verified ADB Shell
 * (UID 2000) session: `am kill-all` and `pm trim-caches`. Reads /proc/meminfo
 * before and after so the freed amount shown is a measured value, not a guess.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryCleanupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var totalKb by remember { mutableStateOf<Long?>(null) }
    var availableKb by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val allFilesGranted = rememberAllFilesAccessGranted()
    val requestAllFiles = rememberAllFilesAccessRequester()
    LaunchedEffect(allFilesGranted) {
        if (!allFilesGranted) {
            AllFilesAccess.tryGrantViaShell(context)
        }
    }

    suspend fun refresh() {
        val result = runCatching { MemoryInfoReader.read() }
        if (result.isSuccess) {
            val info = result.getOrNull()
            if (info != null) {
                totalKb = info.first
                availableKb = info.second
            }
        } else {
            message = "读取内存信息失败：${result.exceptionOrNull()?.message.orEmpty()}"
        }
    }

    LaunchedEffect(Unit) { refresh() }

    fun clean() {
        if (busy) return
        scope.launch {
            busy = true
            val before = availableKb
            val result = runCatching { MemoryCleaner.clean() }
            refresh()
            if (result.isSuccess) {
                val after = availableKb
                message = if (before != null && after != null) {
                    val freedMb = (after - before).coerceAtLeast(0L) / 1024
                    "已清理后台进程与缓存，可用内存增加约 $freedMb MB"
                } else {
                    "已清理后台进程与缓存"
                }
            } else {
                message = "清理失败：${result.exceptionOrNull()?.message.orEmpty()}"
            }
            Toast.makeText(context, message.orEmpty(), Toast.LENGTH_LONG).show()
            busy = false
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("内存清理", fontWeight = FontWeight.SemiBold) },
            navigationIcon = { TopBarBackButton(onClick = onBack) },
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        availableKb?.let { "可用内存：${it / 1024} MB" } ?: "可用内存：—",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        totalKb?.let { "总内存：${it / 1024} MB" } ?: "总内存：—",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val total = totalKb
                    val available = availableKb
                    if (total != null && available != null && total > 0) {
                        Text(
                            "可用占比：${(available * 100 / total)}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Text(
                "通过 Shell（UID 2000）执行 am kill-all 结束后台进程、pm trim-caches 清理缓存；不会关闭当前前台应用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AllFilesAccessCard(granted = allFilesGranted, onRequest = requestAllFiles)
            Button(
                onClick = { clean() },
                enabled = !busy && allFilesGranted,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("一键清理") }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        refresh()
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("刷新") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

internal object MemoryInfoReader {
    suspend fun read(): Pair<Long, Long> {
        val output = ShellCommandExecutor.execute("cat /proc/meminfo")
        var total = -1L
        var available = -1L
        output.lineSequence().forEach { line ->
            val parts = line.split(':', limit = 2)
            if (parts.size == 2) {
                val kb = parts[1].trim().substringBefore(' ').toLongOrNull()
                if (kb != null) {
                    when (parts[0].trim()) {
                        "MemTotal" -> total = kb
                        "MemAvailable" -> available = kb
                    }
                }
            }
        }
        check(total > 0 && available >= 0) { "无法解析 /proc/meminfo" }
        return total to available
    }
}

internal object MemoryCleaner {
    suspend fun clean() {
        val killed = ShellCommandExecutor.execute("am kill-all")
        checkRefused(killed, "am kill-all")
        val trimmed = ShellCommandExecutor.execute("pm trim-caches 1000000000000")
        checkRefused(trimmed, "pm trim-caches")
    }

    private fun checkRefused(output: String, command: String) {
        val refused = output.lineSequence().any { line ->
            val t = line.trim()
            t.startsWith("Error", ignoreCase = true) ||
                t.contains("Exception", ignoreCase = true) ||
                t.contains("Permission Denial", ignoreCase = true) ||
                t.contains("Unknown command", ignoreCase = true)
        }
        check(!refused) { "$command 被系统拒绝：${output.trim().take(200)}" }
    }
}
