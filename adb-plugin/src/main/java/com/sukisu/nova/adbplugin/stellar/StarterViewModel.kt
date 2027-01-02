/*
 * Adapted from Stellar (https://github.com/roro2239/Stellar), MPL-2.0.
 * Modified for Saltfish Shell: drives the plugin's Stellar ADB / Root activation
 * and starts the embedded Stellar server inside the Saltfish main APK.
 */
package com.sukisu.nova.adbplugin.stellar

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sukisu.nova.adbplugin.AdbPairingService
import com.sukisu.nova.adbplugin.PairingCodeAccessibilityService
import com.sukisu.nova.adbplugin.PluginLocalClient
import com.sukisu.nova.adbplugin.R
import com.sukisu.nova.stellaradb.AdbMdns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

internal class StarterViewModel(
    private val context: Context,
    private val isRoot: Boolean,
    private val host: String?,
    private val port: Int,
    private val hasSecureSettings: Boolean = false,
    private val onActivated: (StarterActivation) -> Unit = {},
) : ViewModel() {

    companion object {
        private const val TAG = "SaltfishStarter"
        private const val MAIN_PACKAGE = "com.sukisu.nova"
        private const val MAIN_SERVER_CLASS = "roro.stellar.server.StellarService"
    }

    private val client = PluginLocalClient(context)

    val canWriteSecureSettings: Boolean =
        hasSecureSettings ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun canEnableWirelessDebuggingDirectly(): Boolean = canWriteSecureSettings && isWifiConnected()

    private fun isWifiConnected(): Boolean {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return connectivityManager.allNetworks.any { network ->
            connectivityManager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private val _steps = MutableStateFlow<List<StepData>>(emptyList())
    val steps: StateFlow<List<StepData>> = _steps.asStateFlow()

    private val _currentStepIndex = MutableStateFlow(0)
    val currentStepIndex: StateFlow<Int> = _currentStepIndex.asStateFlow()

    private val _isCompleted = MutableStateFlow(false)
    val isCompleted: StateFlow<Boolean> = _isCompleted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _command = MutableStateFlow("")
    val command: StateFlow<String> = _command.asStateFlow()

    private val _hasNotificationPermission = MutableStateFlow(
        if (StellarBuildUtils.atLeast33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        }
    )
    val hasNotificationPermission: StateFlow<Boolean> = _hasNotificationPermission.asStateFlow()

    private val _hasLocalNetworkPermission = MutableStateFlow(StellarLocalNetwork.hasAccess(context))
    val hasLocalNetworkPermission: StateFlow<Boolean> = _hasLocalNetworkPermission.asStateFlow()

    private val _outputLines = MutableStateFlow<List<String>>(emptyList())
    val outputLines: StateFlow<List<String>> = _outputLines.asStateFlow()

    private enum class PairingPhase { NONE, ENABLE_WIRELESS, PAIRING }
    private var pairingPhase = PairingPhase.NONE
    private var waitingForLocalNetwork = false
    private var detectedPort: Int = 0
    private var connectedHost: String = "127.0.0.1"
    private var connectedUid: Int = 2000
    private var connectedModel: String = Build.MODEL
    private val activationSent = AtomicBoolean(false)

    init {
        initializeSteps()
        if (isRoot) {
            if (needsLocalNetworkPermission()) waitingForLocalNetwork = true else startRoot()
        } else {
            if (needsLocalNetworkPermission()) waitingForLocalNetwork = true else startDetection()
        }
    }

    override fun onCleared() {
        super.onCleared()
        client.unbind()
    }

    fun needsLocalNetworkPermission(): Boolean = !isRoot && !StellarLocalNetwork.hasAccess(context)

    fun isRootMode(): Boolean = isRoot

    fun setLocalNetworkPermission(granted: Boolean) {
        _hasLocalNetworkPermission.value = granted
        if (granted) {
            if (waitingForLocalNetwork) {
                waitingForLocalNetwork = false
                startProcess()
            }
            return
        }
        waitingForLocalNetwork = false
        viewModelScope.launch {
            val message = context.getString(R.string.need_local_network_permission)
            updateStep(0, StepStatus.ERROR, message, needsUserAction = true)
            _errorMessage.value = message
        }
    }

    private fun initializeSteps() {
        _steps.value = if (isRoot) {
            listOf(
                StepData(context.getString(R.string.check_root_permission), Icons.Filled.Security, StepStatus.PENDING, context.getString(R.string.waiting_check)),
                StepData(context.getString(R.string.check_existing_service), Icons.Filled.Search, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_service_process), Icons.Filled.RocketLaunch, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.wait_binder_response), Icons.Filled.Sync, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_complete), Icons.Filled.CheckCircle, StepStatus.PENDING, context.getString(R.string.waiting_complete)),
            )
        } else {
            listOf(
                StepData(context.getString(R.string.detect_adb_port), Icons.Filled.Wifi, StepStatus.PENDING, context.getString(R.string.waiting_detect)),
                StepData(context.getString(R.string.detect_pairing_status), Icons.Filled.VpnKey, StepStatus.PENDING, context.getString(R.string.waiting_detect)),
                StepData(context.getString(R.string.connect_adb_service), Icons.Filled.Cable, StepStatus.PENDING, context.getString(R.string.waiting_connect)),
                StepData(context.getString(R.string.verify_connection), Icons.Filled.VerifiedUser, StepStatus.PENDING, context.getString(R.string.waiting_verify)),
                StepData(context.getString(R.string.check_existing_service), Icons.Filled.Search, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_service_process), Icons.Filled.RocketLaunch, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.wait_binder_response), Icons.Filled.Sync, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_complete), Icons.Filled.CheckCircle, StepStatus.PENDING, context.getString(R.string.waiting_complete)),
            )
        }
    }

    private fun updateStep(index: Int, status: StepStatus, description: String, needsUserAction: Boolean = false) {
        viewModelScope.launch {
            if (status == StepStatus.RUNNING || status == StepStatus.COMPLETED) delay(120.milliseconds)
            val currentSteps = _steps.value.toMutableList()
            if (index in currentSteps.indices) {
                currentSteps[index] = currentSteps[index].copy(
                    status = status,
                    description = description,
                    needsUserAction = needsUserAction,
                )
                _steps.value = currentSteps
                if (status == StepStatus.RUNNING) _currentStepIndex.value = index
            }
        }
    }

    private fun setStepImmediate(index: Int, status: StepStatus, description: String) {
        val currentSteps = _steps.value.toMutableList()
        if (index in currentSteps.indices) {
            currentSteps[index] = currentSteps[index].copy(status = status, description = description)
            _steps.value = currentSteps
            if (status == StepStatus.RUNNING) _currentStepIndex.value = index
        }
    }

    private fun insertStep(afterIndex: Int, step: StepData) {
        val currentSteps = _steps.value.toMutableList()
        if (afterIndex in -1 until currentSteps.size) {
            currentSteps.add(afterIndex + 1, step)
            _steps.value = currentSteps
        }
    }

    private fun addOutputLine(line: String) {
        if (line.isBlank()) return
        viewModelScope.launch { _outputLines.value = (_outputLines.value + line).takeLast(80) }
    }

    fun setNotificationPermission(granted: Boolean) {
        _hasNotificationPermission.value = granted
        if (granted) {
            val currentSteps = _steps.value
            val notificationStepIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.grant_notification_permission) }
            if (notificationStepIndex >= 0) {
                updateStep(notificationStepIndex, StepStatus.COMPLETED, context.getString(R.string.notification_permission_granted))
                val nextIndex = notificationStepIndex + 1
                if (nextIndex < currentSteps.size) {
                    updateStep(nextIndex, StepStatus.RUNNING, currentSteps[nextIndex].description, true)
                }
            }
            if (!needsLocalNetworkPermission()) startPairingService()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun startPairingService() {
        // 若用户已开启插件无障碍服务，系统配对弹窗出现时自动读取配对码并提交；
        // 未开启时仍走 Stellar 原版通知 RemoteInput 输入配对码，互不冲突。
        PairingCodeAccessibilityService.setCaptureActive(context, true)
        val intent = AdbPairingService.startIntent(context, autoCapture = true)
        try {
            ContextCompat.startForegroundService(context, intent)
            Log.i(TAG, "AdbPairingService started")
        } catch (e: Throwable) {
            Log.e(TAG, "启动前台配对服务失败", e)
            addOutputLine("错误：无法启动配对服务：${e.message}")
        }
    }

    fun enableWirelessDebugging() {
        viewModelScope.launch(Dispatchers.IO) {
            val stepIndex = _steps.value.indexOfFirst {
                it.title == context.getString(R.string.enable_wireless_debugging)
            }.let { if (it >= 0) it else _currentStepIndex.value }
            try {
                val cr = context.contentResolver
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                launch(Dispatchers.Main) {
                    updateStep(stepIndex, StepStatus.COMPLETED, context.getString(R.string.already_enabled_continue))
                    delay(800.milliseconds)
                    continueAfterSetup()
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Enable wireless debugging failed", e)
                launch(Dispatchers.Main) { setError(e, stepIndex) }
            }
        }
    }

    fun continueAfterSetup() {
        viewModelScope.launch {
            _outputLines.value = emptyList()
            _errorMessage.value = null
            _isCompleted.value = false
            pairingPhase = PairingPhase.NONE
            initializeSteps()
            delay(300.milliseconds)
            startProcess()
        }
    }

    fun retry() {
        viewModelScope.launch {
            _outputLines.value = emptyList()
            _errorMessage.value = null
            _isCompleted.value = false
            activationSent.set(false)
            initializeSteps()
            delay(300.milliseconds)
            startProcess()
        }
    }

    private fun startProcess() {
        if (isRoot) startRoot() else startDetection()
    }

    private fun setSuccess() {
        viewModelScope.launch {
            val steps = _steps.value
            val lastIndex = steps.lastIndex
            steps.forEachIndexed { index, step ->
                if (step.status != StepStatus.COMPLETED && step.status != StepStatus.WARNING) {
                    updateStep(index, StepStatus.COMPLETED, if (index == lastIndex) context.getString(R.string.service_started_successfully) else context.getString(R.string.completed))
                }
            }
            _isCompleted.value = true
            if (activationSent.compareAndSet(false, true)) {
                onActivated(
                    StarterActivation(
                        uid = connectedUid,
                        host = connectedHost,
                        port = if (isRoot) -1 else detectedPort,
                        model = connectedModel,
                        permanent = isRoot,
                    )
                )
            }
        }
    }

    private fun setError(error: Throwable, stepIndex: Int) {
        viewModelScope.launch {
            updateStep(stepIndex, StepStatus.ERROR, error.message ?: context.getString(R.string.execution_failed))
            _errorMessage.value = error.message ?: context.getString(R.string.unknown_error)
        }
    }

    // ---- Wireless flow: Stellar mDNS + AdbPairingClient via AdbPluginService ----

    private fun startDetection() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.ensureBoundSync() }
            launch(Dispatchers.Main) {
                updateStep(0, StepStatus.RUNNING, context.getString(R.string.detecting_adb_port))
            }

            if (port in 1..65535) {
                detectedPort = port
                launch(Dispatchers.Main) {
                    updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, port))
                    updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                    delay(300.milliseconds)
                    startAdbSteps()
                }
                return@launch
            }

            val result = client.detectSystemPort { event ->
                if (event.message.isNotBlank()) addOutputLine(event.message)
            }
            if (result.ok) {
                val json = result.json
                val foundPort = json?.optInt("port", -1) ?: -1
                val needsPairing = json?.optBoolean("needsPairing", false) ?: false
                if (foundPort in 1..65535) {
                    detectedPort = foundPort
                    launch(Dispatchers.Main) {
                        updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, foundPort))
                        if (needsPairing) {
                            updateStep(1, StepStatus.WARNING, context.getString(R.string.need_pairing))
                            delay(300.milliseconds)
                            showPairingSteps()
                        } else {
                            updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                            delay(300.milliseconds)
                            startAdbSteps()
                        }
                    }
                    return@launch
                }
            }
            addOutputLine(result.message)

            // Stellar 原版 StarterScreen 在主线程/前台进程直接运行 AdbMdns。
            // 插件服务里的 mDNS 若被 ROM 拦截，这里用同一份 AdbMdns 在激活页
            // 进程再直接发现一次，并在发现后立刻用 Stellar AdbClient 校验。
            if (result.code == 2002) {
                val mdnsPort = discoverMdnsInUiProcess()
                if (mdnsPort in 1..65535) {
                    addOutputLine("激活页 mDNS 发现 ADB 端口：$mdnsPort")
                    val connected = client.connectDevice("127.0.0.1", mdnsPort) { event ->
                        if (event.message.isNotBlank()) addOutputLine(event.message)
                    }
                    if (connected.ok) {
                        val json = connected.json
                        connectedHost = json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
                        detectedPort = json?.optInt("port", mdnsPort) ?: mdnsPort
                        connectedUid = json?.optInt("uid", 2000) ?: 2000
                        connectedModel = json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                        addOutputLine("connected $connectedHost:$detectedPort uid=$connectedUid")
                        launch(Dispatchers.Main) {
                            updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, detectedPort))
                            updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                            val connectIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                            if (connectIndex >= 0) updateStep(connectIndex, StepStatus.COMPLETED, context.getString(R.string.connection_success))
                            val verifyIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.verify_connection) }
                            if (verifyIndex >= 0) updateStep(verifyIndex, StepStatus.COMPLETED, context.getString(R.string.verification_passed) + " (uid=$connectedUid)")
                            delay(300.milliseconds)
                            startServiceSteps()
                        }
                        return@launch
                    }
                    if (connected.code == 2010) {
                        launch(Dispatchers.Main) {
                            updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, mdnsPort))
                            updateStep(1, StepStatus.WARNING, context.getString(R.string.need_pairing))
                            delay(300.milliseconds)
                            showPairingSteps()
                        }
                        return@launch
                    }
                    addOutputLine("连接 mDNS 发现的端口失败：${connected.message}")
                }
            }

            launch(Dispatchers.Main) {
                updateStep(0, StepStatus.WARNING, result.message.ifBlank { context.getString(R.string.no_port_detected) })
                delay(300.milliseconds)
                showEnableWirelessAdbStep()
            }
        }
    }

    private suspend fun discoverMdnsInUiProcess(timeoutMs: Long = 8_000L): Int {
        val deferred = CompletableDeferred<Int>()
        val mdns = runCatching {
            AdbMdns(
                context = context.applicationContext,
                serviceType = AdbMdns.TLS_CONNECT,
                observer = { port -> if (port > 0) deferred.complete(port) },
                maxRefreshCount = 16,
            )
        }.getOrNull() ?: return -1
        withContext(Dispatchers.Main) {
            runCatching { mdns.start() }.onFailure { deferred.complete(-1) }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: -1
        } finally {
            withContext(Dispatchers.Main) { runCatching { mdns.destroy() } }
        }
    }

    private fun showEnableWirelessAdbStep() {
        pairingPhase = PairingPhase.ENABLE_WIRELESS
        insertStep(0, StepData(
            title = context.getString(R.string.enable_wireless_debugging),
            icon = Icons.Filled.WifiOff,
            status = StepStatus.RUNNING,
            description = context.getString(R.string.enable_wireless_debugging_hint),
            needsUserAction = true,
        ))
        _currentStepIndex.value = 1
    }

    private fun showPairingSteps() {
        pairingPhase = PairingPhase.PAIRING
        val hasPermission = _hasNotificationPermission.value
        insertStep(1, StepData(
            title = context.getString(R.string.grant_notification_permission),
            icon = Icons.Filled.Notifications,
            status = if (hasPermission) StepStatus.COMPLETED else StepStatus.RUNNING,
            description = if (hasPermission) context.getString(R.string.notification_permission_granted) else context.getString(R.string.notification_permission_required),
            needsUserAction = !hasPermission,
        ))
        insertStep(2, StepData(
            title = context.getString(R.string.wireless_debugging_pairing),
            icon = Icons.Filled.QrCode,
            status = if (hasPermission) StepStatus.RUNNING else StepStatus.PENDING,
            description = context.getString(R.string.pairing_instruction),
            needsUserAction = hasPermission,
        ))
        _currentStepIndex.value = if (hasPermission) 2 else 1
        if (hasPermission && !needsLocalNetworkPermission()) startPairingService()
    }

    private fun startAdbSteps() {
        viewModelScope.launch(Dispatchers.IO) {
            val connectIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
            if (connectIndex >= 0) updateStep(connectIndex, StepStatus.RUNNING, context.getString(R.string.connecting_ellipsis))
            val targetHost = host?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
            addOutputLine("Connecting to $targetHost:$detectedPort...")
            val result = client.connectDevice(targetHost, detectedPort) { event ->
                if (event.message.isNotBlank()) addOutputLine(event.message)
            }
            if (result.ok) {
                val json = result.json
                connectedHost = json?.optString("host").orEmpty().ifBlank { targetHost }
                val actualPort = json?.optInt("port", detectedPort) ?: detectedPort
                detectedPort = actualPort
                connectedUid = json?.optInt("uid", 2000) ?: 2000
                connectedModel = json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                addOutputLine("connected $connectedHost:$actualPort uid=$connectedUid")
                launch(Dispatchers.Main) {
                    updateStep(connectIndex, StepStatus.COMPLETED, context.getString(R.string.connection_success))
                    val verifyIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.verify_connection) }
                    if (verifyIndex >= 0) updateStep(verifyIndex, StepStatus.COMPLETED, context.getString(R.string.verification_passed) + " (uid=$connectedUid)")
                    delay(300.milliseconds)
                    startServiceSteps()
                }
            } else {
                val msg = result.message.ifBlank { context.getString(R.string.execution_failed) }
                addOutputLine("错误：$msg")
                launch(Dispatchers.Main) {
                    val idx = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                    setError(Exception(msg), if (idx >= 0) idx else 2)
                }
            }
        }
    }

    private fun startServiceSteps() {
        viewModelScope.launch(Dispatchers.IO) {
            val checkIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.check_existing_service) }
            if (checkIndex >= 0) updateStep(checkIndex, StepStatus.RUNNING, context.getString(R.string.checking_ellipsis))
            val check = client.executeCommand("(pidof stellar_server 2>/dev/null || pidof saltfish_stellar_server 2>/dev/null || true)")
            val existing = check.ok && check.json?.optString("stdout").orEmpty().trim().isNotEmpty()
            addOutputLine(if (existing) "检查现有服务：已运行" else "检查现有服务：未运行")
            launch(Dispatchers.Main) {
                if (checkIndex >= 0) updateStep(checkIndex, StepStatus.COMPLETED, if (existing) context.getString(R.string.completed) else context.getString(R.string.completed))
            }

            if (!existing) {
                val startIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.start_service_process) }
                if (startIndex >= 0) updateStep(startIndex, StepStatus.RUNNING, context.getString(R.string.starting_ellipsis))
                val startResult = runCatching { startEmbeddedServerViaAdb() }
                    .getOrElse { CmdResult(false, null, it.message ?: "启动失败") }
                val stdout = startResult.json?.optString("stdout").orEmpty()
                val stderr = startResult.json?.optString("stderr").orEmpty()
                if (stdout.isNotBlank()) addOutputLine(stdout)
                if (stderr.isNotBlank()) addOutputLine(stderr)
                if (!startResult.ok) addOutputLine("错误：${startResult.message}")
            } else {
                val startIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.start_service_process) }
                if (startIndex >= 0) updateStep(startIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
            }

            launch(Dispatchers.Main) { waitForService() }
        }
    }

    private data class CmdResult(val ok: Boolean, val json: JSONObject?, val message: String)

    private suspend fun startEmbeddedServerViaAdb(): CmdResult {
        val pm = context.packageManager
        val mainInfo = runCatching { pm.getApplicationInfo(MAIN_PACKAGE, 0) }.getOrNull()
            ?: return CmdResult(false, null, "无法获取主应用 $MAIN_PACKAGE 信息")
        val apk = mainInfo.sourceDir
        val nativeLib = File(mainInfo.nativeLibraryDir, "libstellar.so")
        val command = if (nativeLib.isFile) {
            "chmod 755 '${nativeLib.absolutePath}' 2>/dev/null; '${nativeLib.absolutePath}' --apk='$apk' 2>&1"
        } else {
            "export CLASSPATH='$apk'; app_process /system/bin --nice-name=stellar_server $MAIN_SERVER_CLASS 2>&1"
        }
        _command.value = command
        addOutputLine("$ $command")
        val r = client.executeCommand(command)
        return CmdResult(r.ok, r.json, r.message)
    }

    private fun waitForService() {
        viewModelScope.launch(Dispatchers.IO) {
            val binderIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.wait_binder_response) }
            if (binderIndex >= 0) updateStep(binderIndex, StepStatus.RUNNING, context.getString(R.string.waiting_response))
            var running = false
            var pidText = ""
            repeat(40) {
                delay(300.milliseconds)
                val r = client.executeCommand("pidof stellar_server 2>/dev/null || pidof saltfish_stellar_server 2>/dev/null || true")
                pidText = r.json?.optString("stdout").orEmpty().trim()
                if (r.ok && pidText.isNotEmpty()) {
                    running = true
                    return@repeat
                }
            }
            launch(Dispatchers.Main) {
                if (running) {
                    addOutputLine("stellar_server 进程号为 $pidText")
                    if (binderIndex >= 0) updateStep(binderIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
                    delay(400.milliseconds)
                    setSuccess()
                } else {
                    val err = _outputLines.value.lastOrNull { it.contains("错误") }
                        ?: context.getString(R.string.error_wait_service_timeout)
                    setError(Exception(err), if (binderIndex >= 0) binderIndex else _currentStepIndex.value)
                }
            }
        }
    }

    // ---- Root flow: su is requested by the plugin process itself, then the
    // plugin starts the embedded Stellar server and reports back to main app ----

    private fun startRoot() {
        viewModelScope.launch(Dispatchers.IO) {
            setStepImmediate(0, StepStatus.RUNNING, context.getString(R.string.checking_root_permission))
            addOutputLine("Root 权限仅向插件「咸鱼 ADB 服务插件」申请，主应用无需 Root")
            val result = PluginRootActivation.activate(context)
            if (!result.ok) {
                addOutputLine("错误：${result.summary}")
                withContext(Dispatchers.Main) { setError(Exception(result.summary), 0) }
                return@launch
            }
            connectedUid = 0
            connectedHost = "127.0.0.1"
            connectedModel = Build.MODEL
            addOutputLine(result.summary)
            addOutputLine("$ ${context.getString(R.string.start_service_process)} ✓")
            withContext(Dispatchers.Main) {
                val completed = _steps.value.mapIndexed { index, step ->
                    val desc = when (index) {
                        0 -> context.getString(R.string.root_permission_acquired)
                        3 -> context.getString(R.string.completed)
                        4 -> context.getString(R.string.service_started_successfully)
                        else -> context.getString(R.string.completed)
                    }
                    step.copy(status = StepStatus.COMPLETED, description = desc, needsUserAction = false)
                }
                _steps.value = completed
                _currentStepIndex.value = completed.lastIndex
                _isCompleted.value = true
                if (activationSent.compareAndSet(false, true)) {
                    onActivated(StarterActivation(0, connectedHost, -1, connectedModel, result.permanent))
                }
            }
        }
    }
}

internal class StarterViewModelFactory(
    private val context: Context,
    private val isRoot: Boolean,
    private val host: String?,
    private val port: Int,
    private val hasSecureSettings: Boolean = false,
    private val onActivated: (StarterActivation) -> Unit = {},
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return StarterViewModel(context, isRoot, host, port, hasSecureSettings, onActivated) as T
    }
}
