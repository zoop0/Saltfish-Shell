package com.sukisu.nova.ui.screen.home

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.ShellMonitor
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.adb.ShellUptimeMath
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.util.rememberShellActivationActive
import kotlinx.coroutines.delay

@Composable
fun StatusPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val shellActive = rememberShellActivationActive()
    var connected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    val monitorEntries by ShellMonitor.entries.collectAsState()
    val monitorRunning by ShellMonitor.running.collectAsState()
    var nowElapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var authorizedCount by remember { mutableIntStateOf(ShellPermissionManager.authorizedPackageCount(context)) }

    fun refreshOnce() {
        connected = AdbSessionManager.isConnected()
        authorizedCount = ShellPermissionManager.authorizedPackageCount(context)
        nowElapsed = SystemClock.elapsedRealtime()
    }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) refreshOnce()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshOnce() }
    // 监控终端只在当前页真正可见时轮询 logcat，离开页面立即停止，避免后台占用 ADB 连接。
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            ShellMonitor.stop()
            return@LaunchedEffect
        }
        while (true) {
            nowElapsed = SystemClock.elapsedRealtime()
            val isConnected = AdbSessionManager.isConnected()
            if (isConnected != connected) connected = isConnected
            if (isConnected) ShellMonitor.start(context) else ShellMonitor.stop()
            delay(1_000L)
        }
    }
    DisposableEffect(Unit) {
        onDispose { ShellMonitor.stop() }
    }

    val prefs = remember { context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE) }
    val currentBoot = remember {
        runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
    }
    val uptime = ShellUptimeMath.resolve(
        accumulated = prefs.getLong("uptime_accumulated_ms", 0L),
        started = if (shellActive || connected) prefs.getLong("activated_elapsed_realtime", 0L) else 0L,
        storedBoot = prefs.getInt("activation_boot_count", -1),
        currentBoot = currentBoot,
        now = nowElapsed,
    )
    val runtimeText = formatRuntime(uptime.elapsedMs)
    val wirelessPort = remember {
        context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE)
            .getInt("found_port", -1)
            .takeIf { it > 0 }
    }
    val deviceLabel = buildString {
        val maker = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        if (maker.isNotEmpty() && !model.startsWith(maker, ignoreCase = true)) append(maker).append(' ')
        append(model.ifBlank { "未知设备" })
    }
    val osLabel = systemLabel()
    val activeSession = connected && shellActive

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp,
                bottom = bottomInnerPadding + 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Pinned page title; the whole terminal box scrolls internally instead.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = backgroundAwareColor(MaterialTheme.colorScheme.primaryContainer),
            ) {
                Icon(
                    Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(9.dp).size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "监控终端",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Shell 检测 · 权限操作 · 实时日志",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        backgroundAwareColor(
                            if (activeSession) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (activeSession) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        ),
                )
                Text(
                    text = if (activeSession) "已连接" else "未连接",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (activeSession) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }

        // Large terminal box: live detection panel + log stream, theme opacity/background aware.
        ThemeCard(
            modifier = Modifier.fillMaxWidth().weight(1f),
            tint = MaterialTheme.colorScheme.surfaceContainerHigh,
            shapeRadius = 24.dp,
            elevation = 5.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = backgroundAwareColor(
                            if (activeSession) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Icon(
                            imageVector = if (activeSession) Icons.Rounded.CheckCircle else Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = if (activeSession) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp).size(18.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = if (activeSession) "Shell 会话运行中" else "Shell 未启动",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (activeSession) {
                                "${ShellActivation.backendLabel(context)} · " + if (monitorRunning) "持续监测中" else "正在启动监测"
                            } else {
                                "等待无线调试配对与激活"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { refreshOnce() }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "刷新检测",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DetectionTile(
                        label = "调试连接",
                        value = if (connected) "已连接" else "未连接",
                        modifier = Modifier.weight(1f),
                    )
                    DetectionTile(
                        label = "Shell 身份",
                        value = if (activeSession) ShellActivation.uidLabel(context) else "—",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DetectionTile(
                        label = "运行时间",
                        value = runtimeText,
                        modifier = Modifier.weight(1f),
                    )
                    DetectionTile(
                        label = "已授权应用",
                        value = if (activeSession) "$authorizedCount 个" else "—",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DetectionTile(
                        label = "设备型号",
                        value = deviceLabel,
                        modifier = Modifier.weight(1f),
                    )
                    DetectionTile(
                        label = "系统版本",
                        value = if (wirelessPort != null) "$osLabel · 端口 $wirelessPort" else osLabel,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (!activeSession) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "连接后可实时检测会话、权限请求与命令执行。",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { navigator.push(Route.Activation) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("前往激活", fontSize = 12.sp)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "实时日志",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${monitorEntries.size} 条",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { ShellMonitor.clear() },
                        enabled = monitorEntries.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text(" 清空", fontSize = 12.sp)
                    }
                }

                if (monitorEntries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "暂无监控记录",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "格式：[时间] 项目类型 执行了什么操作",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    val logState = rememberLazyListState()
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        state = logState,
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        contentPadding = PaddingValues(bottom = 4.dp),
                    ) {
                        items(monitorEntries, key = { it.id }) { entry ->
                            MonitorLogRow(entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetectionTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MonitorLogRow(entry: ShellMonitor.Entry) {
    val typeLabel = when (entry.kind.uppercase()) {
        "PERM" -> "权限"
        "SESSION" -> "会话"
        "TERMINAL" -> "终端"
        "CMD" -> "命令"
        "INFO" -> "操作"
        else -> entry.kind.ifBlank { "操作" }
    }
    val detail = buildString {
        append(entry.message)
        val pkg = entry.packageName
        if (!pkg.isNullOrBlank() && !entry.message.contains(pkg)) {
            append(" · ")
            append(pkg)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "[${ShellMonitor.formatTime(entry.timestamp)}]",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 16.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = typeLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(28.dp),
        )
        Text(
            text = detail,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
        )
    }
}

private fun formatRuntime(elapsedMs: Long): String {
    if (elapsedMs <= 0L) return "—"
    val seconds = elapsedMs.coerceAtLeast(0L) / 1000L
    val days = seconds / 86400L
    val hours = (seconds % 86400L) / 3600L
    val minutes = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return if (days > 0) {
        String.format("%d天%02d:%02d", days, hours, minutes)
    } else {
        String.format("%02d:%02d:%02d", hours, minutes, secs)
    }
}

private fun systemLabel(): String {
    val props = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java, String::class.java)
        val emui = get.invoke(null, "ro.build.version.emui", "") as? String
        val harmony = get.invoke(null, "hw_sc.build.platform.version", "") as? String
        "$emui $harmony"
    }.getOrDefault("")
    val vendor = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.DISPLAY}".uppercase()
    return when {
        props.contains("Harmony", ignoreCase = true) || vendor.contains("HARMONY") ->
            "HarmonyOS (Android ${Build.VERSION.RELEASE})"
        props.contains("EMUI", ignoreCase = true) || vendor.contains("EMUI") ->
            "EMUI (Android ${Build.VERSION.RELEASE})"
        else -> "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    }
}