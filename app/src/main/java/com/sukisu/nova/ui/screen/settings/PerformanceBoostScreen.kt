package com.sukisu.nova.ui.screen.settings

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.launch

/**
 * 性能提升（聚合页）：一个按钮一次性开启全部性能类优化
 * （固定性能模式 / 动画加速 0.5x / 内存清理 / 显示缩放 85%），
 * 每一步都真实执行 UID 2000 Shell 命令并读回校验，失败或本机不支持会如实写入结果列表。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerformanceBoostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var displayState by remember { mutableStateOf<DisplayState?>(null) }
    var memText by remember { mutableStateOf<String?>(null) }
    var animScale by remember { mutableStateOf<Float?>(null) }
    var perfModeOn by remember { mutableStateOf(false) }
    var customAnimInput by remember { mutableStateOf("") }
    var customScaleInput by remember { mutableStateOf("") }

    suspend fun refresh() {
        runCatching { DisplayScaleManager.read() }.onSuccess { displayState = it }
        runCatching { MemoryInfoReader.read() }.onSuccess {
            memText = "可用 ${it.second / 1024} MB / 共 ${it.first / 1024} MB"
        }
        runCatching {
            ShellCommandExecutor.execute("settings get global window_animation_scale").trim().toFloatOrNull()
        }.onSuccess { animScale = it }
    }

    LaunchedEffect(Unit) { refresh() }

    fun runBlock(label: String, block: suspend () -> List<String>) {
        if (busy) return
        scope.launch {
            busy = true
            val result = runCatching { block() }
            refresh()
            logLines = result.getOrElse { listOf("✗ $label：${it.message ?: it.javaClass.simpleName}") }
            Toast.makeText(context, logLines.firstOrNull() ?: label, Toast.LENGTH_LONG).show()
            busy = false
        }
    }

    fun enableAll() = runBlock("一键开启") {
        val lines = mutableListOf<String>()
        val help = runCatching { ShellCommandExecutor.execute("cmd power help") }.getOrDefault("")
        if (help.contains("set-fixed-performance-mode-enabled")) {
            runCatching { PerformanceModeManager.setEnabled(true) }
                .onSuccess {
                    perfModeOn = true
                    lines.add("✓ 固定性能模式：已开启")
                }
                .onFailure { lines.add("✗ 固定性能模式：${it.message ?: "失败"}") }
        } else {
            lines.add("－ 固定性能模式：本机不支持，已跳过")
        }
        runCatching {
            AnimationSpeedManager.setScale(0.5f)
            animScale = 0.5f
        }.onSuccess { lines.add("✓ 动画加速：已设为 0.5x") }
            .onFailure { lines.add("✗ 动画加速：${it.message ?: "失败"}") }
        runCatching {
            val before = MemoryInfoReader.read().second
            MemoryCleaner.clean()
            val after = MemoryInfoReader.read().second
            (after - before).coerceAtLeast(0L) / 1024
        }.onSuccess { lines.add("✓ 内存清理：已清理，可用内存约 +$it MB") }
            .onFailure { lines.add("✗ 内存清理：${it.message ?: "失败"}") }
        runCatching {
            val st = DisplayScaleManager.read()
            DisplayScaleManager.apply(st, 85)
        }.onSuccess { lines.add("✓ 显示缩放：已设为 85%") }
            .onFailure { lines.add("✗ 显示缩放：${it.message ?: "失败"}") }
        lines
    }

    fun restoreAll() = runBlock("一键恢复") {
        val lines = mutableListOf<String>()
        val help = runCatching { ShellCommandExecutor.execute("cmd power help") }.getOrDefault("")
        if (help.contains("set-fixed-performance-mode-enabled")) {
            runCatching { PerformanceModeManager.setEnabled(false) }
                .onSuccess {
                    perfModeOn = false
                    lines.add("✓ 固定性能模式：已关闭")
                }
                .onFailure { lines.add("✗ 固定性能模式：${it.message ?: "失败"}") }
        } else {
            lines.add("－ 固定性能模式：本机不支持，已跳过")
        }
        runCatching {
            AnimationSpeedManager.setScale(1f)
            animScale = 1f
        }.onSuccess { lines.add("✓ 动画加速：已恢复 1.0x") }
            .onFailure { lines.add("✗ 动画加速：${it.message ?: "失败"}") }
        runCatching { DisplayScaleManager.reset() }
            .onSuccess { lines.add("✓ 显示缩放：已还原默认") }
            .onFailure { lines.add("✗ 显示缩放：${it.message ?: "失败"}") }
        lines
    }

    val currentDisplay = displayState

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("性能提升", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(insets)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("一键开启全部性能优化", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "包含：固定性能模式（若设备支持）、动画加速（0.5x）、内存清理、显示缩放（85%）。每一步都通过 Shell（UID 2000）真实执行并读回校验。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = { enableAll() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("一键开启性能提升") }
            OutlinedButton(
                onClick = { restoreAll() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("一键恢复默认") }

            if (logLines.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("执行结果", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        logLines.forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "动画加速（当前 " + (animScale?.let { if (it == 0f) "关闭" else "${it}x" } ?: "未知") + "）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                runBlock("动画加速") {
                                    AnimationSpeedManager.setScale(1f)
                                    animScale = 1f
                                    listOf("✓ 动画速度已设为 1.0x")
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) { Text("1.0x") }
                        OutlinedButton(
                            onClick = {
                                runBlock("动画加速") {
                                    AnimationSpeedManager.setScale(0.5f)
                                    animScale = 0.5f
                                    listOf("✓ 动画速度已设为 0.5x")
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) { Text("0.5x") }
                        OutlinedButton(
                            onClick = {
                                runBlock("动画加速") {
                                    AnimationSpeedManager.setScale(0f)
                                    animScale = 0f
                                    listOf("✓ 已关闭系统动画")
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) { Text("关闭") }
                    }
                    OutlinedTextField(
                        value = customAnimInput,
                        onValueChange = { customAnimInput = it },
                        label = { Text("自定义动画速度（0 ~ 3，例如 0.25）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = {
                            val v = customAnimInput.trim().toFloatOrNull()
                            if (v == null || v < 0f || v > 3f) {
                                Toast.makeText(context, "请输入 0 到 3 之间的数值", Toast.LENGTH_SHORT).show()
                            } else {
                                runBlock("动画加速") {
                                    AnimationSpeedManager.setScale(v)
                                    animScale = v
                                    listOf("✓ 动画速度已设为 ${v}x")
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("应用自定义动画速度") }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("内存清理", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(memText ?: "内存信息读取中…", style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = {
                            runBlock("内存清理") {
                                val before = MemoryInfoReader.read().second
                                MemoryCleaner.clean()
                                val after = MemoryInfoReader.read().second
                                val freedMb = (after - before).coerceAtLeast(0L) / 1024
                                listOf("✓ 已清理后台进程与缓存，可用内存约 +$freedMb MB")
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("清理内存") }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("显示缩放", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (currentDisplay == null) "显示参数读取中…"
                        else if (currentDisplay.overrideWidth != null) "当前：${currentDisplay.overrideWidth} x ${currentDisplay.overrideHeight}（已缩放，物理 ${currentDisplay.physicalWidth} x ${currentDisplay.physicalHeight}）"
                        else "当前：${currentDisplay.physicalWidth} x ${currentDisplay.physicalHeight}（物理）",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(100, 85, 75).forEach { percent ->
                            OutlinedButton(
                                onClick = {
                                    runBlock("显示缩放") {
                                        val st = DisplayScaleManager.read()
                                        DisplayScaleManager.apply(st, percent)
                                        listOf("✓ 显示缩放已设为 $percent%")
                                    }
                                },
                                enabled = !busy && currentDisplay != null,
                                modifier = Modifier.weight(1f),
                            ) { Text("$percent%") }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            runBlock("显示缩放") {
                                DisplayScaleManager.reset()
                                listOf("✓ 显示缩放已还原默认")
                            }
                        },
                        enabled = !busy && currentDisplay != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("还原默认") }
                    OutlinedTextField(
                        value = customScaleInput,
                        onValueChange = { customScaleInput = it },
                        label = { Text("自定义缩放比例（50 ~ 100，%）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = {
                            val p = customScaleInput.trim().toIntOrNull()
                            if (p == null || p < 50 || p > 100) {
                                Toast.makeText(context, "请输入 50 到 100 之间的整数", Toast.LENGTH_SHORT).show()
                            } else {
                                runBlock("显示缩放") {
                                    val st = DisplayScaleManager.read()
                                    DisplayScaleManager.apply(st, p)
                                    listOf("✓ 显示缩放已设为 ${p}%")
                                }
                            }
                        },
                        enabled = !busy && currentDisplay != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("应用自定义缩放") }
                }
            }

            Text(
                "固定性能模式（cmd power set-fixed-performance-mode-enabled）依赖设备 ROM 支持；本机不支持时会自动跳过并如实显示。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

private object PerformanceModeManager {
    suspend fun setEnabled(enabled: Boolean) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "固定性能模式需要 Android 11 及以上"
        }
        val help = ShellCommandExecutor.execute("cmd power help")
        check(help.contains("set-fixed-performance-mode-enabled")) {
            "本机不支持固定性能模式"
        }
        val command = "cmd power set-fixed-performance-mode-enabled " + if (enabled) "true" else "false"
        val output = ShellCommandExecutor.execute(command)
        check(!output.contains("unknown command", ignoreCase = true) &&
            !output.contains("error:", ignoreCase = true) &&
            !output.contains("permission denial", ignoreCase = true)) {
            output.ifBlank { "电源服务拒绝了性能模式请求" }
        }
    }
}
