package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.launch

internal data class DisplayState(
    val physicalWidth: Int,
    val physicalHeight: Int,
    val physicalDensity: Int,
    val overrideWidth: Int?,
    val overrideHeight: Int?,
    val overrideDensity: Int?,
)

/**
 * Lowers the logical display resolution / DPI through `wm size` and `wm density`
 * (allowed for the shell UID) to reduce GPU load on low-end devices. Every
 * change is verified by reading the values back; "还原默认" clears the override.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DisplayScaleScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<DisplayState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val result = runCatching { DisplayScaleManager.read() }
        if (result.isSuccess) {
            state = result.getOrNull()
        } else {
            message = "读取显示参数失败：${result.exceptionOrNull()?.message.orEmpty()}"
        }
    }

    LaunchedEffect(Unit) { refresh() }

    fun runAction(label: String, action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            val result = runCatching { action() }
            refresh()
            message = if (result.isSuccess) label else "设置失败：${result.exceptionOrNull()?.message.orEmpty()}"
            Toast.makeText(context, message.orEmpty(), Toast.LENGTH_LONG).show()
            busy = false
        }
    }

    val current = state

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("显示缩放", fontWeight = FontWeight.SemiBold) },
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
                    val sizeText = if (current == null) "—" else if (current.overrideWidth != null && current.overrideHeight != null) {
                        "${current.overrideWidth} x ${current.overrideHeight}（已缩放，物理 ${current.physicalWidth} x ${current.physicalHeight}）"
                    } else {
                        "${current.physicalWidth} x ${current.physicalHeight}（物理）"
                    }
                    Text("当前分辨率：$sizeText", style = MaterialTheme.typography.bodyMedium)
                    val densityText = if (current == null) "—" else if (current.overrideDensity != null) {
                        "${current.overrideDensity}（已缩放，物理 ${current.physicalDensity}）"
                    } else {
                        "${current.physicalDensity}（物理）"
                    }
                    Text("当前 DPI：$densityText", style = MaterialTheme.typography.bodyMedium)
                    message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Text(
                "通过 Shell（UID 2000）执行 wm size / wm density，降低逻辑分辨率与 DPI，减轻 GPU 负担。随时可点击「还原默认」恢复。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { current?.let { s -> runAction("已切换到 100%") { DisplayScaleManager.apply(s, 100) } } },
                    enabled = !busy && current != null,
                    modifier = Modifier.weight(1f),
                ) { Text("100%") }
                OutlinedButton(
                    onClick = { current?.let { s -> runAction("已切换到 85%") { DisplayScaleManager.apply(s, 85) } } },
                    enabled = !busy && current != null,
                    modifier = Modifier.weight(1f),
                ) { Text("85%") }
                OutlinedButton(
                    onClick = { current?.let { s -> runAction("已切换到 75%") { DisplayScaleManager.apply(s, 75) } } },
                    enabled = !busy && current != null,
                    modifier = Modifier.weight(1f),
                ) { Text("75%") }
            }
            Button(
                onClick = { runAction("已还原为默认显示") { DisplayScaleManager.reset() } },
                enabled = !busy && current != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("还原默认") }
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

internal object DisplayScaleManager {
    private val REFUSED = listOf("Error", "Exception", "Permission Denial", "Unknown command")

    suspend fun read(): DisplayState {
        val sizeOutput = ShellCommandExecutor.execute("wm size")
        val densityOutput = ShellCommandExecutor.execute("wm density")
        val physicalSize = Regex("Physical size:\\s*(\\d+)x(\\d+)").find(sizeOutput)
            ?: error("无法读取物理分辨率：${sizeOutput.trim().take(120)}")
        val overrideSize = Regex("Override size:\\s*(\\d+)x(\\d+)").find(sizeOutput)
        val physicalDensity = Regex("Physical density:\\s*(\\d+)").find(densityOutput)?.groupValues?.get(1)?.toIntOrNull()
            ?: error("无法读取物理 DPI：${densityOutput.trim().take(120)}")
        val overrideDensity = Regex("Override density:\\s*(\\d+)").find(densityOutput)?.groupValues?.get(1)?.toIntOrNull()
        return DisplayState(
            physicalWidth = physicalSize.groupValues[1].toInt(),
            physicalHeight = physicalSize.groupValues[2].toInt(),
            physicalDensity = physicalDensity,
            overrideWidth = overrideSize?.groupValues?.get(1)?.toIntOrNull(),
            overrideHeight = overrideSize?.groupValues?.get(2)?.toIntOrNull(),
            overrideDensity = overrideDensity,
        )
    }

    suspend fun apply(current: DisplayState, percent: Int) {
        val width = (current.physicalWidth * percent / 100).coerceAtLeast(320)
        val height = (current.physicalHeight * percent / 100).coerceAtLeast(320)
        val density = (current.physicalDensity * percent / 100).coerceAtLeast(120)
        val output = ShellCommandExecutor.execute("wm size ${width}x${height}; wm density $density")
        checkRefused(output)
        val verify = read()
        check(verify.overrideWidth == width && verify.overrideHeight == height && verify.overrideDensity == density) {
            "系统未接受显示缩放（当前 ${verify.overrideWidth}x${verify.overrideHeight} / ${verify.overrideDensity}）"
        }
    }

    suspend fun reset() {
        val output = ShellCommandExecutor.execute("wm size reset; wm density reset")
        checkRefused(output)
        val verify = read()
        check(verify.overrideWidth == null && verify.overrideDensity == null) { "显示缩放未能恢复" }
    }

    private fun checkRefused(output: String) {
        val refused = output.lineSequence().any { line ->
            REFUSED.any { line.trim().contains(it, ignoreCase = true) }
        }
        check(!refused) { output.trim().take(200).ifBlank { "系统拒绝了显示缩放请求" } }
    }
}
