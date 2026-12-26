package com.sukisu.nova.ui.screen.commandstore

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.data.repository.CommandInstruction
import com.sukisu.nova.data.repository.CommandStoreRepository
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WarnRed = Color(0xFFE5484D)

private data class CommandResult(
    val instructionId: String,
    val title: String,
    val output: String,
    val exitCode: Int?,
    val failed: Boolean,
    val durationMs: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommandStoreScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by CommandStoreRepository.state.collectAsState()
    var pending by remember { mutableStateOf<CommandInstruction?>(null) }
    var runningId by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<CommandResult?>(null) }

    LaunchedEffect(Unit) {
        CommandStoreRepository.ensureLoaded()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "指令商店",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                actions = {
                    TextButton(onClick = {
                        scope.launch { CommandStoreRepository.refresh() }
                    }) {
                        Text("刷新")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            result?.let { current ->
                ResultCard(current)
            }

            when {
                state.loading && state.items.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(200.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.items.isEmpty() -> {
                    EmptyCard(
                        message = state.error ?: "后台还没有上传指令",
                        canRetry = state.error != null,
                        onRetry = { scope.launch { CommandStoreRepository.refresh() } },
                    )
                }

                else -> {
                    state.error?.let { error ->
                        Text(
                            text = "刷新失败：$error（显示上次缓存）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    state.items.forEach { item ->
                        CommandCard(
                            item = item,
                            running = runningId == item.id,
                            enabled = runningId == null,
                            onClick = { pending = item },
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    pending?.let { target ->
        AlertDialog(
            onDismissRequest = { if (runningId == null) pending = null },
            title = { Text("是否执行该指令？", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = target.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = target.command,
                            modifier = Modifier.padding(12.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                    if (target.description.isNotBlank()) {
                        Text(
                            text = target.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (target.modifiesSystem) {
                        Text(
                            text = "指令可能会更改系统设置及功能",
                            color = WarnRed,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!AdbSessionManager.isConnected()) {
                            Toast.makeText(context, "请先激活 Shell 后再执行", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        pending = null
                        runningId = target.id
                        result = null
                        scope.launch {
                            val startedAt = System.currentTimeMillis()
                            val outcome = runCatching {
                                withContext(Dispatchers.IO) {
                                    AdbSessionManager.executeStreamingWithExit(target.command) { _, _ -> }
                                }
                            }
                            val elapsed = System.currentTimeMillis() - startedAt
                            result = outcome.fold(
                                onSuccess = { execution ->
                                    val text = buildString {
                                        if (execution.stdout.isNotBlank()) append(execution.stdout.trimEnd())
                                        if (execution.stderr.isNotBlank()) {
                                            if (isNotEmpty()) append("\n")
                                            append(execution.stderr.trimEnd())
                                        }
                                        if (isEmpty()) append("（无输出）")
                                    }
                                    CommandResult(
                                        instructionId = target.id,
                                        title = target.title,
                                        output = text.take(8000),
                                        exitCode = execution.exitCode,
                                        failed = execution.exitCode != null && execution.exitCode != 0,
                                        durationMs = elapsed,
                                    )
                                },
                                onFailure = { error ->
                                    CommandResult(
                                        instructionId = target.id,
                                        title = target.title,
                                        output = error.message ?: "执行失败",
                                        exitCode = null,
                                        failed = true,
                                        durationMs = elapsed,
                                    )
                                },
                            )
                            runningId = null
                        }
                    },
                    colors = if (target.modifiesSystem) {
                        ButtonDefaults.buttonColors(containerColor = WarnRed, contentColor = Color.White)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) {
                    Text("执行")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pending = null },
                    enabled = runningId == null,
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun CommandCard(
    item: CommandInstruction,
    running: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TagChip(text = "指令", background = MaterialTheme.colorScheme.surfaceVariant, foreground = MaterialTheme.colorScheme.onSurfaceVariant)
            TagChip(text = "Shell", background = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), foreground = MaterialTheme.colorScheme.primary)
            if (item.modifiesSystem) {
                TagChip(text = "修改系统", background = WarnRed, foreground = Color.White)
            }
            Spacer(Modifier.weight(1f))
            if (running) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.description.isNotBlank()) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = item.command,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (item.modifiesSystem) "点击后确认执行 · 会修改系统" else "点击后确认执行",
                style = MaterialTheme.typography.bodySmall,
                color = if (item.modifiesSystem) WarnRed else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "查看",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TagChip(text: String, background: Color, foreground: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(background)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = foreground,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 14.sp,
        )
    }
}

@Composable
private fun ResultCard(result: CommandResult) {
    val shape = RoundedCornerShape(20.dp)
    val accent = if (result.failed) WarnRed else Color(0xFF2E9E5B)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = result.title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = buildString {
                    append(if (result.failed) "执行失败" else "执行完成")
                    result.exitCode?.let { append(" · exit $it") }
                    append(" · ${result.durationMs}ms")
                },
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = result.output,
                modifier = Modifier.padding(12.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun EmptyCard(message: String, canRetry: Boolean, onRetry: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(horizontal = 20.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "指令商店",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (canRetry) {
            TextButton(onClick = onRetry) { Text("重新加载") }
        }
    }
}