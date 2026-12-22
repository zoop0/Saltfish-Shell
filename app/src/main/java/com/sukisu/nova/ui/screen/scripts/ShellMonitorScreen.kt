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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellMonitorEvent
import com.sukisu.nova.adb.ShellMonitorEventBus
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShellMonitorScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val events = remember { mutableStateListOf<ShellMonitorEvent>() }
    val listState = rememberLazyListState()
    var paused by remember { mutableStateOf(false) }
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }

    LaunchedEffect(Unit) {
        while (true) {
            shellConnected = AdbSessionManager.isConnected()
            delay(1_000)
        }
    }

    LaunchedEffect(Unit) {
        ShellMonitorEventBus.events.collect { event ->
            if (!paused) {
                events.add(event)
                if (events.size > 600) events.removeAt(0)
            }
        }
    }
    LaunchedEffect(events.size, paused) {
        if (!paused && events.isNotEmpty()) listState.animateScrollToItem(events.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Shell监听日志") },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (shellConnected) "ADB Shell · UID 2000 · 已连接" else "ADB Shell · 未连接",
                        color = if (shellConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("这里只接收连接状态、指令执行和 Shell 输出日志，不提供命令输入。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { paused = !paused }) { Text(if (paused) "继续接收" else "暂停") }
                TextButton(onClick = { events.clear() }) { Text("清空") }
            }
            if (events.isEmpty()) {
                Text("暂无监控日志", modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(events, key = { index, event -> "${event.timestamp}-${index}" }) { _, event ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val time = remember(event.timestamp) {
                                SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(event.timestamp))
                            }
                            Text(
                                "$time  [${event.channel}]",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                event.message,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = if (event.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}
