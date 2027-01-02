package com.sukisu.nova.adbplugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

data class PluginEvent(
    val stage: String = "",
    val message: String = "",
    val current: Int = 0,
    val total: Int = 0,
    val port: Int? = null,
    val source: String? = null,
    val outputLine: String? = null,
)

data class PluginCallResult(
    val ok: Boolean,
    val json: JSONObject? = null,
    val code: Int = 0,
    val message: String = "",
)

data class PluginInstallReport(
    val installed: Boolean,
    val versionCode: Long = 0L,
    val versionName: String = "",
    val apiVersion: Int = 0,
    val compatible: Boolean = false,
    val errorCode: Int = 0,
    val message: String = "",
)

/**
 * 主应用侧的「咸鱼 ADB 服务插件」管理器。
 * 负责插件安装/版本/API 检测、下载校验、系统安装器、AIDL 绑定与调用。
 */
object AdbPluginManager {
    const val PLUGIN_PACKAGE = "com.sukisu.nova.adbplugin"
    const val PLUGIN_SERVICE = "com.sukisu.nova.adbplugin.AdbPluginService"
    const val PLUGIN_SERVICE_COMPAT = "com.sukisu.nova.adbplugin.AdbPluginCompatService"
    const val API_VERSION = 1
    const val MIN_PLUGIN_VERSION_CODE = 10113L
    const val PLUGIN_VERSION_NAME = "1.1.13"

    // 发布时由脚本填充为实际 APK 的 SHA-256、大小和下载地址。
    const val PLUGIN_DOWNLOAD_URL = "https://aka.doubaocdn.com/s/vHHvasSTZs"
    const val PLUGIN_SHA256 = "4bd2705abddf697b666c1bd9f1fced18ba0197bb098e0ca01968e54f522b552e"
    const val PLUGIN_SIZE_BYTES = 42819546L

    private const val TAG = "AdbPluginManager"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var service: IAdbPlugin? = null

    @Volatile
    private var bound = false

    @Volatile
    private var lastBindError: String = ""

    private val bindLock = Any()
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IAdbPlugin.Stub.asInterface(binder)
            bound = true
            Log.i(TAG, "plugin service connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            Log.w(TAG, "plugin service disconnected")
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            bound = false
            Log.w(TAG, "plugin binding died")
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireContext(): Context = appContext ?: ksuApp.applicationContext.also { appContext = it }

    fun installedPackageInfo(): PackageInfo? = runCatching {
        val pm = requireContext().packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(PLUGIN_PACKAGE, 0)
        }
    }.getOrNull()

    private fun PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    fun installedVersionCode(): Long = installedPackageInfo()?.longVersionCodeCompat() ?: -1L

    fun isInstalled(): Boolean = installedPackageInfo() != null

    /** 实时读取已安装插件的 versionName；未安装时返回占位文案，绝不使用写死版本号。 */
    fun installedVersionName(fallback: String = "未安装"): String =
        installedPackageInfo()?.versionName?.takeIf { it.isNotBlank() } ?: fallback

    /** 版本兼容的快速检查（不绑定 Service）。 */
    fun quickCompatibilityError(): Int = when {
        !isInstalled() -> 1001
        installedVersionCode() < MIN_PLUGIN_VERSION_CODE -> 1002
        else -> 0
    }

    /** 完整检测：安装、版本、绑定、apiVersion。 */
    suspend fun inspectPlugin(forceRebind: Boolean = false): PluginInstallReport = withContext(Dispatchers.IO) {
        val info = installedPackageInfo()
            ?: return@withContext PluginInstallReport(false, errorCode = 1001, message = "需要安装咸鱼 ADB 服务插件")
        val versionCode = info.longVersionCodeCompat()
        val versionName = info.versionName.orEmpty()
        if (versionCode < MIN_PLUGIN_VERSION_CODE) {
            return@withContext PluginInstallReport(
                installed = true,
                versionCode = versionCode,
                versionName = versionName,
                errorCode = 1002,
                message = "检测到插件版本过低，需要更新",
            )
        }
        if (forceRebind) unbind()
        val boundOk = ensureBoundSync(9000L)
        if (!boundOk) {
            return@withContext PluginInstallReport(
                installed = true,
                versionCode = versionCode,
                versionName = versionName,
                errorCode = 1004,
                message = "插件 Service 绑定失败" + lastBindError.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty(),
            )
        }
        val api = runCatching { service?.apiVersion ?: -1 }.getOrDefault(-1)
        if (api != API_VERSION) {
            return@withContext PluginInstallReport(
                installed = true,
                versionCode = versionCode,
                versionName = versionName,
                apiVersion = api,
                errorCode = 1003,
                message = "插件接口版本不兼容（插件 API $api，主应用需要 API $API_VERSION），请更新主应用或插件",
            )
        }
        PluginInstallReport(
            installed = true,
            versionCode = versionCode,
            versionName = versionName,
            apiVersion = api,
            compatible = true,
        )
    }

    fun ensureBoundSync(timeoutMs: Long = 8000L): Boolean {
        if (service != null) return true
        val context = requireContext()
        synchronized(bindLock) {
            if (service != null) return true
            val deadline = System.currentTimeMillis() + timeoutMs
            val targets = listOf(
                ComponentName(PLUGIN_PACKAGE, PLUGIN_SERVICE),
                ComponentName(PLUGIN_PACKAGE, PLUGIN_SERVICE_COMPAT),
            )
            for ((index, target) in targets.withIndex()) {
                if (bound) {
                    runCatching { context.unbindService(connection) }
                    bound = false
                }
                service = null
                val latch = CountDownLatch(1)
                val posted = mainHandler.post {
                    try {
                        val intent = Intent().setComponent(target)
                        val result = context.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                        if (result) {
                            bound = true
                        } else {
                            lastBindError = "bindService=false (${target.className})"
                            Log.w(TAG, lastBindError)
                        }
                    } catch (error: Throwable) {
                        lastBindError = "${error.javaClass.simpleName}: ${error.message.orEmpty()}".take(160)
                        Log.w(TAG, "bindService failed for ${target.className}", error)
                    } finally {
                        latch.countDown()
                    }
                }
                if (!posted) {
                    lastBindError = "main looper unavailable"
                    return false
                }
                runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) }
                val waitUntil = if (index == 0) deadline - 2000L else deadline
                while (service == null && bound && System.currentTimeMillis() < waitUntil) {
                    Thread.sleep(25)
                }
                if (service != null) return true
                if (bound) {
                    runCatching { context.unbindService(connection) }
                    bound = false
                }
                if (index == 0) {
                    lastBindError = "AdbPluginService 未回调 onServiceConnected"
                }
            }
            return false
        }
    }

    fun unbind() {
        val context = runCatching { requireContext() }.getOrNull() ?: return
        synchronized(bindLock) {
            if (bound) {
                runCatching { context.unbindService(connection) }
                bound = false
            }
            service = null
        }
    }

    fun clearStaleBinding() {
        unbind()
        lastBindError = ""
    }

    // ---- AIDL call wrappers ------------------------------------------------

    suspend fun checkEnvironment(onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(9000L, onEvent) { plugin, callback -> plugin.checkEnvironment(callback) }

    suspend fun detectSystemPort(onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(45_000L, onEvent) { plugin, callback -> plugin.detectSystemPort(callback) }

    suspend fun discoverPairingPort(onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(25_000L, onEvent) { plugin, callback -> plugin.discoverPairingPort(callback) }

    suspend fun scanFixedPorts(ports: IntArray, concurrency: Int = 56, timeoutMs: Int = 380, onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(16_000L, onEvent) { plugin, callback ->
            plugin.scanFixedPorts(ports, concurrency, timeoutMs, callback)
        }

    suspend fun scanDynamicPorts(startPort: Int = 1, endPort: Int = 30000, concurrency: Int = 128, timeoutMs: Int = 150, onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(55_000L, onEvent) { plugin, callback ->
            plugin.scanDynamicPorts(startPort, endPort, concurrency, timeoutMs, callback)
        }

    suspend fun pairDevice(host: String, pairPort: Int, pairCode: String, onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(20_000L, onEvent) { plugin, callback -> plugin.pairDevice(host, pairPort, pairCode, callback) }

    suspend fun connectDevice(host: String, connectPort: Int, onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(40_000L, onEvent) { plugin, callback -> plugin.connectDevice(host, connectPort, callback) }

    suspend fun executeCommand(command: String, onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(120_000L, onEvent) { plugin, callback -> plugin.executeCommand(command, callback) }

    fun cancelScan() {
        runCatching { service?.cancelScan() }
    }

    fun disconnectAsync() {
        val plugin = service ?: return
        runCatching { plugin.disconnect(null) }
    }

    /** 查询插件持久化的 ADB 密钥是否存在；未绑定或插件未响应返回 null。 */
    fun checkPairedBlocking(timeoutMs: Long = 2_500L): Boolean? {
        if (!ensureBoundSync(timeoutMs)) return null
        return runCatching { service?.checkPaired() }.getOrNull()
    }

    /** 清空插件进程里的 ADB 密钥与当前连接，下一次配对必须使用全新密钥。 */
    suspend fun resetKey(onEvent: (PluginEvent) -> Unit = {}): PluginCallResult =
        callPlugin(6_000L, onEvent) { plugin, callback -> plugin.resetKey(callback) }

    private suspend fun callPlugin(
        timeoutMs: Long,
        onEvent: (PluginEvent) -> Unit,
        block: (IAdbPlugin, IAdbCallback) -> Unit,
    ): PluginCallResult = withContext(Dispatchers.IO) {
        if (!ensureBoundSync(6000L)) {
            return@withContext PluginCallResult(false, code = 1004, message = "插件 Service 绑定失败" + lastBindError.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty())
        }
        val plugin = service ?: return@withContext PluginCallResult(false, code = 1004, message = "插件 Service 未连接")
        suspendCancellableCoroutine { cont ->
            val finished = AtomicBoolean(false)
            val callback = object : IAdbCallback.Stub() {
                override fun onProgress(stage: String?, message: String?, current: Int, total: Int) {
                    runCatching { onEvent(PluginEvent(stage.orEmpty(), message.orEmpty(), current, total)) }
                }

                override fun onPortFound(port: Int, source: String?) {
                    runCatching { onEvent(PluginEvent(port = port, source = source.orEmpty())) }
                }

                override fun onSuccess(resultJson: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    val parsed = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                    if (cont.isActive) cont.resume(PluginCallResult(true, parsed, 0, ""))
                }

                override fun onError(code: Int, message: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    if (cont.isActive) cont.resume(PluginCallResult(false, null, code, message.orEmpty()))
                }

                override fun onOutput(line: String?) {
                    runCatching { onEvent(PluginEvent(outputLine = line.orEmpty())) }
                }
            }
            cont.invokeOnCancellation {
                if (finished.compareAndSet(false, true)) {
                    runCatching { plugin.cancelScan() }
                }
            }
            runCatching { block(plugin, callback) }.onFailure { error ->
                if (finished.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(PluginCallResult(false, code = 1004, message = "调用插件失败：${error.message ?: "未知错误"}"))
                }
            }
            mainHandler.postDelayed(
                {
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(PluginCallResult(false, code = 3001, message = "插件响应超时"))
                    }
                },
                timeoutMs,
            )
        }
    }

    /** 供 AdbSessionManager 同步调用插件 Shell。 */
    fun executeBlocking(
        command: String,
        timeoutMs: Long = 120_000L,
        onOutput: ((String) -> Unit)? = null,
    ): PluginCallResult = executeBlockingInternal(timeoutMs, onOutput) { plugin, callback ->
        plugin.executeCommand(command, callback)
    }

    /** Root commands always run through `su` inside the plugin package (plugin-only Root grant). */
    fun executeRootBlocking(
        command: String,
        timeoutMs: Long = 120_000L,
        onOutput: ((String) -> Unit)? = null,
    ): PluginCallResult = executeBlockingInternal(timeoutMs, onOutput) { plugin, callback ->
        plugin.executeRootCommand(command, callback)
    }

    private fun executeBlockingInternal(
        timeoutMs: Long,
        onOutput: ((String) -> Unit)?,
        invoke: (IAdbPlugin, IAdbCallback) -> Unit,
    ): PluginCallResult {
        if (!ensureBoundSync(6000L)) {
            return PluginCallResult(false, code = 1004, message = "插件 Service 绑定失败" + lastBindError.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty())
        }
        val plugin = service ?: return PluginCallResult(false, code = 1004, message = "插件 Service 未连接")
        val latch = CountDownLatch(1)
        val result = AtomicReference(PluginCallResult(false, code = 3001, message = "命令执行超时"))
        val callback = object : IAdbCallback.Stub() {
            override fun onProgress(stage: String?, message: String?, current: Int, total: Int) = Unit
            override fun onPortFound(port: Int, source: String?) = Unit
            override fun onSuccess(resultJson: String?) {
                val parsed = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                result.set(PluginCallResult(true, parsed, 0, ""))
                latch.countDown()
            }

            override fun onError(code: Int, message: String?) {
                result.set(PluginCallResult(false, null, code, message.orEmpty()))
                latch.countDown()
            }

            override fun onOutput(line: String?) {
                if (onOutput != null && line != null) runCatching { onOutput(line) }
            }
        }
        runCatching { invoke(plugin, callback) }.onFailure {
            return PluginCallResult(false, code = 1004, message = "调用插件失败：${it.message ?: "未知错误"}")
        }
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return if (finished) result.get() else PluginCallResult(false, code = 3001, message = "命令执行超时")
    }

    fun shutdownBlocking(timeoutMs: Long = 4000L): PluginCallResult {
        if (!ensureBoundSync(3000L)) return PluginCallResult(false, code = 1004, message = "插件未连接")
        val plugin = service ?: return PluginCallResult(false, code = 1004, message = "插件未连接")
        val latch = CountDownLatch(1)
        val result = AtomicReference(PluginCallResult(false, code = 3001, message = "停止插件超时"))
        val callback = object : IAdbCallback.Stub() {
            override fun onProgress(stage: String?, message: String?, current: Int, total: Int) = Unit
            override fun onPortFound(port: Int, source: String?) = Unit
            override fun onSuccess(resultJson: String?) {
                val parsed = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                result.set(PluginCallResult(true, parsed, 0, ""))
                latch.countDown()
            }

            override fun onError(code: Int, message: String?) {
                result.set(PluginCallResult(false, null, code, message.orEmpty()))
                latch.countDown()
            }

            override fun onOutput(line: String?) = Unit
        }
        runCatching { plugin.shutdown(callback) }.onFailure {
            return PluginCallResult(false, code = 1004, message = "调用插件停止失败：${it.message ?: "未知错误"}")
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        runCatching { unbind() }
        return result.get()
    }

    // ---- Download / verify / install ---------------------------------------

    suspend fun downloadAndInstallPlugin(onProgress: (Long, Long) -> Unit = { _, _ -> }): Result<File> =
        downloadAndInstallPluginInternal(null, onProgress)

    /**
     * Installs the version described by the independent plugin manifest.
     * The main app no longer needs a new build when only the plugin changes.
     */
    suspend fun downloadAndInstallPlugin(
        remote: RemotePluginInfo,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Result<File> = downloadAndInstallPluginInternal(remote, onProgress)

    private suspend fun downloadAndInstallPluginInternal(
        remote: RemotePluginInfo?,
        onProgress: (Long, Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val targetVersionCode = remote?.versionCode ?: MIN_PLUGIN_VERSION_CODE
            val targetVersionName = remote?.versionName ?: PLUGIN_VERSION_NAME
            val targetUrl = remote?.url ?: PLUGIN_DOWNLOAD_URL
            val targetSha = remote?.sha256 ?: PLUGIN_SHA256
            val targetSize = remote?.sizeBytes ?: PLUGIN_SIZE_BYTES
            val expectedApi = remote?.apiVersion ?: API_VERSION
            val appCode = com.sukisu.nova.BuildConfig.VERSION_CODE.toLong()
            if (remote != null && remote.minAppVersionCode > appCode) {
                throw IOException("该插件版本需要主应用 ${remote.minAppVersionCode} 以上，请先更新主应用")
            }
            if (targetVersionCode < MIN_PLUGIN_VERSION_CODE || expectedApi != API_VERSION) {
                throw IOException("插件清单与当前主应用不兼容")
            }
            onProgress(0L, targetSize)
            val destination = File(requireContext().cacheDir, "adb-plugin-$targetVersionName.apk")
            val builder = Request.Builder().url(targetUrl)
            if (TianaBackend.isTianaUrl(targetUrl)) TianaBackend.authorize(builder)
            ksuApp.okhttpClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("插件下载失败：HTTP ${response.code}")
                val body = response.body
                val total = if (body.contentLength() > 0) body.contentLength() else targetSize
                var downloaded = 0L
                FileOutputStream(destination).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            output.write(buffer, 0, count)
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            verifyPluginApk(destination, targetVersionCode, targetVersionName, targetSha, targetSize)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !requireContext().packageManager.canRequestPackageInstalls()
            ) {
                throw IOException("请在系统设置中允许 Saltfish Shell 安装未知应用")
            }
            if (!launchSystemInstaller(destination)) {
                throw IOException("无法唤起系统安装器，请检查安装未知应用权限")
            }
            destination
        }
    }

    private fun verifyPluginApk(
        apk: File,
        expectedVersionCode: Long,
        expectedVersionName: String,
        expectedSha256: String,
        expectedSizeBytes: Long,
    ) {
        if (expectedSha256.matches(Regex("[0-9a-fA-F]{64}"))) {
            val actual = sha256Of(apk)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("插件校验失败：SHA-256 不一致")
            }
        }
        if (expectedSizeBytes > 1L && apk.length() != expectedSizeBytes) {
            throw IOException("插件校验失败：文件大小不一致")
        }
        val context = requireContext()
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IOException("插件校验失败：不是有效的 APK")
        if (archive.packageName != PLUGIN_PACKAGE) throw IOException("插件校验失败：包名不一致")
        if (archive.longVersionCodeCompat() != expectedVersionCode) {
            throw IOException("插件校验失败：版本号不一致")
        }
        if (archive.versionName != expectedVersionName) {
            throw IOException("插件校验失败：版本名不一致")
        }
        val own = context.packageManager.getPackageInfo(context.packageName, flags)
        if (!sameSignature(archive, own)) throw IOException("插件校验失败：签名证书与主应用不一致")
    }

    private fun sameSignature(candidate: PackageInfo, installed: PackageInfo): Boolean {
        val context = requireContext()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signers = candidate.signingInfo?.apkContentsSigners ?: return false
            signers.isNotEmpty() && signers.all { signer ->
                context.packageManager.hasSigningCertificate(
                    context.packageName,
                    signer.toByteArray(),
                    PackageManager.CERT_INPUT_RAW_X509,
                )
            }
        } else {
            @Suppress("DEPRECATION") val a = candidate.signatures ?: return false
            @Suppress("DEPRECATION") val b = installed.signatures ?: return false
            a.isNotEmpty() && a.all { sig -> b.any { it == sig } }
        }
    }

    private fun launchSystemInstaller(apk: File): Boolean = runCatching {
        val context = requireContext()
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.isSuccess

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}