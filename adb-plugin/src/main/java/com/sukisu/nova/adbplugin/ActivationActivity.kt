package com.sukisu.nova.adbplugin

import com.sukisu.nova.adbplugin.stellar.StarterActivation
import com.sukisu.nova.adbplugin.stellar.StarterScreen
import android.Manifest
import android.app.Activity
import android.graphics.BitmapFactory
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.sukisu.nova.stellaradb.AdbMdns
import com.sukisu.nova.stellaradb.StellarWireless
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private enum class ActivationMethod(val key: String, val title: String, val desc: String) {
    WIRELESS("WIRELESS", "无线调试", "Stellar 无线调试框架：mDNS 自动发现 / 配对 / 连接"),
    TCP_DIRECT("TCP_DIRECT", "TCP 直连激活", "连接同一网络下已开启的 ADB TCP 端口"),
    ROOT_DEBUG("ROOT_DEBUG", "Root 调试", "扫描本机 Root，支持永久 Root 与临时越狱模式"),
    NO_DEBUG("NO_DEBUG", "免调试激活", "无障碍自动读取配对码，仍由 Stellar 完成配对连接"),
    PC_CODE("PC_CODE", "PC 码激活", "使用电脑执行 ADB 命令完成激活"),
    PC_TOOL("PC_TOOL", "PC 工具激活", "下载 Saltfish PC 工具端配合激活"),
}

private data class CallResult(
    val ok: Boolean,
    val json: JSONObject? = null,
    val code: Int = 0,
    val message: String = "",
)

/** 插件页内直接绑定插件的 AdbPluginService（:adbplugin 进程）。 */
private class PluginClient(private val context: Context) {
    private var service: IAdbPlugin? = null
    private var bound = false
    private var connecting: kotlinx.coroutines.CancellableContinuation<Unit>? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IAdbPlugin.Stub.asInterface(binder)
            bound = true
            connecting?.let { if (it.isActive) it.resume(Unit) }
            connecting = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    suspend fun bind(timeoutMs: Long = 8000L): IAdbPlugin? {
        service?.let { return it }
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Unit> { cont ->
                connecting = cont
                if (!bound) {
                    bound = runCatching {
                        context.bindService(
                            Intent().setComponent(ComponentName(context, AdbPluginService::class.java)),
                            connection,
                            Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                        )
                    }.getOrDefault(false)
                    if (!bound) {
                        context.bindService(
                            Intent().setComponent(ComponentName(context, AdbPluginCompatService::class.java)),
                            connection,
                            Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                        )
                    }
                }
                cont.invokeOnCancellation { connecting = null }
                if (service != null && cont.isActive) cont.resume(Unit)
            }
        }
        return service
    }

    fun unbind() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        service = null
    }

    suspend fun connect(host: String, port: Int, onProgress: (String) -> Unit): CallResult {
        val plugin = bind() ?: return CallResult(false, code = 1004, message = "插件 ADB 服务绑定失败")
        return withTimeoutOrNull(25_000L) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val cb = object : IAdbCallback.Stub() {
                    override fun onProgress(stage: String?, message: String?, current: Int, total: Int) {
                        if (!message.isNullOrBlank()) onProgress(message)
                    }
                    override fun onPortFound(port: Int, source: String?) = Unit
                    override fun onSuccess(resultJson: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        val json = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                        if (cont.isActive) cont.resume(CallResult(true, json, 0, ""))
                    }
                    override fun onError(code: Int, message: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        if (cont.isActive) cont.resume(CallResult(false, null, code, message.orEmpty()))
                    }
                    override fun onOutput(line: String?) = Unit
                }
                runCatching { plugin.connectDevice(host, port, cb) }.onFailure {
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(CallResult(false, code = 1004, message = it.message ?: "调用插件失败"))
                    }
                }
            }
        } ?: CallResult(false, code = 3001, message = "连接超时")
    }

    suspend fun discoverPairingPort(onFound: (Int) -> Unit): CallResult {
        val plugin = bind() ?: return CallResult(false, code = 1004, message = "插件 ADB 服务绑定失败")
        return withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val cb = object : IAdbCallback.Stub() {
                    override fun onProgress(stage: String?, message: String?, current: Int, total: Int) = Unit
                    override fun onPortFound(port: Int, source: String?) {
                        if (port > 0) onFound(port)
                    }
                    override fun onSuccess(resultJson: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        val json = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                        json?.optInt("port", -1)?.takeIf { it > 0 }?.let(onFound)
                        if (cont.isActive) cont.resume(CallResult(true, json, 0, ""))
                    }
                    override fun onError(code: Int, message: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        if (cont.isActive) cont.resume(CallResult(false, null, code, message.orEmpty()))
                    }
                    override fun onOutput(line: String?) = Unit
                }
                runCatching { plugin.discoverPairingPort(cb) }.onFailure {
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(CallResult(false, code = 1004, message = it.message ?: "调用插件失败"))
                    }
                }
            }
        } ?: CallResult(false, code = 3001, message = "mDNS 发现配对端口超时，请直接填写系统弹窗中的端口")
    }

    suspend fun pairDevice(port: Int, code: String, onProgress: (String) -> Unit): CallResult {
        val plugin = bind() ?: return CallResult(false, code = 1004, message = "插件 ADB 服务绑定失败")
        return withTimeoutOrNull(35_000L) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val cb = object : IAdbCallback.Stub() {
                    override fun onProgress(stage: String?, message: String?, current: Int, total: Int) {
                        if (!message.isNullOrBlank()) onProgress(message)
                    }
                    override fun onPortFound(port: Int, source: String?) = Unit
                    override fun onSuccess(resultJson: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        val json = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                        if (cont.isActive) cont.resume(CallResult(true, json, 0, ""))
                    }
                    override fun onError(code: Int, message: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        if (cont.isActive) cont.resume(CallResult(false, null, code, message.orEmpty()))
                    }
                    override fun onOutput(line: String?) = Unit
                }
                runCatching { plugin.pairDevice("127.0.0.1", port, code, cb) }.onFailure {
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(CallResult(false, code = 1004, message = it.message ?: "调用插件失败"))
                    }
                }
            }
        } ?: CallResult(false, code = 3001, message = "配对握手超时")
    }

    suspend fun disconnect() {
        val plugin = service ?: return
        withTimeoutOrNull(3000L) {
            suspendCancellableCoroutine { cont ->
                val cb = object : IAdbCallback.Stub() {
                    override fun onProgress(stage: String?, message: String?, current: Int, total: Int) = Unit
                    override fun onPortFound(port: Int, source: String?) = Unit
                    override fun onSuccess(resultJson: String?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(code: Int, message: String?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onOutput(line: String?) = Unit
                }
                runCatching { plugin.disconnect(cb) }.onFailure { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    suspend fun isReallyConnected(): Boolean {
        val plugin = bind() ?: return false
        return withTimeoutOrNull(6000L) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val cb = object : IAdbCallback.Stub() {
                    override fun onProgress(stage: String?, message: String?, current: Int, total: Int) = Unit
                    override fun onPortFound(port: Int, source: String?) = Unit
                    override fun onSuccess(resultJson: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        val uid = runCatching { JSONObject(resultJson.orEmpty()).optString("stdout") }
                            .getOrDefault("").let { Regex("uid=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                        if (cont.isActive) cont.resume(uid == 2000 || uid == 0)
                    }
                    override fun onError(code: Int, message: String?) {
                        if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(false)
                    }
                    override fun onOutput(line: String?) = Unit
                }
                runCatching { plugin.executeCommand("id", cb) }.onFailure {
                    if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }
}

class ActivationActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)
    private var intentTick by mutableIntStateOf(0)
    private var autoPort by mutableIntStateOf(-1)
    private var autoMethod by mutableStateOf("")
    private var themeBackgroundUri by mutableStateOf<String?>(null)
    private var themePrimary by mutableIntStateOf(-1)
    private var themeSurface by mutableIntStateOf(-1)
    private var themeOnSurface by mutableIntStateOf(-1)
    private var themeOnSurfaceVariant by mutableIntStateOf(-1)
    private var themeDark by mutableStateOf<Boolean?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)
        setContent {
            val dark = themeDark ?: isSystemInDarkTheme()
            val base = if (dark) darkColorScheme() else lightColorScheme()
            val defaultPrimary = if (dark) Color(0xFFE8B4AC) else Color(0xFF8D4A45)
            val primary = if (themePrimary != -1) Color(themePrimary) else defaultPrimary
            val colors = base.copy(
                primary = primary,
                onPrimary = if (themePrimary != -1) Color.White else if (dark) Color(0xFF4A1F1B) else Color.White,
                primaryContainer = if (dark) Color(0xFF5A302C) else Color(0xFFF3D6D1),
                onPrimaryContainer = if (dark) Color(0xFFFFDAD4) else Color(0xFF3B0B08),
                surface = if (themeSurface != -1) Color(themeSurface) else base.surface,
                onSurface = if (themeOnSurface != -1) Color(themeOnSurface) else base.onSurface,
                onSurfaceVariant = if (themeOnSurfaceVariant != -1) Color(themeOnSurfaceVariant) else base.onSurfaceVariant,
            )
            MaterialTheme(colorScheme = colors) {
                PluginActivationScreen(
                    resumeTick = resumeTick,
                    requestTick = intentTick,
                    autoPort = autoPort,
                    autoMethod = autoMethod,
                    themeBackgroundUri = themeBackgroundUri,
                    onBack = { finish() },
                    onActivated = { data ->
                        setResult(RESULT_OK, data)
                        finish()
                        // 自动回到 Saltfish Shell 主应用（即使主应用不在最近任务栈顶也能拉起）。
                        runCatching {
                            val launch = packageManager.getLaunchIntentForPackage("com.sukisu.nova")
                            if (launch != null) {
                                launch.addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                                startActivity(launch)
                            }
                        }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
        resumeTick++
        intentTick++
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }

    private fun readIntent(intent: Intent?) {
        autoPort = intent?.getIntExtra(AdbPairingService.EXTRA_AUTO_PORT, -1) ?: -1
        autoMethod = intent?.getStringExtra(AdbPairingService.EXTRA_AUTO_METHOD).orEmpty()
        themeBackgroundUri = intent?.getStringExtra("saltfish_theme_background_uri")?.takeIf { it.isNotBlank() }
        themePrimary = intent?.getIntExtra("saltfish_theme_primary", -1) ?: -1
        themeSurface = intent?.getIntExtra("saltfish_theme_surface", -1) ?: -1
        themeOnSurface = intent?.getIntExtra("saltfish_theme_on_surface", -1) ?: -1
        themeOnSurfaceVariant = intent?.getIntExtra("saltfish_theme_on_surface_variant", -1) ?: -1
        themeDark = if (intent?.hasExtra("saltfish_theme_dark") == true) intent.getBooleanExtra("saltfish_theme_dark", false) else null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PluginActivationScreen(
    resumeTick: Int,
    requestTick: Int,
    autoPort: Int,
    autoMethod: String,
    themeBackgroundUri: String?,
    onBack: () -> Unit,
    onActivated: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { PluginClient(context) }
    DisposableEffect(Unit) { onDispose { client.unbind() } }
    val prefs = remember { context.getSharedPreferences("saltfish_plugin_activation", Context.MODE_PRIVATE) }
    val themeBackground = remember(themeBackgroundUri) {
        themeBackgroundUri?.let { uri ->
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    var selected by remember {
        mutableStateOf(
            runCatching { ActivationMethod.valueOf(prefs.getString("last_method", "WIRELESS") ?: "WIRELESS") }
                .getOrDefault(ActivationMethod.WIRELESS)
        )
    }
    var status by remember { mutableStateOf("未连接") }
    var serviceStatus by remember { mutableStateOf("正在启动 Adb 插件服务…") }
    var resumedConnected by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tcpHost by remember { mutableStateOf("127.0.0.1") }
    var tcpPort by remember { mutableStateOf("") }
    var rootProbeText by remember { mutableStateOf<String?>(null) }
    var rootScanning by remember { mutableStateOf(false) }
    var accessibilityEnabled by remember { mutableStateOf(PairingCodeAccessibilityService.isEnabled(context)) }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var autoHandledKey by remember { mutableStateOf("") }
    var pairingPort by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingMessage by remember { mutableStateOf("点击“自动检测配对端口”，或填写系统配对弹窗中的端口与 6 位配对码") }
    var starterRequest by remember { mutableStateOf<StarterRequest?>(null) }
    var pendingActivation by remember { mutableStateOf<StarterActivation?>(null) }
    var activationBroadcasted by remember { mutableStateOf(false) }
    var activationFinished by remember { mutableStateOf(false) }

    LaunchedEffect(autoPort, autoMethod) {
        if (autoPort > 0) {
            starterRequest = StarterRequest(
                isRoot = false,
                host = "127.0.0.1",
                port = autoPort,
                method = autoMethod.ifBlank { "WIRELESS" },
            )
        }
    }

    LaunchedEffect(resumeTick) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
    }
    LaunchedEffect(Unit) {
        val bound = client.bind()
        serviceStatus = if (bound != null) "Adb插件服务启动正常" else "Adb插件服务启动失败"
        val connected = client.isReallyConnected()
        resumedConnected = connected
        status = if (connected) "已连接 · Shell 工作中" else "未激活"
    }

    fun openWirelessSettings() {
        val devEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)
        if (!devEnabled) {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
            return
        }
        val wireless = Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        runCatching {
            if (wireless.resolveActivity(context.packageManager) != null) context.startActivity(wireless)
            else context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    fun openAccessibilitySettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingPermissionAction
        pendingPermissionAction = null
        if (granted) action?.invoke() else {
            error = "需要通知权限才能在通知中输入配对码；请在系统设置中允许插件发送通知"
            status = "缺少通知权限"
        }
    }

    fun withNotificationPermission(action: () -> Unit) {
        val granted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (granted) action() else {
            pendingPermissionAction = action
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun broadcastActivated(backend: String, uid: Int, host: String, port: Int, model: String, method: String, permanent: Boolean = false) {
        val extras = Intent("com.sukisu.nova.action.ADB_ACTIVATION_RESULT").setPackage("com.sukisu.nova").apply {
            putExtra("backend", backend)
            putExtra("uid", uid)
            putExtra("host", host)
            putExtra("port", port)
            putExtra("model", model)
            putExtra("method", method)
            putExtra("permanent", permanent)
        }
        runCatching { context.sendBroadcast(extras, "com.sukisu.nova.permission.BIND_ADB_PLUGIN") }
    }

    fun finishActivated(backend: String = "adb_shell", uid: Int = 2000, host: String = "127.0.0.1", port: Int = -1, model: String = Build.MODEL, method: String = selected.key, permanent: Boolean = false) {
        prefs.edit().putString("last_method", method).apply()
        runCatching { context.stopService(Intent(context, AdbPairingService::class.java)) }
        PairingCodeAccessibilityService.setCaptureActive(context, false)
        status = if (backend == "adb_shell") "已连接 · Shell 工作中" else "已激活 · ${if (backend == "root") "Root 模式" else "越狱模式"}"
        busy = false
        error = null
        if (!activationBroadcasted) broadcastActivated(backend, uid, host, port, model, method, permanent)
        activationBroadcasted = false
        val data = Intent().apply {
            putExtra("backend", backend)
            putExtra("uid", uid)
            putExtra("host", host)
            putExtra("port", port)
            putExtra("model", model)
            putExtra("method", method)
            putExtra("permanent", permanent)
        }
        Toast.makeText(context, "激活成功", Toast.LENGTH_SHORT).show()
        onActivated(data)
    }

    fun startPairingFlow(method: ActivationMethod) {
        if (method == ActivationMethod.NO_DEBUG && !accessibilityEnabled) {
            status = "请先开启插件的无障碍服务，用于自动读取配对码"
            openAccessibilitySettings()
            return
        }
        withNotificationPermission {
            PairingCodeAccessibilityService.setCaptureActive(
                context,
                method == ActivationMethod.NO_DEBUG,
            )
            val intent = AdbPairingService.startIntent(context, autoCapture = method == ActivationMethod.NO_DEBUG)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ContextCompat.startForegroundService(context, intent)
                else context.startService(intent)
            }.onFailure {
                error = "无法启动 Stellar 配对服务：${it.message ?: "未知错误"}"
                return@withNotificationPermission
            }
            // 不锁死页面：用户从系统无线调试页返回后，仍可在本页手动填写
            // 配对端口和 6 位配对码完成配对（和通知输入二选一）。
            busy = false
            error = null
            status = if (method == ActivationMethod.NO_DEBUG) {
                "Stellar 免调试已启动：打开系统无线调试 → 使用配对码配对设备，无障碍会自动提交配对码"
            } else {
                "Stellar 配对服务已启动：打开系统无线调试 → 使用配对码配对设备，返回本页填写端口/配对码，或在通知中输入配对码"
            }
            openWirelessSettings()
        }
    }

    fun startTcpConnect() {
        val port = tcpPort.trim().toIntOrNull()
        if (port == null || port !in 1..65535 || port == 5555 && tcpHost.trim().isEmpty()) {
            error = "请输入有效的连接端口（1–65535）"
            return
        }
        val host = tcpHost.trim().ifBlank { "127.0.0.1" }
        scope.launch {
            busy = true; error = null; status = "正在通过 Stellar AdbClient 连接 $host:$port…"
            val result = client.connect(host, port) { status = it }
            if (result.ok) {
                val uid = result.json?.optInt("uid", 2000) ?: 2000
                val model = result.json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                finishActivated(backend = "adb_shell", uid = uid, host = host, port = port, model = model, method = ActivationMethod.TCP_DIRECT.key)
            } else {
                busy = false
                error = result.message.ifBlank { "TCP 连接失败" }
                status = "连接失败"
            }
        }
    }

    fun detectPairingPort() {
        if (pairingBusy) return
        scope.launch {
            pairingBusy = true
            error = null
            pairingMessage = "Stellar mDNS 正在发现 _adb-tls-pairing._tcp…"
            status = "正在检测配对端口…"
            val result = client.discoverPairingPort { port ->
                pairingPort = port.toString()
                pairingMessage = "已发现配对端口：$port（保持系统配对弹窗打开）"
            }
            val found = result.json?.optInt("port", -1) ?: pairingPort.toIntOrNull() ?: -1
            if (result.ok && found in 1..65535) {
                pairingPort = found.toString()
                pairingMessage = "已发现配对端口：$found · 输入配对弹窗里的 6 位配对码后点“配对并连接”"
                status = "配对端口 $found 已就绪"
            } else {
                pairingMessage = "mDNS 未发现配对端口：请保持系统“使用配对码配对设备”弹窗打开，或把弹窗里的 IP:端口 填到上方"
                if (result.message.isNotBlank()) error = result.message
                status = "未发现配对端口"
            }
            pairingBusy = false
        }
    }

    fun pairAndConnect() {
        if (pairingBusy) return
        val port = pairingPort.filter(Char::isDigit).toIntOrNull()
        val code = pairingCode.filter(Char::isDigit).take(6)
        if (port == null || port !in 1..65535) {
            error = "请先点击“自动检测配对端口”，或填写系统配对弹窗中的配对端口"
            return
        }
        if (code.length != 6) {
            error = "请输入系统配对弹窗中的 6 位配对码"
            return
        }
        scope.launch {
            pairingBusy = true
            busy = true
            error = null
            status = "Stellar 正在与 127.0.0.1:$port 配对…"
            pairingMessage = "配对中：校验 TLS 与 6 位配对码…"
            val pair = client.pairDevice(port, code) { message ->
                status = message
                pairingMessage = message
            }
            if (!pair.ok) {
                error = pair.message.ifBlank { "配对失败，请重新打开系统配对弹窗获取新的配对码和端口" }
                pairingMessage = "配对失败：${error}"
                status = "配对失败"
                pairingBusy = false
                busy = false
                return@launch
            }
            pairingMessage = "配对成功，Stellar mDNS 正在查找连接端口并建立授权会话…"
            status = "配对成功，正在连接…"
            val connect = client.connect("127.0.0.1", -1) { message -> status = message }
            if (connect.ok) {
                val uid = connect.json?.optInt("uid", 2000) ?: 2000
                val model = connect.json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                val connectPort = connect.json?.optInt("port", -1) ?: -1
                pairingBusy = false
                finishActivated(uid = uid, host = "127.0.0.1", port = connectPort, model = model, method = ActivationMethod.WIRELESS.key)
            } else {
                error = connect.message.ifBlank { "配对成功但连接失败，请确认无线调试仍开启" }
                pairingMessage = "配对成功，但连接失败：${error}"
                status = "连接失败"
                pairingBusy = false
                busy = false
            }
        }
    }

    fun startWirelessFlow(method: ActivationMethod, preferredPort: Int = -1) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            selected = ActivationMethod.TCP_DIRECT
            status = "Android 10 及以下请使用 TCP 直连激活"
            return
        }
        val wirelessOn = runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
        if (!wirelessOn) {
            status = "请先开启系统无线调试，然后再点击开始"
            error = "无线调试未开启；请按 Stellar 流程在开发者选项开启无线调试"
            openWirelessSettings()
            return
        }
        scope.launch {
            busy = true; error = null
            status = "Stellar：正在检测 ADB 端口…"
            val candidates = LinkedHashSet<Int>()
            if (preferredPort in 1..65535) candidates.add(preferredPort)
            context.getSharedPreferences("adb_plugin_keys", Context.MODE_PRIVATE)
                .getString("tcpip_port", "")?.toIntOrNull()?.takeIf { it in 1..65535 }?.let(candidates::add)
            StellarWireless.systemAdbPort().takeIf { it in 1..65535 }?.let(candidates::add)

            var needPairing = false
            for (port in candidates) {
                status = "Stellar：正在校验连接端口 $port…"
                val result = client.connect("127.0.0.1", port) { status = it }
                if (result.ok) {
                    val uid = result.json?.optInt("uid", 2000) ?: 2000
                    val model = result.json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                    finishActivated(uid = uid, host = "127.0.0.1", port = port, model = model, method = method.key)
                    return@launch
                }
                if (result.code == 2010) {
                    needPairing = true
                    break
                }
            }
            if (needPairing) {
                busy = false
                startPairingFlow(method)
                return@launch
            }

            status = "Stellar：正在通过 mDNS 发现 _adb-tls-connect._tcp…"
            val mdnsPort = StellarWireless.discoverPort(context, AdbMdns.TLS_CONNECT, 10_000L)
            if (mdnsPort in 1..65535) {
                status = "Stellar：发现端口 $mdnsPort，正在校验连接…"
                val result = client.connect("127.0.0.1", mdnsPort) { status = it }
                if (result.ok) {
                    val uid = result.json?.optInt("uid", 2000) ?: 2000
                    val model = result.json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                    finishActivated(uid = uid, host = "127.0.0.1", port = mdnsPort, model = model, method = method.key)
                    return@launch
                }
                busy = false
                startPairingFlow(method)
            } else {
                busy = false
                error = "Stellar 未发现无线调试连接端口，请确认系统无线调试已开启"
                status = "未发现可用端口"
            }
        }
    }

    fun probeRootAndActivate(activate: Boolean) {
        scope.launch {
            rootScanning = true; error = null
            val probe = withContext(Dispatchers.IO) { PluginRootProbe.probe() }
            rootProbeText = probe.summary
            rootScanning = false
            if (activate) {
                if (!probe.available) {
                    error = probe.summary
                    return@launch
                }
                finishActivated(
                    backend = if (probe.permanent) "root" else "jailbreak",
                    uid = 0,
                    host = "root",
                    port = -1,
                    model = Build.MODEL,
                    method = ActivationMethod.ROOT_DEBUG.key,
                    permanent = probe.permanent,
                )
            }
        }
    }

    LaunchedEffect(requestTick, autoPort) {
        if (autoPort in 1..65535) {
            val method = runCatching { ActivationMethod.valueOf(autoMethod.ifBlank { "WIRELESS" }) }
                .getOrDefault(ActivationMethod.WIRELESS)
            val key = "$requestTick:$autoPort:$method"
            if (autoHandledKey != key) {
                autoHandledKey = key
                selected = method
                startWirelessFlow(method, autoPort)
            }
        }
    }

    fun startSelected() {
        prefs.edit().putString("last_method", selected.key).apply()
        when (selected) {
            ActivationMethod.WIRELESS -> {
                starterRequest = StarterRequest(false, null, 0, "WIRELESS")
            }
            ActivationMethod.NO_DEBUG -> {
                starterRequest = StarterRequest(false, null, 0, "NO_DEBUG")
            }
            ActivationMethod.TCP_DIRECT -> startTcpConnect()
            ActivationMethod.ROOT_DEBUG -> {
                starterRequest = StarterRequest(true, null, 0, "ROOT_DEBUG")
            }
            ActivationMethod.PC_CODE -> openMainGuide(context, "pc_code")
            ActivationMethod.PC_TOOL -> openMainGuide(context, "pc_tool")
        }
    }

    val activeStarter = starterRequest
    // 激活成功后停留 3 秒展示完成状态，然后自动结束插件页并回到主应用。
    LaunchedEffect(pendingActivation, activeStarter) {
        val activation = pendingActivation ?: return@LaunchedEffect
        val active = activeStarter ?: return@LaunchedEffect
        delay(3000)
        if (!activationFinished) {
            activationFinished = true
            finishActivated(
                backend = if (active.isRoot) {
                    if (activation.permanent) "root" else "jailbreak"
                } else "adb_shell",
                uid = activation.uid,
                host = activation.host,
                port = activation.port,
                model = activation.model,
                method = active.method,
                permanent = activation.permanent,
            )
        }
    }
    if (activeStarter != null) {
        StarterScreen(
            isRoot = activeStarter.isRoot,
            host = activeStarter.host,
            port = activeStarter.port,
            hasSecureSettings = false,
            onClose = {
                val activation = pendingActivation
                if (activation != null) {
                    if (!activationFinished) {
                        activationFinished = true
                        finishActivated(
                            backend = if (activeStarter.isRoot) {
                                if (activation.permanent) "root" else "jailbreak"
                            } else "adb_shell",
                            uid = activation.uid,
                            host = activation.host,
                            port = activation.port,
                            model = activation.model,
                            method = activeStarter.method,
                            permanent = activation.permanent,
                        )
                    }
                } else {
                    starterRequest = null
                    onBack()
                }
            },
            onActivated = { activation ->
                pendingActivation = activation
                if (!activationBroadcasted) {
                    activationBroadcasted = true
                    val backend = if (activeStarter.isRoot) {
                        if (activation.permanent) "root" else "jailbreak"
                    } else "adb_shell"
                    broadcastActivated(
                        backend,
                        activation.uid,
                        activation.host,
                        activation.port,
                        activation.model,
                        activeStarter.method,
                        activation.permanent,
                    )
                }
            },
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        themeBackground?.let { bitmap ->
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.20f)))
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("请选择你的激活方式", fontWeight = FontWeight.SemiBold) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                        }
                    },
                )
            },
        ) { insets ->
            Column(
                modifier = Modifier.fillMaxSize().padding(insets)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                Build.MODEL.ifBlank { "Android 设备" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (busy || resumedConnected || status.startsWith("已")) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Text(
                                    if (busy) "处理中…" else status,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (busy || resumedConnected || status.startsWith("已")) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            "插件服务 · $serviceStatus",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (serviceStatus == "Adb插件服务启动正常") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                Text(
                    "选择激活方式",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.84f)),
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        ActivationMethod.entries.forEachIndexed { index, method ->
                            val isSelected = selected == method
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)
                                    .clickable(enabled = !busy) {
                                        selected = method
                                        error = null
                                    },
                                shape = RoundedCornerShape(16.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f) else Color.Transparent,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier.size(38.dp)
                                            .background(
                                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                                else MaterialTheme.colorScheme.surfaceVariant,
                                                RoundedCornerShape(12.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            when (method) {
                                                ActivationMethod.WIRELESS -> Icons.Rounded.Settings
                                                ActivationMethod.NO_DEBUG -> Icons.Rounded.Lock
                                                ActivationMethod.ROOT_DEBUG -> Icons.Rounded.Settings
                                                ActivationMethod.TCP_DIRECT -> Icons.Rounded.CheckCircle
                                                else -> Icons.Rounded.PlayArrow
                                            },
                                            contentDescription = null,
                                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(method.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            method.desc,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(Icons.Rounded.CheckCircle, contentDescription = "已选择", tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            if (index != ActivationMethod.entries.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f),
                                )
                            }
                        }
                    }
                }

                when (selected) {
                    ActivationMethod.ROOT_DEBUG -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.80f)),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Root 直接启动", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "检测到 Root 后直接以 root 执行 libstellar.so --apk 启动内嵌 Stellar 服务，不再经过额外扫描；永久 Root 标识 Root，临时 Root 标识越狱模式。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    ActivationMethod.WIRELESS -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.80f)),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Stellar 无线调试", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "先秒验系统无线调试端口；需要配对时自动发现配对端口，在通知栏输入系统弹窗的 6 位配对码即可，无需手动填写端口。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    ActivationMethod.NO_DEBUG -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.80f)),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("免调试激活", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "开启插件无障碍服务后自动读取系统配对弹窗的 6 位配对码，后续仍由 Stellar 完成配对与连接。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(onClick = { openAccessibilitySettings() }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (accessibilityEnabled) "无障碍已开启" else "开启插件无障碍服务")
                                }
                            }
                        }
                    }
                    ActivationMethod.TCP_DIRECT -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.80f)),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("TCP 直连", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(tcpHost, { tcpHost = it }, label = { Text("主机") }, singleLine = true, enabled = !busy, modifier = Modifier.weight(1.4f))
                                    OutlinedTextField(
                                        tcpPort,
                                        { tcpPort = it.filter(Char::isDigit).take(5) },
                                        label = { Text("端口") },
                                        singleLine = true,
                                        enabled = !busy,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    ActivationMethod.PC_CODE, ActivationMethod.PC_TOOL -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.80f)),
                        ) {
                            Text(
                                "将打开主应用对应指引，由电脑执行 ADB 命令完成激活。",
                                modifier = Modifier.padding(14.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    else -> {}
                }

                Button(
                    onClick = ::startSelected,
                    enabled = !busy && !pairingBusy,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        when (selected) {
                            ActivationMethod.PC_CODE, ActivationMethod.PC_TOOL -> "打开主应用指引"
                            ActivationMethod.ROOT_DEBUG -> "开始 Root 激活"
                            else -> "开始激活"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (resumedConnected || status.startsWith("已")) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                client.disconnect()
                                resumedConnected = false
                                status = "未激活"
                                Toast.makeText(context, "已断开连接", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("断开连接") }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

private object PluginRootProbe {
    data class Result(val available: Boolean, val permanent: Boolean, val summary: String)

    fun probe(): Result {
        val output = runSu("id -u; echo __SF_PATH__; command -v su 2>/dev/null; readlink -f \$(command -v su 2>/dev/null) 2>/dev/null; echo __SF_VER__; su -v 2>/dev/null; su --version 2>/dev/null")
        val uid = output.lineSequence().firstOrNull()?.trim()?.toIntOrNull()
        if (uid != 0) return Result(false, false, "未检测到可用 Root（su 不存在或未授权）")
        val combined = output.lowercase()
        val temp = Regex("(/data/local/tmp|/tmp/|temporary|ksu_tmp|tmp[_-]?root)").containsMatchIn(combined)
        val permanent = !temp && Regex("(magisk|kernelsu|apatch|superuser|sukisu|/data/adb/)").containsMatchIn(combined)
        return Result(true, permanent, "检测到 ${if (permanent) "永久 Root" else "临时 Root（越狱模式）"}：uid=0")
    }

    private fun runSu(command: String): String = runCatching {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (!process.waitFor(8, TimeUnit.SECONDS)) {
            runCatching { process.destroyForcibly() }
            return@runCatching ""
        }
        process.inputStream.bufferedReader().use { it.readText() }
    }.getOrDefault("")
}

private fun openMainGuide(context: Context, route: String) {
    val intent = Intent().setClassName("com.sukisu.nova", "com.sukisu.nova.ui.MainActivity").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra("saltfish_route", route)
    }
    runCatching { context.startActivity(intent) }
    (context as? Activity)?.finish()
}

private data class StarterRequest(
    val isRoot: Boolean,
    val host: String?,
    val port: Int,
    val method: String,
)
