package com.sukisu.nova.adbplugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

data class LocalCallResult(
    val ok: Boolean,
    val json: JSONObject? = null,
    val code: Int = 0,
    val message: String = "",
)

data class LocalEvent(
    val stage: String = "",
    val message: String = "",
    val current: Int = 0,
    val total: Int = 0,
    val port: Int? = null,
    val source: String = "",
)

/** 插件自带配对页绑定同一 APK 内 Service（正常服务优先，必要时回退到同签名兼容服务）。 */
class PluginLocalClient(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile
    private var service: IAdbPlugin? = null

    @Volatile
    private var bound = false

    @Volatile
    private var lastBindError: String = ""

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = runCatching { IAdbPlugin.Stub.asInterface(binder) }.getOrNull()
            bound = service != null
            Log.i(TAG, "local plugin service connected: ${service != null}")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    fun ensureBoundSync(timeoutMs: Long = 10000L): Boolean {
        if (service != null) return true
        synchronized(lock) {
            if (service != null) return true
            val deadline = System.currentTimeMillis() + timeoutMs
            val targets = listOf(
                ComponentName(appContext.packageName, "com.sukisu.nova.adbplugin.AdbPluginService"),
                ComponentName(appContext.packageName, "com.sukisu.nova.adbplugin.AdbPluginCompatService"),
            )
            for ((index, target) in targets.withIndex()) {
                if (bound) {
                    runCatching { appContext.unbindService(connection) }
                    bound = false
                }
                service = null
                val latch = CountDownLatch(1)
                mainHandler.post {
                    try {
                        val intent = Intent().setComponent(target)
                        val ok = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                        if (ok) bound = true else lastBindError = "bindService=false (${target.className})"
                    } catch (t: Throwable) {
                        lastBindError = "${t.javaClass.simpleName}: ${t.message}"
                        Log.w(TAG, "bind local plugin service failed", t)
                    } finally {
                        latch.countDown()
                    }
                }
                runCatching { latch.await(1200L, TimeUnit.MILLISECONDS) }
                val waitUntil = if (index == 0) deadline - 1500L else deadline
                while (service == null && bound && System.currentTimeMillis() < waitUntil) {
                    Thread.sleep(25)
                }
                if (service != null) return true
            }
            return false
        }
    }

    fun bindError(): String = lastBindError

    fun unbind() {
        synchronized(lock) {
            if (bound) runCatching { appContext.unbindService(connection) }
            bound = false
            service = null
        }
    }

    suspend fun checkEnvironment(onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(10000L, onEvent) { plugin, cb -> plugin.checkEnvironment(cb) }

    suspend fun detectSystemPort(onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(45_000L, onEvent) { plugin, cb -> plugin.detectSystemPort(cb) }

    suspend fun discoverPairingPort(onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(25_000L, onEvent) { plugin, cb -> plugin.discoverPairingPort(cb) }

    suspend fun scanFixedPorts(ports: IntArray, concurrency: Int = 56, timeoutMs: Int = 380, onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(18000L, onEvent) { plugin, cb -> plugin.scanFixedPorts(ports, concurrency, timeoutMs, cb) }

    suspend fun scanDynamicPorts(startPort: Int = 1, endPort: Int = 30000, concurrency: Int = 128, timeoutMs: Int = 150, onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(60000L, onEvent) { plugin, cb -> plugin.scanDynamicPorts(startPort, endPort, concurrency, timeoutMs, cb) }

    suspend fun pairDevice(pairPort: Int, pairCode: String, onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(20_000L, onEvent) { plugin, cb -> plugin.pairDevice("127.0.0.1", pairPort, pairCode, cb) }

    suspend fun connectDevice(host: String, port: Int, onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(40_000L, onEvent) { plugin, cb -> plugin.connectDevice(host, port, cb) }

    suspend fun executeCommand(command: String, onEvent: (LocalEvent) -> Unit = {}): LocalCallResult =
        call(15000L, onEvent) { plugin, cb -> plugin.executeCommand(command, cb) }

    fun cancelScan() {
        runCatching { service?.cancelScan() }
    }

    fun apiVersion(): Int = runCatching { service?.apiVersion ?: -1 }.getOrDefault(-1)

    private suspend fun call(
        timeoutMs: Long,
        onEvent: (LocalEvent) -> Unit,
        block: (IAdbPlugin, IAdbCallback) -> Unit,
    ): LocalCallResult = withContext(Dispatchers.IO) {
        if (!ensureBoundSync()) {
            return@withContext LocalCallResult(false, code = 1004, message = lastBindError.ifBlank { "bindService failed" })
        }
        val plugin = service ?: return@withContext LocalCallResult(false, code = 1004, message = lastBindError.ifBlank { "service not connected" })
        suspendCancellableCoroutine { cont ->
            val finished = AtomicBoolean(false)
            val callback = object : IAdbCallback.Stub() {
                override fun onProgress(stage: String?, message: String?, current: Int, total: Int) {
                    runCatching { onEvent(LocalEvent(stage.orEmpty(), message.orEmpty(), current, total)) }
                }

                override fun onPortFound(port: Int, source: String?) {
                    runCatching { onEvent(LocalEvent(port = port, source = source.orEmpty())) }
                }

                override fun onSuccess(resultJson: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    val parsed = runCatching { JSONObject(resultJson.orEmpty()) }.getOrNull()
                    if (cont.isActive) cont.resume(LocalCallResult(true, parsed))
                }

                override fun onError(code: Int, message: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    if (cont.isActive) cont.resume(LocalCallResult(false, null, code, message.orEmpty()))
                }

                override fun onOutput(line: String?) = Unit
            }
            cont.invokeOnCancellation {
                if (finished.compareAndSet(false, true)) runCatching { plugin.cancelScan() }
            }
            runCatching { block(plugin, callback) }.onFailure { error ->
                if (finished.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(LocalCallResult(false, code = 1004, message = "调用插件失败：${error.message ?: "未知错误"}"))
                }
            }
            mainHandler.postDelayed(
                {
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(LocalCallResult(false, code = 3001, message = "插件响应超时"))
                    }
                },
                timeoutMs,
            )
        }
    }

    companion object {
        private const val TAG = "PluginLocalClient"
    }
}
