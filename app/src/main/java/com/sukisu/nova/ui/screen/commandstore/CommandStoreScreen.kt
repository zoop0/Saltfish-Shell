package com.sukisu.nova.ui.screen.commandstore

import android.widget.Toast
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.data.repository.CommandInstruction
import com.sukisu.nova.data.repository.CommandStoreConsent
import com.sukisu.nova.data.repository.CommandStoreRepository
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WarnRed = Color(0xFFE5484D)
private val DouyinBlue = Color(0xFF1683F8)
private val DouyinBlueLight = Color(0xFF49B7FF)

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
    var agreed by remember { mutableStateOf(CommandStoreConsent.isAccepted(context)) }
    var pending by remember { mutableStateOf<CommandInstruction?>(null) }
    var runningId by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<CommandResult?>(null) }

    // Every entry into the store fetches the latest catalog from the backend.
    // Deleted instructions disappear because the new list fully replaces the old one.
    LaunchedEffect(agreed) {
        if (agreed) CommandStoreRepository.refresh()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        agreed = CommandStoreConsent.isAccepted(context)
        if (agreed) scope.launch { CommandStoreRepository.refresh() }
    }

    if (!agreed) {
        AlertDialog(
            onDismissRequest = { onBack() },
            title = { Text("指令商店用户协议", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "欢迎使用指令商店。商店中的指令由后台编辑并发布，点击指令可查看使用步骤和完整命令，经你确认后才会通过已激活的 Shell 会话执行。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "标记为“修改系统”的指令会更改系统设置或功能，执行前会以红字提示；请确认了解指令内容后再执行。官方认证仅代表该指令由后台标注认证。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "同意后，每次进入指令商店都会自动向后台刷新最新指令列表，已删除的指令将不再显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    CommandStoreConsent.accept(context)
                    agreed = true
                }) { Text("同意并继续") }
            },
            dismissButton = {
                TextButton(onClick = { onBack() }) { Text("暂不同意") }
            },
        )
        return
    }

    val grouped = remember(state.items, state.categories) {
        val known = state.categories.map { cat ->
            cat.title to state.items.filter { it.categoryId == cat.id }
        }.filter { it.second.isNotEmpty() }
        val knownIds = state.categories.map { it.id }.toSet()
        val rest = state.items.filter { it.categoryId.isBlank() || it.categoryId !in knownIds }
        if (rest.isEmpty()) known
        else known + ((if (known.isEmpty()) "" else "未分类") to rest)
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
                    grouped.forEach { (sectionTitle, sectionItems) ->
                        if (sectionTitle.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(4.dp)
                                        .height(16.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                                Text(
                                    text = sectionTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${sectionItems.size} 条",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        sectionItems.forEach { item ->
                            CommandCard(
                                item = item,
                                running = runningId == item.id,
                                enabled = runningId == null,
                                onClick = { pending = item },
                            )
                        }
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = target.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (target.official) OfficialCertifiedBadge()
                    }
                    if (target.steps.isNotEmpty()) {
                        Text(
                            text = "使用步骤",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        target.steps.forEachIndexed { index, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Text(
                                    text = step,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    Text(
                        text = "完整指令",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = target.command,
                            modifier = Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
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

/** Douyin-style blue V verification mark used after officially certified instruction names. */
@Composable
fun OfficialCertifiedBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Canvas(modifier = Modifier.size(16.dp)) {
            val radius = size.minDimension / 2f
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(DouyinBlue, DouyinBlueLight),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
                radius = radius,
            )
            val w = size.width
            val h = size.height
            val v = Path().apply {
                moveTo(w * 0.27f, h * 0.31f)
                lineTo(w * 0.43f, h * 0.68f)
                lineTo(w * 0.56f, h * 0.44f)
                lineTo(w * 0.66f, h * 0.56f)
                lineTo(w * 0.76f, h * 0.27f)
            }
            drawPath(
                path = v,
                color = Color.White,
                style = Stroke(
                    width = w * 0.115f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
        Text(
            text = "官方认证",
            color = DouyinBlue,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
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
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.official) {
                    OfficialCertifiedBadge()
                }
            }
            if (running) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        if (item.description.isNotBlank()) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (item.modifiesSystem) {
                TagChip(text = "修改系统", background = WarnRed, foreground = Color.White)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = "点击查看步骤与完整指令",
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