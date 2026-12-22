package com.sukisu.nova.ui.screen.scripts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.sukisu.nova.adb.AdbInteractiveShellSession
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.TerminalCommandHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class InteractiveTerminalOutput(val text: String, val isStderr: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InteractiveTerminalScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val historyPrefs = remember(context) { context.getSharedPreferences("saltfish_terminal", 0) }
    val history = remember(historyPrefs) {
        mutableStateListOf<String>().apply {
            addAll(TerminalCommandHistory.decode(historyPrefs.getString("command_history", null).orEmpty()))
        }
    }
    val output = remember { mutableStateListOf<InteractiveTerminalOutput>() }
    val updates = remember { Channel<InteractiveTerminalOutput>(Channel.BUFFERED) }
    val listState = rememberLazyListState()
    var session by remember { mutableStateOf<AdbInteractiveShellSession?>(null) }
    var command by rememberSaveable { mutableStateOf("") }
    var connecting by remember { mutableStateOf(true) }
    var connected by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var historyExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        for (line in updates) {
            output.add(line)
            if (output.size > 1200) output.removeAt(0)
        }
    }

    LaunchedEffect(Unit) {
        try {
            val opened = withContext(Dispatchers.IO) { AdbSessionManager.openInteractiveShellV2() }
            session = opened
            connected = true
            errorMessage = null
            updates.trySend(InteractiveTerminalOutput("已建立持久 ADB Shell 会话（UID 2000）。目录和环境变量会在本次会话中保留。\n"))
        } catch (error: Throwable) {
            connected = false
            errorMessage = error.message ?: "无法建立交互式 Shell 会话"
            updates.trySend(InteractiveTerminalOutput("$errorMessage\n", isStderr = true))
        } finally {
            connecting = false
        }
    }

    LaunchedEffect(session) {
        val active = session ?: return@LaunchedEffect
        val result = runCatching {
            withContext(Dispatchers.IO) {
                active.readLoop { isStderr, text ->
                    updates.trySend(InteractiveTerminalOutput(text, isStderr))
                }
            }
        }
        if (session === active) {
            connected = false
            val exit = result.getOrNull()
            if (result.isSuccess) {
                updates.trySend(InteractiveTerminalOutput("\n[Shell 会话结束，退出码：$exit]\n"))
            } else if (result.exceptionOrNull() !is java.io.IOException) {
                updates.trySend(InteractiveTerminalOutput("\n[Shell 会话异常：${result.exceptionOrNull()?.message}]\n", true))
            }
            AdbSessionManager.releaseInteractiveShellV2(active)
            session = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            session?.let { AdbSessionManager.releaseInteractiveShellV2(it) }
            updates.close()
        }
    }

    LaunchedEffect(output.size) {
        if (output.isNotEmpty()) listState.animateScrollToItem(output.lastIndex)
    }

    fun submitCommand() {
        val value = command
        val active = session
        if (value.isBlank() || active == null || !connected) return
        val updatedHistory = TerminalCommandHistory.add(history.toList(), value)
        history.clear()
        history.addAll(updatedHistory)
        historyPrefs.edit().putString("command_history", TerminalCommandHistory.encode(updatedHistory)).apply()
        output.add(InteractiveTerminalOutput("$ $value\n"))
        command = ""
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { active.sendInput("$value\n") }
            }.onFailure {
                connected = false
                errorMessage = it.message ?: "发送命令失败"
                output.add(InteractiveTerminalOutput("\n[${errorMessage}]\n", true))
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("安卓调试终端", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        when {
                            connected -> "已连接 · ADB Shell UID 2000"
                            connecting -> "正在建立持久 Shell 会话…"
                            else -> "未连接",
                        },
                        color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                BoxHistoryMenu(historyExpanded, { historyExpanded = it }, history, { command = it })
                TextButton(onClick = { output.clear() }) { Text("清空输出") }
            }
            Card(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                if (output.isEmpty()) {
                    Text("连接成功后可输入命令。Shell 会话保持打开，cd 和 export 等状态不会因每条命令结束而丢失。",
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(output, key = { index, _ -> index }) { _, line ->
                            Text(
                                line.text,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = if (line.isStderr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.weight(1f),
                    enabled = connected && !connecting,
                    singleLine = false,
                    maxLines = 3,
                    placeholder = { Text("输入 Shell 命令") },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                Button(onClick = ::submitCommand, enabled = connected && command.isNotBlank()) {
                    Text("发送")
                }
            }
        }
    }
}

@Composable
private fun BoxHistoryMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    history: List<String>,
    onSelect: (String) -> Unit,
) {
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = { onExpandedChange(true) }) {
            Icon(Icons.Rounded.History, contentDescription = "历史命令")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            if (history.isEmpty()) {
                DropdownMenuItem(text = { Text("暂无历史命令") }, onClick = { onExpandedChange(false) }, enabled = false)
            } else {
                history.asReversed().take(30).forEach { entry ->
                    DropdownMenuItem(
                        text = { Text(entry, maxLines = 1) },
                        onClick = { onSelect(entry); onExpandedChange(false) },
                    )
                }
            }
        }
    }
}
