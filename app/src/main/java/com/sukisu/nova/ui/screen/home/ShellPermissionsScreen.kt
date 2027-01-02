package com.sukisu.nova.ui.screen.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.ShellAppCategory
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.adb.ShellRequestStore
import com.sukisu.nova.adb.StellarCompatService
import com.sukisu.nova.adb.StellarManagerBridge
import com.sukisu.nova.ui.component.AppIconImage
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.util.rememberShellActivationActive
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「授权应用」页 —— 对齐 Stellar 的交互：
 * - 自动枚举已安装应用，按 Stellar 应用 / Shizuku 兼容应用分组；
 * - 每行只显示真实授权状态：询问 / 允许 / 拒绝；
 * - 点击展开一个授权项，用 询问 / 允许 / 拒绝 三态切换；
 * - 不再要求用户为别的应用额外授予运行时权限（那些权限既不需要，也常常无法授予）。
 */
@Composable
fun ShellPermissionsPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shellActive = rememberShellActivationActive()

    var apps by remember { mutableStateOf<List<ShellPermissionManager.AppItem>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(false) }
    var appsError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var showSystemApps by remember { mutableStateOf(false) }
    var sortAscending by remember { mutableStateOf(true) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var expandedPackage by remember { mutableStateOf<String?>(null) }
    var changedPackage by remember { mutableStateOf<String?>(null) }

    val pendingRequests by ShellRequestStore.pendingFlow(context).collectAsState()
    LaunchedEffect(pendingRequests) { refreshToken++ }

    fun refresh() {
        refreshToken++
    }

    LaunchedEffect(shellActive, isCurrentPage, showSystemApps) {
        if (!shellActive) {
            apps = emptyList()
            loadingApps = false
            return@LaunchedEffect
        }
        if (!isCurrentPage) return@LaunchedEffect
        while (true) {
            val token = refreshToken
            loadingApps = true
            appsError = null
            runCatching { ShellPermissionManager.listApps(context, includeSystem = showSystemApps) }
                .onSuccess { apps = it }
                .onFailure { appsError = it.message ?: "读取应用列表失败" }
            loadingApps = false
            if (refreshToken == token) {
                snapshotFlow { refreshToken }.first { it != token }
            }
            delay(150)
        }
    }

    LaunchedEffect(shellActive, isCurrentPage) {
        if (shellActive && isCurrentPage) {
            withContext(Dispatchers.IO) { StellarCompatService.ensureRunning(context) }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (isCurrentPage && shellActive) refresh()
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val changed = intent?.data?.schemeSpecificPart.orEmpty()
                if (changed == context.packageName) return
                if (shellActive && isCurrentPage) refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    if (!shellActive) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp),
        ) {
            Text(
                text = "授权应用",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Shell 未激活。请先在主页完成无线调试 / Root / Shizuku 激活。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val filtered = remember(apps, query) {
        val keyword = query.trim().lowercase(Locale.ROOT)
        if (keyword.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.label.lowercase(Locale.ROOT).contains(keyword) ||
                    it.packageName.lowercase(Locale.ROOT).contains(keyword)
            }
        }
    }
    fun sortGroup(list: List<ShellPermissionManager.AppItem>): List<ShellPermissionManager.AppItem> {
        val sorted = list.sortedWith(
            compareBy(
                { when (it.decision) { 1 -> 0; 2 -> 2; else -> 1 } },
                { it.label.lowercase(Locale.ROOT) },
                { it.packageName },
            ),
        )
        return if (sortAscending) sorted else sorted.reversed()
    }
    val stellarApps = remember(filtered, sortAscending) {
        sortGroup(filtered.filter { it.category == ShellAppCategory.STELLAR })
    }
    val shizukuApps = remember(filtered, sortAscending) {
        sortGroup(filtered.filter { it.category == ShellAppCategory.SHIZUKU })
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "授权应用",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${ShellActivation.uidLabel(context)} · 已允许 ${apps.count { it.decision == 1 }} 个 · 自动检测到 ${apps.size} 个",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (loadingApps) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) {
                    Icon(
                        imageVector = if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = if (searchOpen) "关闭搜索" else "搜索",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                IconButton(onClick = { sortAscending = !sortAscending }) {
                    Icon(
                        imageVector = Icons.Rounded.Sort,
                        contentDescription = "排序",
                        tint = if (sortAscending) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = { showSystemApps = !showSystemApps }) {
                    Icon(
                        imageVector = if (showSystemApps) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        contentDescription = if (showSystemApps) "隐藏系统应用" else "包含系统应用",
                        tint = if (showSystemApps) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (searchOpen || query.isNotEmpty()) {
                AppSearchBar(query = query, onQueryChange = { query = it })
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = rememberLazyListState(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = bottomInnerPadding + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (appsError != null) {
                item(key = "error") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "读取失败：$appsError",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = ::refresh) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "重试")
                        }
                    }
                }
            }
            if (loadingApps && apps.isEmpty()) {
                item(key = "loading") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在自动检测需要 Shell 权限的应用…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else if (filtered.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 54.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (query.isBlank()) "未检测到需要 Shell 权限的应用" else "没有匹配“$query”的应用",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (query.isBlank()) {
                                "会自动筛选声明 Shizuku / Stellar 兼容的应用，安装新应用后也会自动刷新，无需手动添加。"
                            } else {
                                "试试其他应用名或包名。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                if (stellarApps.isNotEmpty()) {
                    item(key = "stellar_header") {
                        SectionHeader("Stellar 应用", isStellar = true)
                    }
                    items(stellarApps, key = { "stellar_${it.packageName}" }) { app ->
                        AuthorizedAppCard(
                            app = app,
                            expanded = expandedPackage == app.packageName,
                            busy = changedPackage == app.packageName,
                            onToggleExpand = {
                                expandedPackage = if (expandedPackage == app.packageName) null else app.packageName
                            },
                            onDecision = { decision ->
                                scope.launch {
                                    changedPackage = app.packageName
                                    applyLiveDecision(context, app, decision)
                                    // 本地立即更新状态，随后重新扫描确认。
                                    apps = apps.map {
                                        if (it.packageName == app.packageName) it.copy(decision = decision) else it
                                    }
                                    changedPackage = null
                                    refresh()
                                }
                            },
                        )
                    }
                }
                if (shizukuApps.isNotEmpty()) {
                    item(key = "shizuku_header") {
                        SectionHeader("Shizuku 兼容应用", isStellar = false)
                    }
                    items(shizukuApps, key = { "shizuku_${it.packageName}" }) { app ->
                        AuthorizedAppCard(
                            app = app,
                            expanded = expandedPackage == app.packageName,
                            busy = changedPackage == app.packageName,
                            onToggleExpand = {
                                expandedPackage = if (expandedPackage == app.packageName) null else app.packageName
                            },
                            onDecision = { decision ->
                                scope.launch {
                                    changedPackage = app.packageName
                                    applyLiveDecision(context, app, decision)
                                    apps = apps.map {
                                        if (it.packageName == app.packageName) it.copy(decision = decision) else it
                                    }
                                    changedPackage = null
                                    refresh()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 授权页的“允许/拒绝/询问”必须实时写入正在运行的 Stellar 服务，
 * 而不是只改 SharedPreferences 后重启服务。Stellar 权限标记 0/1/2，
 * Shizuku 兼容权限对外标记 0/2/4，服务端内部会再转换回 0/1/2。
 */
private suspend fun applyLiveDecision(
    context: Context,
    app: ShellPermissionManager.AppItem,
    decision: Int,
) {
    ShellPermissionManager.setDecision(context, app.packageName, decision)
    val uid = withContext(Dispatchers.IO) {
        runCatching { context.packageManager.getApplicationInfo(app.packageName, 0).uid }.getOrNull()
    } ?: return
    val stellarFlag = when (decision) { 1 -> 1; 2 -> 2; else -> 0 }
    val shizukuFlag = when (decision) { 1 -> 2; 2 -> 4; else -> 0 }
    fun applyOnce(): Boolean {
        // 同时写入 Stellar 与 Shizuku 兼容权限，避免同时声明两类入口的应用只更新一半。
        val a = StellarManagerBridge.updateFlagForUid(uid, "stellar", stellarFlag)
        val b = StellarManagerBridge.updateFlagForUid(uid, "shizuku", shizukuFlag)
        return a || b
    }
    withContext(Dispatchers.IO) {
        var applied = applyOnce()
        if (!applied) {
            // Binder 可能因主应用进程重建/服务重启尚未送达；确保/重启服务后再写一次。
            runCatching { StellarCompatService.syncAndRestart(context) }
            StellarManagerBridge.awaitService(5000L)
            applied = applyOnce()
            if (!applied) {
                // 最后兜底：让服务重新加载已写入 SharedPreferences 的配置。
                runCatching { StellarCompatService.syncAndRestart(context) }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, isStellar: Boolean) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = if (isStellar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 2.dp),
    )
}

@Composable
private fun AuthorizedAppCard(
    app: ShellPermissionManager.AppItem,
    expanded: Boolean,
    busy: Boolean,
    onToggleExpand: () -> Unit,
    onDecision: (Int) -> Unit,
) {
    val context = LocalContext.current
    val appInfo = remember(app.packageName) {
        runCatching { context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
    }
    val statusText = when (app.decision) {
        1 -> "允许"
        2 -> "拒绝"
        else -> "询问"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f))),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (appInfo != null) {
                AppIconImage(
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                    applicationInfo = appInfo,
                    label = app.label,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHighest)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(app.label.take(1).uppercase(Locale.ROOT), fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = when (app.decision) {
                    1 -> MaterialTheme.colorScheme.primary
                    2 -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp).rotate(if (expanded) 90f else 0f),
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (app.category == ShellAppCategory.STELLAR) "Stellar 权限" else "Shizuku 权限",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (app.category == ShellAppCategory.STELLAR) {
                                "允许应用通过 Stellar 接口使用 Saltfish Shell"
                            } else {
                                "允许应用通过 Shizuku 兼容接口使用 Saltfish Shell"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DecisionSelector(
                    decision = app.decision,
                    enabled = !busy,
                    onDecision = onDecision,
                )
                if (app.reasons.isNotEmpty()) {
                    Text(
                        text = "自动识别依据：${app.reasons.joinToString(" / ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DecisionSelector(
    decision: Int,
    enabled: Boolean,
    onDecision: (Int) -> Unit,
) {
    val options = listOf(0 to "询问", 1 to "允许", 2 to "拒绝")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val selected = decision == value
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .clickable(enabled = enabled && !selected) { onDecision(value) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun AppSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                decorationBox = { innerTextField ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                text = "搜索应用名或包名",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "清空搜索",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
