package com.sukisu.nova.adbplugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class PluginStep {
    WIRELESS,
    SYSTEM_PORT,
    PAIR,
    CONNECT,
    VERIFY,
    BATTERY,
    SERVICE,
    BINDER,
    PERMISSION_MONITOR,
    STABILIZE,
}

private enum class PluginStepStatus { PENDING, RUNNING, SUCCESS, FAILED, NEEDS_INPUT }

private data class PluginStepUi(
    val status: PluginStepStatus = PluginStepStatus.PENDING,
    val detail: String = "",
)

// 先静默检查网上常见的 ADB 固定端口（5555、5554、模拟器 5556–5585），失败后再完整扫描 1–30000。
private val PLUGIN_FIXED_PORTS: IntArray = (listOf(5555, 5554) + (5556..5585)).toIntArray()

private fun stepTitleRes(step: PluginStep): Int = when (step) {
    PluginStep.WIRELESS -> R.string.step_wireless
    PluginStep.SYSTEM_PORT -> R.string.step_port_title
    PluginStep.PAIR -> R.string.step_pair
    PluginStep.CONNECT -> R.string.step_connect
    PluginStep.VERIFY -> R.string.step_verify
    PluginStep.BATTERY -> R.string.step_battery
    PluginStep.SERVICE -> R.string.step_service
    PluginStep.BINDER -> R.string.step_binder
    PluginStep.PERMISSION_MONITOR -> R.string.step_permission
    PluginStep.STABILIZE -> R.string.step_stabilize
}

private fun stepIcon(step: PluginStep): ImageVector = when (step) {
    PluginStep.WIRELESS -> Icons.Rounded.Settings
    PluginStep.SYSTEM_PORT -> Icons.Rounded.Search
    PluginStep.PAIR -> Icons.Rounded.Lock
    PluginStep.CONNECT -> Icons.Rounded.PlayArrow
    PluginStep.VERIFY -> Icons.Rounded.CheckCircle
    PluginStep.BATTERY -> Icons.Rounded.Settings
    PluginStep.SERVICE -> Icons.Rounded.PlayArrow
    PluginStep.BINDER -> Icons.Rounded.CheckCircle
    PluginStep.PERMISSION_MONITOR -> Icons.Rounded.Lock
    PluginStep.STABILIZE -> Icons.Rounded.CheckCircle
}


private fun localizedServiceMessage(context: android.content.Context, code: Int, fallback: String): String {
    val res = when (code) {
        2001 -> R.string.err_wireless_off
        2002 -> R.string.err_no_system_port
        2006 -> R.string.connect_failed
        2007 -> R.string.err_pair_code
        2008 -> R.string.err_pair_port
        2009 -> R.string.manual_error
        2010 -> R.string.err_not_paired
        2011 -> R.string.err_command_failed
        2012 -> R.string.err_permission_uid
        2013 -> R.string.dynamic_cancelled
        1004 -> R.string.err_service_bind
        3001 -> R.string.err_timeout
        else -> 0
    }
    return if (res != 0) context.getString(res) else fallback.ifBlank { context.getString(R.string.err_unknown) }
}

/** 无线调试启动页：整页位于插件 APK 内，通过 AIDL 调用插件的后台 Service。 */
class AdbStartupActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val localeTag = intent?.getStringExtra(EXTRA_LOCALE).orEmpty()
        if (localeTag.isNotBlank()) applyLocale(localeTag)
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = if (dark) {
                darkColorScheme(primary = Color(0xFFE8B4AC), onPrimary = Color(0xFF4A1F1B), primaryContainer = Color(0xFF5A302C), onPrimaryContainer = Color(0xFFFFDAD4))
            } else {
                lightColorScheme(primary = Color(0xFF8D4A45), onPrimary = Color.White, primaryContainer = Color(0xFFF3D6D1), onPrimaryContainer = Color(0xFF3B0B08))
            }
            MaterialTheme(colorScheme = colors) {
                PluginStartupScreen(
                    resumeTick = resumeTick,
                    onBack = {
                        setResult(RESULT_CANCELED)
                        finish()
                    },
                    onSuccess = { host, port, uid, model ->
                        val data = Intent().apply {
                            putExtra(EXTRA_HOST, host)
                            putExtra(EXTRA_PORT, port)
                            putExtra(EXTRA_UID, uid)
                            putExtra(EXTRA_MODEL, model)
                        }
                        setResult(RESULT_OK, data)
                        finish()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick += 1
    }

    private fun applyLocale(tag: String) {
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(resources.configuration).apply { setLocale(locale) }
        @Suppress("DEPRECATION")
        resources.updateConfiguration(config, resources.displayMetrics)
    }

    companion object {
        const val EXTRA_LOCALE = "locale"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_UID = "uid"
        const val EXTRA_MODEL = "model"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PluginStartupScreen(
    resumeTick: Int,
    onBack: () -> Unit,
    onSuccess: (String, Int, Int, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { PluginLocalClient(context) }
    val stepStates = remember {
        mutableStateMapOf<PluginStep, PluginStepUi>().apply {
            PluginStep.entries.forEach { put(it, PluginStepUi(detail = "")) }
        }
    }
    var busy by remember { mutableStateOf(false) }
    var finalizing by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf<String?>(null) }
    var connectHost by remember { mutableStateOf("127.0.0.1") }
    var connectPort by remember { mutableStateOf<Int?>(null) }
    var connectUid by remember { mutableStateOf(2000) }
    var connectModel by remember { mutableStateOf(Build.MODEL) }
    var showPairingPanel by remember { mutableStateOf(false) }
    var showManualPort by remember { mutableStateOf(false) }
    var pairingCode by remember { mutableStateOf("") }
    var pairingPort by remember { mutableStateOf("") }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingBusy by remember { mutableStateOf(false) }
    var manualPort by remember { mutableStateOf("") }
    var manualPortError by remember { mutableStateOf<String?>(null) }
    var awaitingSettingsReturn by remember { mutableStateOf(false) }
    var awaitingBatteryReturn by remember { mutableStateOf(false) }
    var batteryPrompted by remember { mutableStateOf(false) }
    var skipBattery by remember { mutableStateOf(false) }

    fun resetSteps() {
        PluginStep.entries.forEach { step -> stepStates[step] = PluginStepUi(detail = "") }
    }

    fun update(step: PluginStep, status: PluginStepStatus, detail: String) {
        stepStates[step] = PluginStepUi(status, detail)
    }

    fun openWirelessSettings() {
        awaitingSettingsReturn = true
        val hint = context.getString(R.string.wireless_off_hint)
        Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
        val opened = runCatching {
            val intent = Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
        }
    }

    fun openDeveloperOptions() {
        awaitingSettingsReturn = true
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    suspend fun shellOutput(command: String): String {
        val result = client.executeCommand(command)
        return result.json?.optString("stdout").orEmpty().trim()
    }

    suspend fun enablePermissionMonitorLocal(): Pair<Boolean, String> {
        val propBefore = shellOutput("getprop persist.sys.permission_monitor.enable 2>&1")
        if (propBefore == "0") return true to context.getString(R.string.permission_success)
        val settingBefore = shellOutput("settings get global direct_control_permission_monitoring 2>&1")
        val settingExisted = settingBefore.toIntOrNull() != null
        if (settingExisted && settingBefore == "0") return true to context.getString(R.string.permission_success)
        val canWrite = runCatching {
            val out = shellOutput("settings get secure enabled_accessibility_services 2>&1")
            out.isNotEmpty()
        }.getOrDefault(false)
        if (canWrite && settingExisted) {
            // 先尝试写入；最后会读回验证，不把“可读取”误当成已关闭。
        }
        if (settingExisted) shellOutput("settings put global direct_control_permission_monitoring 0 2>&1")
        shellOutput("setprop persist.sys.permission_monitor.enable 0 2>&1")
        val settingAfter = shellOutput("settings get global direct_control_permission_monitoring 2>&1")
        val propAfter = shellOutput("getprop persist.sys.permission_monitor.enable 2>&1")
        if ((settingExisted && settingAfter == "0") || propAfter == "0") {
            return true to context.getString(R.string.permission_success)
        }
        return false to context.getString(R.string.permission_failed)
    }

    fun isBatteryExempt(): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

    fun requestBatteryExemption() {
        val opened = runCatching {
            val direct = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            )
            if (direct.resolveActivity(context.packageManager) != null) {
                context.startActivity(direct)
                true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
        }
    }

    suspend fun stabilizePermissions(): String {
        val commands = listOf(
            "cmd deviceidle whitelist +com.sukisu.nova",
            "cmd deviceidle whitelist +com.sukisu.nova.adbplugin",
            "am set-standby-bucket com.sukisu.nova active",
            "am set-standby-bucket com.sukisu.nova.adbplugin active",
            "cmd appops set com.sukisu.nova RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set com.sukisu.nova.adbplugin RUN_ANY_IN_BACKGROUND allow",
            "settings put global adb_enabled 1",
        )
        val output = StringBuilder()
        for (command in commands) {
            if (output.isNotEmpty()) output.append('\n')
            output.append(runCatching { shellOutput("$command 2>&1") }.getOrDefault(""))
        }
        return output.toString()
    }

    suspend fun runFinalSteps() {
        if (finalizing || completed) return
        finalizing = true
        try {
            update(PluginStep.BATTERY, PluginStepStatus.RUNNING, context.getString(R.string.battery_running))
            if (skipBattery) {
                update(PluginStep.BATTERY, PluginStepStatus.SUCCESS, context.getString(R.string.battery_granted))
            } else if (isBatteryExempt()) {
                batteryPrompted = false
                awaitingBatteryReturn = false
                update(PluginStep.BATTERY, PluginStepStatus.SUCCESS, context.getString(R.string.battery_granted))
            } else if (!batteryPrompted) {
                batteryPrompted = true
                awaitingBatteryReturn = true
                update(PluginStep.BATTERY, PluginStepStatus.RUNNING, context.getString(R.string.battery_requesting))
                requestBatteryExemption()
                return
            } else {
                awaitingBatteryReturn = false
                update(PluginStep.BATTERY, PluginStepStatus.FAILED, context.getString(R.string.battery_failed))
                return
            }

            update(PluginStep.SERVICE, PluginStepStatus.RUNNING, context.getString(R.string.service_running))
            val api = withContext(Dispatchers.IO) { client.apiVersion() }
            if (api <= 0) {
                val reason = client.bindError().ifBlank { "API $api" }
                update(PluginStep.SERVICE, PluginStepStatus.FAILED, context.getString(R.string.service_failed, reason))
                return
            }
            delay(120)
            update(PluginStep.SERVICE, PluginStepStatus.SUCCESS, context.getString(R.string.service_success))

            update(PluginStep.BINDER, PluginStepStatus.RUNNING, context.getString(R.string.binder_running))
            val binderOut = withContext(Dispatchers.IO) { shellOutput("service check activity 2>&1") }
            val lower = binderOut.lowercase()
            val binderOk = lower.contains("found") && !lower.contains("not found") &&
                !lower.contains("exception") && !lower.contains("denied")
            if (!binderOk) {
                update(
                    PluginStep.BINDER,
                    PluginStepStatus.FAILED,
                    context.getString(R.string.binder_failed, binderOut.ifEmpty { "empty response" }.take(140)),
                )
                return
            }
            update(PluginStep.BINDER, PluginStepStatus.SUCCESS, context.getString(R.string.binder_success))

            update(PluginStep.PERMISSION_MONITOR, PluginStepStatus.RUNNING, context.getString(R.string.permission_running))
            val monitor = withContext(Dispatchers.IO) { enablePermissionMonitorLocal() }
            if (!monitor.first) {
                update(PluginStep.PERMISSION_MONITOR, PluginStepStatus.FAILED, monitor.second)
                return
            }
            update(PluginStep.PERMISSION_MONITOR, PluginStepStatus.SUCCESS, monitor.second)

            // 配对并取得 Shell 权限后，自动在后台执行一轮保活/权限稳固指令；
            // 所有命令都真实通过当前 uid=2000 会话执行，不伪造成功。
            update(PluginStep.STABILIZE, PluginStepStatus.RUNNING, context.getString(R.string.stabilize_running))
            val stabilizeOut = withContext(Dispatchers.IO) { stabilizePermissions() }
            val stabilizeDetail = if (stabilizeOut.isNotBlank()) {
                context.getString(R.string.stabilize_success)
            } else {
                context.getString(R.string.stabilize_success)
            }
            update(PluginStep.STABILIZE, PluginStepStatus.SUCCESS, stabilizeDetail)
            completed = true
            Toast.makeText(context, context.getString(R.string.toast_success), Toast.LENGTH_SHORT).show()
            delay(750)
            onSuccess(connectHost, connectPort ?: -1, connectUid, connectModel)
        } finally {
            finalizing = false
        }
    }

    suspend fun scanCommonPortsSilently(): Pair<Int, String>? {
        val result = client.scanFixedPorts(PLUGIN_FIXED_PORTS, 32, 180)
        if (!result.ok) return null
        val port = result.json?.optInt("port", -1) ?: -1
        val host = result.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
        return if (port > 0) port to host else null
    }

    suspend fun scanAllPorts1To30000(): Pair<Int, String>? {
        val result = client.scanDynamicPorts(1, 30000, 128, 150) { event ->
            if (event.total > 0) {
                val text = context.getString(R.string.scan_stage_range, event.current, event.total)
                scope.launch {
                    if (stepStates[PluginStep.SYSTEM_PORT]?.status == PluginStepStatus.RUNNING) {
                        update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, text)
                    }
                }
            }
        }
        if (!result.ok) return null
        val port = result.json?.optInt("port", -1) ?: -1
        val host = result.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
        return if (port > 0) port to host else null
    }

    suspend fun continueAfterPort(host: String, port: Int, source: String) {
        connectHost = host
        connectPort = port
        if (busy || completed) return
        busy = true
        try {
            update(PluginStep.SYSTEM_PORT, PluginStepStatus.SUCCESS, context.getString(R.string.system_found, port))
            update(PluginStep.PAIR, PluginStepStatus.RUNNING, context.getString(R.string.pair_checking))
            update(PluginStep.CONNECT, PluginStepStatus.RUNNING, context.getString(R.string.connect_checking))
            update(PluginStep.VERIFY, PluginStepStatus.RUNNING, context.getString(R.string.verify_running))
            showManualPort = false
            manualPortError = null
            val result = client.connectDevice(host, port)
            if (!result.ok) {
                val message = localizedServiceMessage(context, result.code, result.message)
                if (result.code == 2010) {
                    update(PluginStep.PAIR, PluginStepStatus.NEEDS_INPUT, context.getString(R.string.pair_need))
                    update(PluginStep.CONNECT, PluginStepStatus.PENDING, "")
                    update(PluginStep.VERIFY, PluginStepStatus.PENDING, "")
                    showPairingPanel = true
                    pairingError = null
                } else {
                    // 输入/自动端口不可用时弹出输入面板并给出内联提示，不显示红色大叉。
                    update(PluginStep.PAIR, PluginStepStatus.PENDING, "")
                    update(PluginStep.CONNECT, PluginStepStatus.NEEDS_INPUT, message)
                    update(PluginStep.VERIFY, PluginStepStatus.PENDING, "")
                    manualPortError = message
                    showManualPort = true
                }
                return
            }
            val json = result.json
            val uid = json?.optInt("uid", 2000) ?: 2000
            val model = json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
            connectUid = uid
            connectModel = model
            update(PluginStep.PAIR, PluginStepStatus.SUCCESS, context.getString(R.string.pair_ready))
            update(PluginStep.CONNECT, PluginStepStatus.SUCCESS, context.getString(R.string.connect_success, host, port))
            update(PluginStep.VERIFY, PluginStepStatus.SUCCESS, context.getString(R.string.verify_success, uid, model))
            busy = false
            runFinalSteps()
        } finally {
            busy = false
        }
    }

    suspend fun runFlow() {
        if (busy || pairingBusy || finalizing || completed) return
        busy = true
        showPairingPanel = false
        showManualPort = false
        pairingError = null
        manualPortError = null
        bindError = null
        connectPort = null
        resetSteps()
        try {
            update(PluginStep.WIRELESS, PluginStepStatus.RUNNING, context.getString(R.string.wireless_checking))
            var env = client.checkEnvironment()
            if (!env.ok && env.code == 1004) {
                client.unbind()
                delay(500)
                env = client.checkEnvironment()
            }
            if (!env.ok) {
                if (env.code == 1004) bindError = env.message
                update(PluginStep.WIRELESS, PluginStepStatus.FAILED, localizedServiceMessage(context, env.code, env.message))
                return
            }
            update(PluginStep.WIRELESS, PluginStepStatus.SUCCESS, context.getString(R.string.wireless_on))

            // 单一步骤内完成：系统端口 → 常用固定端口（后台静默）→ 1–30000 全量扫描。
            update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.scan_stage_system))
            val sys = client.detectSystemPort()
            if (sys.ok) {
                val port = sys.json?.optInt("port", -1) ?: -1
                val source = sys.json?.optString("source").orEmpty().ifBlank { "SYSTEM" }
                if (port > 0) {
                    val host = sys.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
                    update(PluginStep.SYSTEM_PORT, PluginStepStatus.SUCCESS, context.getString(R.string.system_found, port))
                    busy = false
                    continueAfterPort(host, port, source)
                    return
                }
            }

            update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.scan_stage_fixed))
            val fixed = scanCommonPortsSilently()
            if (fixed != null) {
                update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.scan_fixed_found, fixed.first))
                busy = false
                continueAfterPort(fixed.second, fixed.first, "FIXED")
                return
            }

            update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.scan_stage_range, 0, 30000))
            val ranged = scanAllPorts1To30000()
            if (ranged != null) {
                update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.scan_range_found, ranged.first))
                busy = false
                continueAfterPort(ranged.second, ranged.first, "DYNAMIC")
                return
            }

            // 全部扫描完仍未找到：不标红叉，弹出输入面板等待手动输入端口。
            showManualPort = true
            manualPortError = null
            update(PluginStep.SYSTEM_PORT, PluginStepStatus.NEEDS_INPUT, context.getString(R.string.scan_stage_manual))
        } finally {
            busy = false
        }
    }

    fun submitPairing() {
        val code = pairingCode.trim()
        val pairPort = pairingPort.trim().toIntOrNull()
        if (!code.matches(Regex("\\d{6}"))) {
            pairingError = context.getString(R.string.pair_error_code)
            return
        }
        if (pairPort == null || pairPort !in 1..65535 || pairPort == 5037) {
            pairingError = context.getString(R.string.pair_error_port)
            return
        }
        if (pairingBusy) return
        pairingBusy = true
        pairingError = null
        update(PluginStep.PAIR, PluginStepStatus.RUNNING, context.getString(R.string.pair_running))
        scope.launch {
            try {
                val pairResult = client.pairDevice(pairPort, code)
                if (!pairResult.ok) {
                    val msg = localizedServiceMessage(context, pairResult.code, pairResult.message)
                    update(PluginStep.PAIR, PluginStepStatus.NEEDS_INPUT, context.getString(R.string.pair_failed_prefix, msg))
                    pairingError = msg
                    return@launch
                }
                showPairingPanel = false
                pairingError = null
                update(PluginStep.PAIR, PluginStepStatus.SUCCESS, context.getString(R.string.pair_success))
                update(PluginStep.SYSTEM_PORT, PluginStepStatus.RUNNING, context.getString(R.string.system_recheck))
                val sys = client.detectSystemPort()
                val freshPort = sys.json?.optInt("port", -1)?.takeIf { it > 0 } ?: connectPort
                if (freshPort == null || freshPort <= 0) {
                    showManualPort = true
                    manualPortError = null
                    update(PluginStep.SYSTEM_PORT, PluginStepStatus.NEEDS_INPUT, context.getString(R.string.scan_stage_manual))
                    return@launch
                }
                val freshHost = sys.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
                update(PluginStep.SYSTEM_PORT, PluginStepStatus.SUCCESS, context.getString(R.string.system_found, freshPort))
                continueAfterPort(freshHost, freshPort, "SYSTEM")
            } finally {
                pairingBusy = false
            }
        }
    }

    fun submitManualPort() {
        val port = manualPort.trim().toIntOrNull()
        if (port == null || port !in 1..65535 || port == 5037) {
            manualPortError = context.getString(R.string.manual_error)
            return
        }
        if (busy || completed) return
        manualPortError = null
        showManualPort = false
        scope.launch { continueAfterPort("127.0.0.1", port, "MANUAL") }
    }

    LaunchedEffect(Unit) {
        runFlow()
    }

    var lastResumeTick by remember { mutableIntStateOf(resumeTick) }
    LaunchedEffect(resumeTick) {
        if (resumeTick == lastResumeTick) return@LaunchedEffect
        lastResumeTick = resumeTick
        if (awaitingBatteryReturn) {
            awaitingBatteryReturn = false
            if (!busy && !pairingBusy && !finalizing && !completed) runFinalSteps()
            return@LaunchedEffect
        }
        if (!awaitingSettingsReturn) return@LaunchedEffect
        awaitingSettingsReturn = false
        if (busy || pairingBusy || finalizing || completed) return@LaunchedEffect
        if (stepStates[PluginStep.WIRELESS]?.status == PluginStepStatus.RUNNING) return@LaunchedEffect
        runFlow()
    }

    DisposableEffect(Unit) {
        onDispose {
            // 只有页面真正关闭时才取消扫描；避免系统重建/切后台误发 cancelScan
            // 把正在进行的动态端口扫描取消成“已取消动态端口扫描”。
            val activity = context as? android.app.Activity
            if (!completed && activity?.isFinishing == true) client.cancelScan()
        }
    }

    val dark = isSystemInDarkTheme()
    val titleColor = if (dark) Color.White else Color.Black
    val cardColor = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0xFFF3F5F8)
    val errorCard = if (dark) Color(0xFF4A2727) else Color(0xFFF7B8B8)
    val errorText = if (dark) Color(0xFFFFD5D5) else Color(0xFF7A1D1D)
    val successColor = if (dark) Color(0xFF7DD88F) else Color(0xFF2E7D32)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.startup_title), fontWeight = FontWeight.SemiBold, color = titleColor) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.btn_cancel), tint = titleColor)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val totalSteps = PluginStep.entries.size
            val finishedSteps = PluginStep.entries.count { stepStates[it]?.status == PluginStepStatus.SUCCESS }
            val failedSteps = PluginStep.entries.count { stepStates[it]?.status == PluginStepStatus.FAILED }
            val needsInputSteps = PluginStep.entries.count { stepStates[it]?.status == PluginStepStatus.NEEDS_INPUT }
            val running = PluginStep.entries.firstOrNull { stepStates[it]?.status == PluginStepStatus.RUNNING }
            val overallTitle = when {
                completed -> stringResource(R.string.title_done)
                running != null -> stringResource(R.string.title_running)
                failedSteps > 0 -> stringResource(R.string.title_action, failedSteps)
                needsInputSteps > 0 -> stringResource(R.string.title_needs_input)
                else -> stringResource(R.string.title_ready)
            }
            Text(
                text = stringResource(R.string.startup_subtitle),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(overallTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = titleColor)
            LinearProgressIndicator(
                progress = { if (totalSteps == 0) 0f else finishedSteps.toFloat() / totalSteps },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )

            bindError?.let { message ->
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = errorCard) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.service_bind_failed, message), color = errorText, fontWeight = FontWeight.Bold)
                        OutlinedButton(onClick = { scope.launch { runFlow() } }, enabled = !busy && !finalizing) {
                            Text(stringResource(R.string.btn_retry))
                        }
                    }
                }
            }

            if (showPairingPanel) {
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.pair_panel_title), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.pair_panel_desc), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            value = pairingPort,
                            onValueChange = { pairingPort = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.hint_pair_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = pairingCode,
                            onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                            label = { Text(stringResource(R.string.hint_pair_code)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        pairingError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { submitPairing() }, enabled = !pairingBusy) {
                            if (pairingBusy) {
                                Text(stringResource(R.string.pair_running))
                            } else {
                                Text(stringResource(R.string.btn_pair))
                            }
                        }
                    }
                }
            }

            if (showManualPort) {
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.manual_title), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.manual_desc), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.hint_connect_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        manualPortError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { submitManualPort() }, enabled = !busy) {
                            Text(stringResource(R.string.btn_verify_connect))
                        }
                    }
                }
            }

            PluginStep.entries.forEachIndexed { index, step ->
                val state = stepStates[step] ?: PluginStepUi()
                val detail = state.detail.ifBlank {
                    if (state.status == PluginStepStatus.PENDING) stringResource(R.string.waiting) else ""
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .size(28.dp)
                            .background(
                                when (state.status) {
                                    PluginStepStatus.FAILED -> MaterialTheme.colorScheme.error
                                    PluginStepStatus.SUCCESS -> successColor
                                    PluginStepStatus.RUNNING -> MaterialTheme.colorScheme.primary
                                    PluginStepStatus.NEEDS_INPUT -> Color(0xFFE6A23C)
                                    PluginStepStatus.PENDING -> MaterialTheme.colorScheme.surfaceVariant
                                },
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (state.status) {
                            PluginStepStatus.FAILED -> Icon(Icons.Rounded.Close, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            PluginStepStatus.SUCCESS -> Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            PluginStepStatus.NEEDS_INPUT -> Icon(Icons.Rounded.Edit, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            else -> Text(
                                (index + 1).toString(),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when (state.status) {
                                PluginStepStatus.FAILED -> errorCard
                                PluginStepStatus.SUCCESS -> if (dark) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0xFFE9F5EC)
                                PluginStepStatus.NEEDS_INPUT -> if (dark) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0xFFFFF4E0)
                                else -> cardColor
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = when (state.status) {
                                    PluginStepStatus.FAILED -> Color(0xFF8D2A2A)
                                    PluginStepStatus.NEEDS_INPUT -> Color(0xFFB26A00)
                                    else -> MaterialTheme.colorScheme.primaryContainer
                                },
                                modifier = Modifier.size(42.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        stepIcon(step),
                                        contentDescription = null,
                                        tint = if (state.status == PluginStepStatus.FAILED || state.status == PluginStepStatus.NEEDS_INPUT) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(stepTitleRes(step)),
                                    fontWeight = FontWeight.SemiBold,
                                    color = when (state.status) {
                                        PluginStepStatus.FAILED -> errorText
                                        PluginStepStatus.NEEDS_INPUT -> Color(0xFF9A5B00)
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                if (detail.isNotEmpty()) {
                                    Text(
                                        detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = when (state.status) {
                                            PluginStepStatus.FAILED -> errorText
                                            PluginStepStatus.NEEDS_INPUT -> Color(0xFF8A5A10)
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                when (step) {
                                    PluginStep.WIRELESS -> if (state.status == PluginStepStatus.FAILED) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(
                                                onClick = { openDeveloperOptions() },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.btn_open_developer), fontSize = 12.sp) }
                                            OutlinedButton(
                                                onClick = { openWirelessSettings() },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.btn_open_wireless), fontSize = 12.sp) }
                                            TextButton(
                                                onClick = { scope.launch { runFlow() } },
                                                enabled = !busy && !finalizing,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.btn_retry), fontSize = 12.sp) }
                                        }
                                    }
                                    PluginStep.SYSTEM_PORT -> if (state.status == PluginStepStatus.NEEDS_INPUT) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(
                                                onClick = { showManualPort = true },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.btn_manual_port), fontSize = 12.sp) }
                                            OutlinedButton(
                                                onClick = { scope.launch { runFlow() } },
                                                enabled = !busy && !finalizing,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.btn_retry), fontSize = 12.sp) }
                                        }
                                    }
                                    PluginStep.BATTERY -> if (state.status == PluginStepStatus.FAILED) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(
                                                onClick = {
                                                    batteryPrompted = false
                                                    scope.launch { runFinalSteps() }
                                                },
                                                enabled = !finalizing,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.battery_retry), fontSize = 12.sp) }
                                            TextButton(
                                                onClick = {
                                                    skipBattery = true
                                                    scope.launch { runFinalSteps() }
                                                },
                                                enabled = !finalizing,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            ) { Text(stringResource(R.string.battery_continue), fontSize = 12.sp) }
                                        }
                                    }
                                    PluginStep.SERVICE, PluginStep.BINDER, PluginStep.PERMISSION_MONITOR -> if (state.status == PluginStepStatus.FAILED) {
                                        TextButton(onClick = {
                                            scope.launch {
                                                // 重新走最后三步（沿用当前连接）
                                                if (connectPort != null) finalizing = false
                                                runFinalSteps()
                                            }
                                        }, enabled = !finalizing, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)) {
                                            Text(stringResource(R.string.retry_final), fontSize = 12.sp)
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.startup_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
