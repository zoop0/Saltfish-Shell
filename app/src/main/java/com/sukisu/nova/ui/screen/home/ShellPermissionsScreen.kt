package com.sukisu.nova.ui.screen.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.core.content.ContextCompat
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import com.sukisu.nova.R
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.adb.ShellRequestStore
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.component.AppIconImage
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.util.rememberShellActivationActive
import com.sukisu.nova.ui.util.SpecialAccessCard
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShellPermissionsPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainPagerState = LocalMainPagerState.current
    val shellActive = rememberShellActivationActive()

    var apps by remember { mutableStateOf<List<ShellPermissionManager.AppItem>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(false) }
    var appsError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var sortAscending by remember { mutableStateOf(true) }
    var showSystemApps by remember { mutableStateOf(false) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<ShellPermissionManager.AppItem?>(null) }

    var selectedApp by remember { mutableStateOf<ShellPermissionManager.AppItem?>(null) }
    var permissions by remember { mutableStateOf<List<ShellPermissionManager.PermissionState>>(emptyList()) }
    var permissionsLoading by remember { mutableStateOf(false) }
    var permissionsError by remember { mutableStateOf<String?>(null) }
    var permissionSourceFromDump by remember { mutableStateOf(true) }
    var actionPermission by remember { mutableStateOf<String?>(null) }
    var dialogMessage by remember { mutableStateOf<String?>(null) }
    var authorizedCount by remember { mutableIntStateOf(ShellPermissionManager.authorizedPackageCount(context)) }
    val pendingRequests by ShellRequestStore.pendingFlow(context).collectAsState()
    var pendingItems by remember { mutableStateOf<List<ShellPermissionManager.AppItem>>(emptyList()) }

    fun refreshAuthorizedCount() {
        authorizedCount = ShellPermissionManager.authorizedPackageCount(context)
    }

    // Serialize and coalesce scans: ON_RESUME / package broadcasts used to cancel the
    // running scan via a key change and start over, so the page could stay on "正在筛查…"
    // indefinitely and a false keepalive timeout could empty the list. Now the current
    // scan always finishes, keeps the previous rows on screen, and a refresh requested
    // during the scan triggers exactly one follow-up pass.
    LaunchedEffect(shellActive, isCurrentPage, showSystemApps) {
        refreshAuthorizedCount()
        if (!shellActive) {
            apps = emptyList()
            loadingApps = false
            return@LaunchedEffect
        }
        if (!isCurrentPage) return@LaunchedEffect
        while (true) {
            val scanToken = refreshToken
            loadingApps = true
            appsError = null
            val result = runCatching {
                ShellPermissionManager.listApps(context, includeSystem = showSystemApps)
            }
            result.onSuccess {
                apps = it
                appsError = null
            }
            result.onFailure {
                appsError = it.message ?: "读取应用列表失败"
            }
            refreshAuthorizedCount()
            loadingApps = false
            // Wait for the next explicit refresh request (resume, package change, retry,
            // toggling system apps restarts the effect). Requests that arrived mid-scan
            // are already reflected by refreshToken, so loop once more after a short
            // debounce instead of losing them.
            if (refreshToken == scanToken) {
                snapshotFlow { refreshToken }.first { it != scanToken }
            }
            delay(200)
        }
    }

    LaunchedEffect(pendingRequests, shellActive, isCurrentPage) {
        if (!shellActive || !isCurrentPage) {
            pendingItems = emptyList()
            return@LaunchedEffect
        }
        pendingItems = runCatching { ShellPermissionManager.pendingRequestItems(context) }
            .getOrDefault(emptyList())
    }

    var hasResumedOnce by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshAuthorizedCount()
        if (hasResumedOnce && isCurrentPage && shellActive) refreshToken++
        hasResumedOnce = true
    }

    // Install / update / uninstall automatically re-runs the scan (cache is
    // keyed by packageName + versionCode, so unchanged packages stay cached).
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: Intent?) {
                val changedPackage = intent?.data?.schemeSpecificPart.orEmpty()
                if (changedPackage == context.packageName) return
                if (shellActive && isCurrentPage) refreshToken++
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

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("从 Shell 授权列表移除？") },
            text = {
                Text("仅移除“${target.label}”的筛查/历史记录，不会卸载应用。之后仍可在右上角“添加”里手动搜索并重新加入。")
            },
            confirmButton = {
                TextButton(onClick = {
                    ShellPermissionManager.removeCandidate(context, target.packageName)
                    if (selectedApp?.packageName == target.packageName) selectedApp = null
                    removeTarget = null
                    refreshToken++
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("取消") }
            },
        )
    }

    if (showAddDialog) {
        ManualAddCandidateDialog(
            context = context,
            onDismiss = { showAddDialog = false },
            onAdded = { packageName ->
                val error = ShellPermissionManager.addManualCandidate(context, packageName)
                if (error == null) {
                    showAddDialog = false
                    refreshToken++
                }
                error
            },
        )
    }

    fun loadPermissionDetails(app: ShellPermissionManager.AppItem, keepMessage: Boolean = false) {
        scope.launch {
            permissionsLoading = true
            permissionsError = null
            if (!keepMessage) dialogMessage = null
            val load = runCatching {
                ShellPermissionManager.loadPermissionStatesDetailed(context, app.packageName)
            }.getOrElse { error ->
                ShellPermissionManager.PermissionLoad(
                    states = emptyList(),
                    error = error.message ?: "读取授权信息失败",
                )
            }
            permissions = load.states
            permissionsError = load.error
            permissionSourceFromDump = load.fromDump
            permissionsLoading = false
        }
    }

    fun openApp(app: ShellPermissionManager.AppItem) {
        selectedApp = app
        permissions = emptyList()
        permissionsError = null
        dialogMessage = null
        loadPermissionDetails(app)
    }

    fun allowPending(app: ShellPermissionManager.AppItem) {
        ShellPermissionManager.approveRequest(context, app.packageName)
        refreshAuthorizedCount()
        refreshToken++
        val approved = app.copy(reasons = (app.reasons + "已允许 Shell").distinct())
        selectedApp = approved
        permissions = emptyList()
        permissionsError = null
        dialogMessage = null
        loadPermissionDetails(approved)
    }

    fun denyPending(app: ShellPermissionManager.AppItem) {
        ShellPermissionManager.denyRequest(context, app.packageName)
        refreshToken++
    }

    val filteredApps = remember(apps, query, sortAscending) {
        val keyword = query.trim().lowercase(Locale.ROOT)
        val matched = if (keyword.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.label.lowercase(Locale.ROOT).contains(keyword) ||
                    it.packageName.lowercase(Locale.ROOT).contains(keyword)
            }
        }
        if (sortAscending) matched else matched.reversed()
    }
    val grouped = remember(filteredApps, sortAscending) {
        val map = filteredApps.groupBy { it.sortLetter }
        val letters = if (sortAscending) map.keys.sorted() else map.keys.sortedDescending()
        letters.map { it to map.getValue(it) }
    }
    val headerIndex = remember(grouped, appsError) {
        var index = if (appsError != null) 2 else 1 // item 0 is the status card, plus optional error row
        buildMap {
            grouped.forEach { (letter, list) ->
                put(letter, index)
                index += 1 + list.size
            }
        }
    }
    val availableLetters = remember(grouped) { grouped.map { it.first }.toSet() }
    val alphabetLetters = remember { ('A'..'Z').map(Char::toString) + "#" }
    val listState = rememberLazyListState()
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    var activeLetter by remember { mutableStateOf<String?>(null) }

    fun jumpToLetter(letter: String) {
        activeLetter = letter
        val index = headerIndex[letter] ?: return
        scrollJob?.cancel()
        scrollJob = scope.launch {
            listState.scrollToItem(index)
        }
    }

    selectedApp?.let { app ->
        PermissionDetailDialog(
            app = app,
            permissions = permissions,
            loading = permissionsLoading,
            error = permissionsError,
            fromDump = permissionSourceFromDump,
            actionPermission = actionPermission,
            message = dialogMessage,
            onDismiss = {
                if (actionPermission == null) {
                    selectedApp = null
                    dialogMessage = null
                }
            },
            onRetry = { loadPermissionDetails(app) },
            onTogglePermission = { state, grant ->
                actionPermission = state.permission
                dialogMessage = null
                scope.launch {
                    val result = ShellPermissionManager.setPermission(
                        context,
                        app.packageName,
                        state.permission,
                        grant,
                    )
                    dialogMessage = result.fold(
                        onSuccess = {
                            if (grant) "已真实授予 ${state.label}" else "已撤销 ${state.label}"
                        },
                        onFailure = { error ->
                            val msg = error.message.orEmpty()
                            if (state.permission == "android.permission.MANAGE_EXTERNAL_STORAGE" &&
                                (msg.contains("无法读取") || msg.contains("未生效"))
                            ) {
                                "所有文件访问需在系统设置中手动开启：设置 → 应用 → 特殊应用权限 → 所有文件访问"
                            } else {
                                "${if (grant) "获取" else "撤销"}失败：$msg"
                            }
                        },
                    )
                    val load = ShellPermissionManager.loadPermissionStatesDetailed(context, app.packageName)
                    permissions = load.states
                    permissionsError = load.error
                    permissionSourceFromDump = load.fromDump
                    val grantedNow = load.states.count { it.granted }
                    apps = apps.map {
                        if (it.packageName == app.packageName) {
                            it.copy(grantedPermissionCount = grantedNow)
                        } else {
                            it
                        }
                    }
                    refreshAuthorizedCount()
                    actionPermission = null
                }
            },
        )
    }

    if (!shellActive) {
        // The bottom tab itself is disabled while inactive; this is the unlocked-by-swipe
        // fallback and deliberately contains no clickable permission controls.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp),
        ) {
            Text(
                text = stringResource(R.string.home_shell_permissions),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                ThemeCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(34.dp),
                        )
                        Text(
                            text = stringResource(R.string.home_shell_not_activated),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Shell 未激活时不能打开 Shell 权限。请先在主页完成无线调试启动与激活。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Pinned header: actions -> title -> search, in exactly that order.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                HeaderAction(
                    label = "日志",
                    icon = Icons.Rounded.Description,
                    onClick = { mainPagerState.animateToPage(2) },
                )
                HeaderAction(
                    label = "顺序",
                    icon = if (sortAscending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    onClick = { sortAscending = !sortAscending },
                )
                HeaderAction(
                    label = "系统应用",
                    icon = if (showSystemApps) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    active = showSystemApps,
                    onClick = {
                        showSystemApps = !showSystemApps
                        activeLetter = null
                    },
                )
                HeaderAction(
                    label = "添加",
                    icon = Icons.Rounded.Add,
                    onClick = { showAddDialog = true },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.home_shell_permissions),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (loadingApps) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        Text(
                            text = if (apps.isEmpty()) "正在筛查…" else "正在刷新…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = "${filteredApps.size} 个应用",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ShellPermissionSearchBar(
                query = query,
                onQueryChange = {
                    query = it
                    activeLetter = null
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 6.dp),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(end = 26.dp),
                state = listState,
                contentPadding = PaddingValues(bottom = bottomInnerPadding + 24.dp),
            ) {
                item(key = "shell_status_card") {
                    ShellPermissionStatusCard(
                        active = shellActive,
                        authorizedApps = authorizedCount,
                        totalApps = apps.size,
                        modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
                    )
                }
                if (pendingItems.isNotEmpty()) {
                    item(key = "pending_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Shell 权限申请",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${pendingItems.size} 个应用等待处理",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    items(pendingItems, key = { "pending_${it.packageName}" }) { app ->
                        PendingShellRequestRow(
                            app = app,
                            onAllow = { allowPending(app) },
                            onDeny = { denyPending(app) },
                        )
                    }
                }
                item(key = "special_access_card") {
                    SpecialAccessCard(
                        modifier = Modifier.padding(horizontal = 20.dp).padding(top = 2.dp, bottom = 8.dp),
                    )
                }

                if (appsError != null) {
                    item(key = "error") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "读取失败：$appsError",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedButton(onClick = { refreshToken++ }, enabled = shellActive) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(" 重试")
                            }
                        }
                    }
                }

                if (loadingApps && apps.isEmpty()) {
                    item(key = "loading") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 42.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("正在读取已申请 / 已管理的应用…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else if (filteredApps.isEmpty() && !loadingApps && appsError == null) {
                    item(key = "empty") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (query.isBlank()) "还没有应用主动申请或加入 Shell 管理" else "没有匹配“$query”的应用",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (query.isBlank()) {
                                    "不会主动扫描全部应用。需要 Shell 的应用主动发起申请后会显示在页面顶部；也可以点右上角“添加”，校验包名与清单声明后加入管理。"
                                } else {
                                    "试试应用名或包名中的其他关键词，或点“添加”手动搜索包名。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    grouped.forEach { (letter, letterApps) ->
                        item(key = "letter_$letter") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainer))
                                    .padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    text = letter,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        items(
                            items = letterApps,
                            key = { it.packageName },
                            contentType = { "app_row" },
                        ) { app ->
                            ShellPermissionAppRow(
                                app = app,
                                onClick = { openApp(app) },
                                onLongClick = { removeTarget = app },
                            )
                        }
                    }
                }
            }

            if (filteredApps.isNotEmpty()) {
                AlphabetIndexBar(
                    letters = alphabetLetters,
                    available = availableLetters,
                    activeLetter = activeLetter,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(top = 8.dp, bottom = bottomInnerPadding, end = 2.dp),
                    onSelect = { jumpToLetter(it) },
                )
            }
        }
    }
}

@Composable
private fun HeaderAction(
    label: String,
    icon: ImageVector,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val container = if (active) {
        backgroundAwareColor(MaterialTheme.colorScheme.primaryContainer)
    } else {
        Color.Transparent
    }
    val content = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        active -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(15.dp))
        Text(label, color = content, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ShellPermissionSearchBar(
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
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(28.dp),
                ) {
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

@Composable
private fun ShellPermissionStatusCard(
    active: Boolean,
    authorizedApps: Int,
    totalApps: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tint = if (active) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentTint = if (active) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    ThemeCard(
        modifier = modifier.fillMaxWidth(),
        tint = tint,
        contentTint = contentTint,
        shapeRadius = 20.dp,
        elevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = backgroundAwareColor(
                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Icon(
                    imageVector = if (active) Icons.Rounded.CheckCircle else Icons.Rounded.Security,
                    contentDescription = null,
                    tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(9.dp).size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (active) "Shell 权限已激活" else "Shell 未激活",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentTint,
                )
                Text(
                    text = if (active) {
                        "${ShellActivation.uidLabel(context)} · 已授权 $authorizedApps 个应用 · 已管理 $totalApps 个应用"
                    } else {
                        "请先完成无线调试启动与激活"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = contentTint.copy(alpha = 0.78f),
                )
            }
        }
    }
}

@Composable
private fun PendingShellRequestRow(
    app: ShellPermissionManager.AppItem,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    val context = LocalContext.current
    val appInfo = remember(app.packageName) {
        runCatching { context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = backgroundAwareColor(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (appInfo != null) {
                    AppIconImage(
                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)),
                        applicationInfo = appInfo,
                        label = app.label,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(app.label.take(1).uppercase(Locale.ROOT), fontWeight = FontWeight.Bold)
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.bodyLarge,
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
                    Text(
                        text = "主动申请 Shell 权限 · 已检查包名：${app.reasons.joinToString(" / ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDeny) { Text("拒绝") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onAllow) { Text("允许并管理") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShellPermissionAppRow(
    app: ShellPermissionManager.AppItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val appInfo = remember(app.packageName) {
        runCatching { context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
    }
    val grantedColor = if (app.grantedPermissionCount > 0) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 20.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (appInfo != null) {
            AppIconImage(
                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)),
                applicationInfo = appInfo,
                label = app.label,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = app.label.take(1).uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (app.isSystem) {
                    Text(
                        text = "系统",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val reasonText = app.reasons.joinToString(" / ").ifBlank { "Shell 目标" }
            Text(
                text = if (app.requiredPermissionCount > 0) {
                    "需 ${app.requiredPermissionCount} 项运行时权限 · 已授 ${app.grantedPermissionCount} 项 · 命中：$reasonText"
                } else {
                    "命中：$reasonText"
                },
                style = MaterialTheme.typography.labelSmall,
                color = grantedColor,
                fontWeight = if (app.grantedPermissionCount > 0) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun AlphabetIndexBar(
    letters: List<String>,
    available: Set<String>,
    activeLetter: String?,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit,
) {
    var barHeight by remember { mutableIntStateOf(1) }
    Box(
        modifier = modifier
            .width(24.dp)
            .onSizeChanged { barHeight = it.height.coerceAtLeast(1) }
            .pointerInput(letters, available) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun pick(y: Float) {
                        val index = ((y / barHeight) * letters.size).toInt().coerceIn(0, letters.lastIndex)
                        val letter = letters[index]
                        if (letter in available) onSelect(letter)
                    }
                    pick(down.position.y)
                    down.consume()
                    drag(down.id) { change ->
                        pick(change.position.y)
                        change.consume()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            letters.forEach { letter ->
                val isAvailable = letter in available
                val isActive = letter == activeLetter
                Box(
                    modifier = Modifier
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(
                            if (isActive) MaterialTheme.colorScheme.primary else Color.Transparent,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = letter,
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        fontWeight = if (isActive || isAvailable) FontWeight.Bold else FontWeight.Normal,
                        color = if (isActive) {
                            MaterialTheme.colorScheme.onPrimary
                        } else if (isAvailable) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualAddCandidateDialog(
    context: android.content.Context,
    onDismiss: () -> Unit,
    onAdded: (String) -> String?,
) {
    var allApps by remember { mutableStateOf<List<ShellPermissionManager.InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        loading = true
        allApps = runCatching { ShellPermissionManager.listAllInstalledApps(context) }.getOrDefault(emptyList())
        loading = false
    }
    val keyword = query.trim().lowercase(Locale.ROOT)
    val filtered = remember(allApps, keyword) {
        if (keyword.isEmpty()) allApps.take(80) else allApps.filter {
            it.label.lowercase(Locale.ROOT).contains(keyword) || it.packageName.lowercase(Locale.ROOT).contains(keyword)
        }.take(120)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动添加授权应用") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "不会主动扫描全部应用。搜索并选择需要 Shell 的应用，系统会校验其包名与清单中的 Shizuku / Shell 声明后加入管理列表。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; error = null },
                    singleLine = true,
                    label = { Text("搜索应用名或包名") },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("正在读取已安装应用…", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        val message = onAdded(app.packageName)
                                        error = message
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val appInfo = remember(app.packageName) {
                                    runCatching { context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
                                }
                                if (appInfo != null) {
                                    AppIconImage(
                                        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)),
                                        applicationInfo = appInfo,
                                        label = app.label,
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (app.isSystem) {
                                    Text("系统", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        if (filtered.isEmpty()) {
                            item {
                                Text("没有匹配的应用，请尝试其他包名关键词。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun PermissionDetailDialog(
    app: ShellPermissionManager.AppItem,
    permissions: List<ShellPermissionManager.PermissionState>,
    loading: Boolean,
    error: String?,
    fromDump: Boolean,
    actionPermission: String?,
    message: String?,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onTogglePermission: (ShellPermissionManager.PermissionState, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val appInfo = remember(app.packageName) {
        runCatching { context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
    }
    val grantedCount = permissions.count { it.granted }
    Dialog(onDismissRequest = { if (actionPermission == null) onDismiss() }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .heightIn(max = 660.dp),
            shape = RoundedCornerShape(26.dp),
            color = backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh),
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (appInfo != null) {
                        AppIconImage(
                            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)),
                            applicationInfo = appInfo,
                            label = app.label,
                        )
                    }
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
                        Text(
                            text = if (permissions.isEmpty()) {
                                "运行时权限"
                            } else {
                                "共 ${permissions.size} 项 · 已授 $grantedCount 项" +
                                    if (fromDump) "" else " · 系统回退读取"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (app.reasons.isNotEmpty()) {
                            Text(
                                text = "命中：${app.reasons.joinToString(" / ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, enabled = actionPermission == null) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭")
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 120.dp, max = 430.dp),
                ) {
                    when {
                        loading -> Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("正在读取真实授权状态…", style = MaterialTheme.typography.bodySmall)
                        }

                        error != null && permissions.isEmpty() -> Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(onClick = onRetry, enabled = actionPermission == null) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(" 重新读取")
                            }
                        }

                        permissions.isEmpty() -> Text(
                            text = "该应用未声明可由 Shell 管理的运行时权限或特殊访问权限；可在列表中保留其 Shell 管理记录。",
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        else -> LazyColumn(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 8.dp),
                        ) {
                            items(permissions, key = { it.permission }) { state ->
                                PermissionStateRow(
                                    state = state,
                                    busy = actionPermission != null,
                                    acting = actionPermission == state.permission,
                                    onToggle = { onTogglePermission(state, !state.granted) },
                                )
                            }
                        }
                    }
                }

                if (permissions.isNotEmpty() && error != null) {
                    Text(
                        text = error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                message?.let {
                    Text(
                        text = it,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss, enabled = actionPermission == null) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStateRow(
    state: ShellPermissionManager.PermissionState,
    busy: Boolean,
    acting: Boolean,
    onToggle: () -> Unit,
) {
    val container = if (state.granted) {
        backgroundAwareColor(MaterialTheme.colorScheme.primaryContainer)
    } else {
        backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHighest)
    }
    val contentColor = if (state.granted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = container,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (state.special) "${state.label} · 特殊访问权限" else state.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    text = state.permission,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (state.granted) "● 已授予" else "○ 未授予",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (state.granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            if (state.granted) {
                OutlinedButton(
                    onClick = onToggle,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(if (acting) "处理中…" else "撤销", fontSize = 12.sp)
                }
            } else {
                Button(
                    onClick = onToggle,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(if (acting) "处理中…" else "获取权限", fontSize = 12.sp)
                }
            }
        }
    }
}