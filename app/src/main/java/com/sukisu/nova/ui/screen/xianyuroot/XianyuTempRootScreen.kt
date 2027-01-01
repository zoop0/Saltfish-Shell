package com.sukisu.nova.ui.screen.xianyuroot

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

private sealed class KsuInstallState {
    data object Idle : KsuInstallState()
    data class Downloading(val progress: Float) : KsuInstallState()
    data class Failed(val message: String) : KsuInstallState()
}

private val AccentBlue = Color(0xFF3B82F6)

private fun managerFor(entry: KsuDeviceEntry?, catalog: KsuCatalogResult): KsuManagerInfo? {
    if (entry == null) return catalog.manager
    return if (entry.isProfile) {
        catalog.loader?.let {
            KsuManagerInfo(
                name = it.name,
                version = it.version,
                versionCode = it.versionCode,
                packageName = it.packageName,
                downloadUrl = it.downloadUrl,
                sha256 = it.sha256,
                sizeBytes = it.sizeBytes,
                note = it.note,
            )
        } ?: catalog.manager
    } else {
        catalog.manager
    }
}

@Composable
fun XianyuTempRootScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val handler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("xianyu_temp_root", Context.MODE_PRIVATE) }
    val bgPath = LocalBackgroundImagePath.current
    val bgPainter = if (bgPath.isNotBlank() && File(bgPath).isFile) {
        rememberAsyncImagePainter(
            ImageRequest.Builder(context).data(File(bgPath)).crossfade(true).build()
        )
    } else null

    var catalog by remember { mutableStateOf(KsuCatalogResult()) }
    var scanResult by remember { mutableStateOf<KsuScanResult?>(null) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    var shellRunning by remember { mutableStateOf(XianyuRootSession.shellRunning()) }
    var importStatus by remember { mutableStateOf(prefs.getString("full_ota_status", "").orEmpty()) }
    var managerState by remember { mutableStateOf<KsuInstallState>(KsuInstallState.Idle) }
    var managerInstalled by remember { mutableStateOf(false) }

    var terminalEntry by remember { mutableStateOf<KsuDeviceEntry?>(null) }
    var terminalMatch by remember { mutableStateOf<KsuMatch?>(null) }
    val terminalLines = remember { mutableStateListOf<String>() }
    var terminalProgress by remember { mutableStateOf(XianyuTerminalProgress()) }
    var terminalRunning by remember { mutableStateOf(false) }
    var terminalDone by remember { mutableStateOf(false) }
    var terminalSuccess by remember { mutableStateOf(false) }

    BackHandler(enabled = terminalEntry == null, onBack = onBack)

    val primaryMatch = scanResult?.primary
    val entry = primaryMatch?.entry
    val device = scanResult?.device ?: XianyuRootSession.currentDevice()
    val hasMatch = entry != null
    val manager = managerFor(entry, catalog)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellRunning = XianyuRootSession.shellRunning()
        managerInstalled = XianyuRootSession.isPackageInstalled(manager?.packageName)
    }

    val fullOtaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val text = "已保存本机全量包信息，正在提取并检测漏洞…\n未检测到可用的 KSU 临时 Root 漏洞，正在适配中，您的机型暂无法使用。"
            importStatus = text
            prefs.edit()
                .putString("full_ota_uri", uri.toString())
                .putString("full_ota_status", text)
                .apply()
        }
    }

    LaunchedEffect(Unit) {
        shellRunning = XianyuRootSession.shellRunning()
        val result = XianyuRootSession.fetchCatalog(context)
        val scan = XianyuRootSession.scanDevice(result.entries)
        catalog = result
        scanResult = scan
        val currentManager = managerFor(scan.primary?.entry, result)
        managerInstalled = XianyuRootSession.isPackageInstalled(currentManager?.packageName)
        managerState = KsuInstallState.Idle
        loading = false
    }

    DisposableEffect(Unit) {
        onDispose { handler.removeCallbacksAndMessages(null) }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0E1526))) {
        bgPainter?.let { painter ->
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.22f))
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("←", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "咸鱼临时 root",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        "只检测当前机型 · 自动匹配并推送一个 KSU 配置",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                    )
                }
            }

            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("shell服务", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
                        Text(
                            if (shellRunning) "运行正常" else "未运行",
                            color = if (shellRunning) Color(0xFF4ADE80) else Color(0xFFFCA5A5),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (shellRunning) Color(0xFF4ADE80) else Color(0xFFF87171))
                    )
                }
                InfoRow("型号", "${Build.MANUFACTURER} ${Build.MODEL}")
                InfoRow("内核版本", "${device.kernelRelease} · ${device.kernelSeries.label}")
                InfoRow("平台", device.soc.ifBlank { "未知" })
                InfoRow("系统版本", Build.DISPLAY.ifBlank { "未知" })
                InfoRow("安卓版本", "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                InfoRow(
                    "服务器状态",
                    when {
                        loading -> "正在连接服务器…"
                        catalog.serverConnected && hasMatch -> "服务器已连接 · 当前可用"
                        catalog.serverConnected -> "服务器已连接 · 当前不可用"
                        hasMatch -> "服务器未连接 · 当前可用（本地清单）"
                        else -> "服务器未连接 · 当前不可用"
                    },
                    valueColor = if (hasMatch) Color(0xFF4ADE80) else Color(0xFFFDE68A),
                )
                if (!loading && !hasMatch) {
                    val detail = scanResult?.blockedHint
                    Text(
                        buildString {
                            if (catalog.serverConnected) {
                                append("您的机型暂未适配，暂无法使用。")
                            } else {
                                append("服务器未连接，暂时无法获取最新适配信息，App 仍可正常使用。")
                            }
                            if (!detail.isNullOrBlank()) {
                                append("\n")
                                append(detail)
                            } else if (scanResult != null) {
                                append("\n已自动扫描 ${scanResult!!.scannedTotal} 条配置，未找到匹配此机型的方案。")
                            }
                        },
                        color = Color.White.copy(alpha = 0.84f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "当前机型匹配结果",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.18f))
                            .clickable { fullOtaPicker.launch(arrayOf("application/zip", "*/*")) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Text("适配上传", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (importStatus.isNotBlank()) {
                    Text(
                        importStatus,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                if (loading) {
                    Text("正在读取服务器 KSU 适配清单并检测当前机型…", color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp)
                } else if (entry == null || primaryMatch == null) {
                    Text(
                        if (catalog.serverConnected) {
                            "未扫描到匹配此机型的 KSU 文件，您的机型暂未适配，暂无法使用。"
                        } else {
                            "服务器未连接，暂未扫描到匹配的 KSU 文件；已启用本地清单缓存。"
                        },
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                } else {
                    Text(
                        entry.name,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        "${entry.version} · ${entry.displaySubtitle}",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Text(
                        "匹配依据：${primaryMatch.matchHint}",
                        color = Color(0xFF93C5FD),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                    if (entry.isProfile) {
                        Text(
                            "当前为 profile 配置，需先安装 Oplus Root 3.04 加载器",
                            color = Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }

                    if (manager != null) {
                        ManagerRow(
                            manager = manager,
                            installed = managerInstalled,
                            state = managerState,
                            onInstall = {
                                if (!manager.isComplete) {
                                    message = "服务器未提供可用的 KSU 面具下载信息"
                                } else {
                                    managerState = KsuInstallState.Downloading(0f)
                                    message = "正在下载 ${manager.name}…"
                                    scope.launch {
                                        val dest = File(context.cacheDir, "KsuManager_${manager.versionCode}.apk")
                                        val result = runCatching {
                                            withContext(Dispatchers.IO) {
                                                downloadVerified(
                                                    url = manager.downloadUrl,
                                                    sha256 = manager.sha256,
                                                    sizeBytes = manager.sizeBytes,
                                                    dest = dest,
                                                ) { progress ->
                                                    handler.post {
                                                        managerState = KsuInstallState.Downloading(progress)
                                                    }
                                                }
                                                launchApkInstaller(context, dest)
                                            }
                                        }
                                        result.onSuccess {
                                            managerState = KsuInstallState.Idle
                                            message = "安装器已打开，安装完成后返回本页会自动刷新状态"
                                        }.onFailure { error ->
                                            managerState = KsuInstallState.Failed(error.message ?: "失败")
                                            message = "KSU 面具下载失败：${error.message ?: "网络或校验失败"}"
                                        }
                                    }
                                }
                            },
                        )
                    } else {
                        Text(
                            "服务器暂未提供 KSU 面具下载信息，可直接点击开始，在终端内下载 KSU 并校验。",
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                    if (managerState is KsuInstallState.Failed) {
                        Text(
                            "下载失败：${(managerState as KsuInstallState.Failed).message}",
                            color = Color(0xFFFCA5A5),
                            fontSize = 12.sp,
                        )
                    }
                    if (manager?.note?.isNotBlank() == true) {
                        Text(manager.note, color = Color.White.copy(alpha = 0.68f), fontSize = 11.sp, lineHeight = 16.sp)
                    }
                }
                if (message.isNotBlank()) {
                    Text(message, color = Color.White.copy(alpha = 0.86f), fontSize = 12.sp, lineHeight = 17.sp)
                }
            }

            Button(
                onClick = {
                    if (entry == null || primaryMatch == null) {
                        message = "您的机型暂未适配，暂无法使用"
                        return@Button
                    }
                    terminalLines.clear()
                    terminalProgress = XianyuTerminalProgress()
                    terminalDone = false
                    terminalSuccess = false
                    terminalRunning = true
                    terminalMatch = primaryMatch
                    terminalEntry = entry
                },
                enabled = !loading && hasMatch,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccentBlue,
                    contentColor = Color.White,
                    disabledContainerColor = Color.White.copy(alpha = 0.18f),
                    disabledContentColor = Color.White.copy(alpha = 0.55f),
                ),
            ) {
                Text("开始临时root", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                "点击后全屏进入终端：先检测终端权限、机型与内核指纹，确认后再在终端内下载匹配的 KSU，校验文件完整性通过后自动执行。安装按钮下载的是 KSU 面具（管理器），不会下载 KSU 文件。",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
        }

        val activeEntry = terminalEntry
        val activeMatch = terminalMatch
        if (activeEntry != null && activeMatch != null) {
            XianyuTerminalOverlay(
                lines = terminalLines,
                progress = terminalProgress,
                running = terminalRunning,
                done = terminalDone,
                success = terminalSuccess,
                onClose = {
                    if (!terminalRunning) {
                        terminalEntry = null
                        terminalMatch = null
                    }
                },
            )
            LaunchedEffect(activeEntry.id, activeMatch.deviceFingerprint) {
                val ok = runXianyuTerminalFlow(
                    context = context,
                    entry = activeEntry,
                    match = activeMatch,
                    serverConnected = catalog.serverConnected,
                    manager = manager,
                    loader = catalog.loader,
                    onLine = { line ->
                        handler.post {
                            terminalLines.add(line)
                            if (terminalLines.size > 600) {
                                repeat(terminalLines.size - 600) { terminalLines.removeAt(0) }
                            }
                        }
                    },
                    onProgress = { p ->
                        handler.post { terminalProgress = p }
                    },
                )
                handler.post {
                    terminalRunning = false
                    terminalDone = true
                    terminalSuccess = ok
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = Color.White) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp, modifier = Modifier.width(78.dp))
        Text(
            value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun GlassCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White.copy(alpha = 0.20f))
            .border(1.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun ManagerRow(
    manager: KsuManagerInfo,
    installed: Boolean,
    state: KsuInstallState,
    onInstall: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.14f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.upstream_ksu_manager),
            contentDescription = "KSU 面具",
            modifier = Modifier.size(42.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                manager.name.ifBlank { "KernelSU 面具" },
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "版本 ${manager.version.ifBlank { "未知" }}",
                color = Color.White.copy(alpha = 0.74f),
                fontSize = 12.sp,
            )
            Text(
                if (installed) "已安装 · 用于授权与模块管理" else "KSU 管理器（面具），点击安装下载 APK",
                color = if (installed) Color(0xFF4ADE80) else Color.White.copy(alpha = 0.68f),
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
        when {
            state is KsuInstallState.Downloading -> DownloadRing(progress = state.progress)
            installed -> Box(
                modifier = Modifier
                    .size(width = 70.dp, height = 38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF16A34A)),
                contentAlignment = Alignment.Center,
            ) { Text("已安装", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            else -> Box(
                modifier = Modifier
                    .size(width = 70.dp, height = 38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.22f))
                    .border(1.dp, Color.White.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onInstall),
                contentAlignment = Alignment.Center,
            ) { Text("安装", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun XianyuTerminalOverlay(
    lines: List<String>,
    progress: XianyuTerminalProgress,
    running: Boolean,
    done: Boolean,
    success: Boolean,
    onClose: () -> Unit,
) {
    BackHandler(enabled = !running, onBack = onClose)
    val scrollState = rememberScrollState()
    LaunchedEffect(lines.size, progress, running, done) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05080F)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "S F S h e l l",
                        color = Color(0xFFE5E7EB),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        when {
                            running -> "终端运行中…"
                            done && success -> "执行完成 · 成功"
                            done -> "执行完成 · 已停止"
                            else -> "全屏终端"
                        },
                        color = when {
                            running -> Color(0xFF93C5FD)
                            done && success -> Color(0xFF4ADE80)
                            done -> Color(0xFFFCA5A5)
                            else -> Color.White.copy(alpha = 0.6f)
                        },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
                if (!running) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable(onClick = onClose)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("关闭", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(bottom = 16.dp),
            ) {
                lines.forEach { line ->
                    val tint = when {
                        line.startsWith("✓") || line.contains("校验通过") || line.contains("Root 权限校验通过") -> Color(0xFF86EFAC)
                        line.startsWith("✗") || line.contains("不匹配") || line.contains("失败") || line.startsWith("[stderr]") -> Color(0xFFFCA5A5)
                        line.startsWith("$") || line.startsWith("GET ") -> Color(0xFF93C5FD)
                        line.startsWith("S F S") || line.startsWith("---") -> Color(0xFFFDE68A)
                        else -> Color(0xFFE5E7EB)
                    }
                    Text(
                        text = line.ifEmpty { " " },
                        color = tint,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                if (progress.download != null || progress.transfer != null || progress.verify != null) {
                    Spacer(Modifier.height(10.dp))
                    TerminalProgressRow("拉取 KSU", progress.download)
                    TerminalProgressRow("传输设备", progress.transfer)
                    TerminalProgressRow("校验部署", progress.verify)
                }
            }
        }
    }
}

@Composable
private fun TerminalProgressRow(label: String, value: Float?) {
    val p = value ?: return
    val blocks = 24
    val filled = (p.coerceIn(0f, 1f) * blocks).roundToInt()
    val bar = buildString {
        repeat(blocks) { index -> append(if (index < filled) '■' else '□') }
    }
    Text(
        text = "$label [$bar] ${(p.coerceIn(0f, 1f) * 100).roundToInt()}%",
        color = Color(0xFF93C5FD),
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    )
}

@Composable
private fun DownloadRing(progress: Float) {
    val transition = rememberInfiniteTransition(label = "ksu-ring")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "ksu-ring-dot",
    )
    Canvas(modifier = Modifier.size(38.dp)) {
        val stroke = 3.dp.toPx()
        val radius = (size.minDimension - stroke) / 2f
        drawCircle(
            color = Color.White.copy(alpha = 0.30f),
            radius = radius,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = AccentBlue,
            startAngle = -90f,
            sweepAngle = 360f * progress.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        val rad = Math.toRadians(angle.toDouble())
        val orbit = radius * 0.55f
        drawCircle(
            color = Color.White,
            radius = 3.dp.toPx(),
            center = Offset(
                center.x + orbit * cos(rad).toFloat(),
                center.y + orbit * sin(rad).toFloat(),
            ),
        )
    }
}

private fun downloadVerified(
    url: String,
    sha256: String,
    sizeBytes: Long,
    dest: File,
    onProgress: (Float) -> Unit = {},
): File {
    dest.parentFile?.mkdirs()
    val temp = File(dest.parentFile, "${dest.name}.part")
    val client = ksuApp.okhttpClient.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(30_000, TimeUnit.MILLISECONDS)
        .build()
    val request = Request.Builder().url(url).build()
    val digest = MessageDigest.getInstance("SHA-256")
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        val body = response.body ?: error("下载响应为空")
        val total = body.contentLength().takeIf { it > 0L } ?: sizeBytes
        var downloaded = 0L
        body.byteStream().use { input ->
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read
                    if (total > 0L) onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
    }
    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    if (sha256.isNotBlank() && !sha.equals(sha256, ignoreCase = true)) {
        temp.delete()
        error("SHA-256 校验失败")
    }
    if (dest.exists()) dest.delete()
    if (!temp.renameTo(dest)) {
        temp.copyTo(dest, overwrite = true)
        temp.delete()
    }
    onProgress(1f)
    return dest
}

private fun launchApkInstaller(context: Context, apk: File) {
    val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", apk)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}
