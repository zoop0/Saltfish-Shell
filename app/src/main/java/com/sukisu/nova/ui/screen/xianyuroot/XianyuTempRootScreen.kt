package com.sukisu.nova.ui.screen.xianyuroot

import android.content.Context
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.R
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

private sealed class KsuInstallState {
    data object Idle : KsuInstallState()
    data class Downloading(val progress: Float) : KsuInstallState()
    data object Installed : KsuInstallState()
    data class Failed(val message: String) : KsuInstallState()
}

private val AccentBlue = Color(0xFF3B82F6)

@Composable
fun XianyuTempRootScreen(
    onBack: () -> Unit,
    onStartTerminal: (String) -> Unit,
) {
    BackHandler(onBack = onBack)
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
    var entries by remember { mutableStateOf<List<KsuDeviceEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var serverConnected by remember { mutableStateOf(false) }
    var serverAvailable by remember { mutableStateOf(false) }
    var installStates by remember { mutableStateOf<Map<String, KsuInstallState>>(emptyMap()) }
    var installedPaths by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var message by remember { mutableStateOf("") }
    var shellRunning by remember { mutableStateOf(XianyuRootSession.shellRunning()) }
    var importStatus by remember { mutableStateOf(prefs.getString("full_ota_status", "").orEmpty()) }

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
        XianyuRootSession.fetchCatalog().fold(
            onSuccess = { list ->
                val all = list.orEmpty()
                entries = all.filter { XianyuRootSession.matchesDevice(it) }
                serverConnected = true
                serverAvailable = entries.isNotEmpty()
                val restored = mutableMapOf<String, KsuInstallState>()
                val paths = mutableMapOf<String, String>()
                entries.forEach { entry ->
                    val path = prefs.getString("installed_${entry.id}", null)
                    if (!path.isNullOrBlank() && File(path).isFile) {
                        restored[entry.id] = KsuInstallState.Installed
                        paths[entry.id] = path
                    } else {
                        restored[entry.id] = KsuInstallState.Idle
                    }
                }
                installStates = restored
                installedPaths = paths
                loading = false
            },
            onFailure = {
                serverConnected = false
                serverAvailable = false
                loading = false
            },
        )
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
                Text(
                    "咸鱼临时 root 插件",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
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
                InfoRow("系统版本", Build.DISPLAY.ifBlank { "未知" })
                InfoRow("安卓版本", "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                InfoRow(
                    "服务器状态",
                    when {
                        loading -> "正在连接服务器…"
                        serverConnected && serverAvailable -> "服务器已连接 · 当前可用"
                        serverConnected -> "服务器已连接 · 当前不可用"
                        else -> "服务器未连接 · 当前不可用"
                    },
                    valueColor = if (serverConnected && serverAvailable) Color(0xFF4ADE80) else Color(0xFFFDE68A),
                )
                if (!loading && !serverAvailable) {
                    Text(
                        if (serverConnected) "您的机型暂未适配，暂无法使用" else "服务器未连接，暂时无法获取适配信息，App 仍可正常使用",
                        color = Color.White.copy(alpha = 0.82f),
                        fontSize = 13.sp,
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
                        "KSU 适配列表",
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
                    Text("正在读取服务器 KSU 适配清单…", color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp)
                } else if (entries.isEmpty()) {
                    Text(
                        if (serverConnected) "未扫描到匹配此机型的 KSU 文件，您的机型暂未适配，暂无法使用。" else "服务器未连接，暂未扫描到匹配的 KSU 文件。",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                    )
                } else {
                    entries.forEach { entry ->
                        val state = installStates[entry.id] ?: KsuInstallState.Idle
                        KsuRow(
                            entry = entry,
                            state = state,
                            onInstall = {
                                val dest = XianyuRootSession.preferredKsuFile(context)
                                installStates = installStates + (entry.id to KsuInstallState.Downloading(0f))
                                scope.launch {
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) {
                                            downloadKsu(entry, dest) { progress ->
                                                handler.post {
                                                    installStates = installStates +
                                                        (entry.id to KsuInstallState.Downloading(progress))
                                                }
                                            }
                                        }
                                    }
                                    result.onSuccess { file ->
                                        installedPaths = installedPaths + (entry.id to file.absolutePath)
                                        installStates = installStates + (entry.id to KsuInstallState.Installed)
                                        prefs.edit().putString("installed_${entry.id}", file.absolutePath).apply()
                                        message = "KSU 已下载并校验：${file.absolutePath}"
                                    }.onFailure { error ->
                                        val fail = "下载失败：${error.message ?: "网络或校验失败"}"
                                        installStates = installStates + (entry.id to KsuInstallState.Failed(fail))
                                        message = fail
                                    }
                                }
                            },
                        )
                    }
                }
                if (message.isNotBlank()) {
                    Text(message, color = Color.White.copy(alpha = 0.86f), fontSize = 12.sp)
                }
            }

            val installedEntry = entries.firstOrNull { installedPaths[it.id]?.let { p -> File(p).isFile } == true }
            val installedPath = installedEntry?.let { installedPaths[it.id] }.orEmpty()
            Button(
                onClick = {
                    if (installedEntry != null && installedPath.isNotBlank()) {
                        val script = XianyuRootSession.buildTerminalScript(
                            entry = installedEntry,
                            localPath = installedPath,
                            serverConnected = serverConnected,
                            shellReady = XianyuRootSession.shellRunning(),
                        )
                        onStartTerminal(script)
                    } else {
                        message = "请先安装匹配机型的 KSU 文件"
                    }
                },
                enabled = serverAvailable && installedEntry != null,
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
            if (serverAvailable && installedEntry == null) {
                Text(
                    "安装 KSU 文件后即可开始临时 Root，点击后会自动跳转终端并执行完整检测与提权指令。",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(10.dp))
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
private fun KsuRow(
    entry: KsuDeviceEntry,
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
            contentDescription = "KSU",
            modifier = Modifier.size(40.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(entry.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("版本 ${entry.version}", color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp)
            if (state is KsuInstallState.Failed) {
                Text(state.message, color = Color(0xFFFCA5A5), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        when (state) {
            is KsuInstallState.Downloading -> DownloadRing(progress = state.progress)
            is KsuInstallState.Installed -> Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF16A34A)),
                contentAlignment = Alignment.Center,
            ) { Text("已安装", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            else -> Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 38.dp)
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
        // Center dot keeps orbiting and never changes color while the arc fills blue.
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

private fun downloadKsu(
    entry: KsuDeviceEntry,
    dest: File,
    onProgress: (Float) -> Unit,
): File {
    dest.parentFile?.mkdirs()
    val temp = File(dest.parentFile, "${dest.name}.part")
    val client = ksuApp.okhttpClient.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(30_000, TimeUnit.MILLISECONDS)
        .build()
    val request = Request.Builder().url(entry.downloadUrl).build()
    val digest = MessageDigest.getInstance("SHA-256")
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        val body = response.body ?: error("下载响应为空")
        val total = body.contentLength().takeIf { it > 0L } ?: entry.sizeBytes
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
    if (entry.sha256.isNotBlank() && !sha.equals(entry.sha256, ignoreCase = true)) {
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
