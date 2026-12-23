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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnimationSpeedScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var appliedScale by remember { mutableStateOf<Float?>(null) }

    fun apply(scale: Float) {
        if (busy) return
        scope.launch {
            busy = true
            val result = runCatching { AnimationSpeedManager.setScale(scale) }
            if (result.isSuccess) {
                appliedScale = scale
                val label = when (scale) {
                    0f -> "关闭"
                    0.5f -> "0.5x"
                    else -> "1.0x"
                }
                Toast.makeText(context, "动画速度已设为 $label", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    context,
                    "应用失败，请确认 Shell 已激活：${result.exceptionOrNull()?.message.orEmpty()}",
                    Toast.LENGTH_LONG,
                ).show()
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("动画加速") },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "系统动画速度",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "通过 Shell（UID 2000）写入系统动画缩放值，写入后会读回校验是否真实生效。部分 ROM 重启后会恢复默认。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = { apply(1f) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("1.0x（系统默认）") }
            OutlinedButton(
                onClick = { apply(0.5f) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("0.5x（更流畅）") }
            OutlinedButton(
                onClick = { apply(0f) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("关闭动画（最快）") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

internal object AnimationSpeedManager {
    suspend fun setScale(scale: Float) {
        listOf(
            "window_animation_scale",
            "transition_animation_scale",
            "animator_duration_scale",
        ).forEach { key ->
            ShellCommandExecutor.execute("settings put global $key $scale")
            val actual = ShellCommandExecutor.execute("settings get global $key").trim()
            val value = actual.toFloatOrNull()
            check(value != null && kotlin.math.abs(value - scale) < 0.001f) {
                "系统未接受动画缩放设置（$key 读回值：$actual）"
            }
        }
    }
}
