package com.sukisu.nova.adb

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 启动内嵌在 Saltfish APK 里的 Stellar 服务端。
 *
 * 直接从 Saltfish APK 的 nativeLibraryDir 运行提取自 Stellar 原版的
 * `libstellar.so --apk=<Saltfish base.apk>`：启动器内部会按原版逻辑设置
 * CLASSPATH、清理旧进程、进入全局挂载命名空间并以 `stellar_server` 进程名
 * fork 出 `roro.stellar.server.StellarService`。失败时才回退到 app_process。
 */
object StellarCompatService {
    private const val TAG = "StellarCompatService"
    const val PROCESS_NAME = "saltfish_stellar_server"
    private const val NATIVE_PROCESS_NAME = "stellar_server"
    private const val MAIN_CLASS = "roro.stellar.server.StellarService"
    private const val PREFS = "stellar_compat_runtime"
    private const val KEY_LOG = "last_log"

    private val starting = AtomicBoolean(false)

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var lastLog: String = ""
        private set

    fun isRunning(): Boolean {
        if (!AdbSessionManager.isConnected()) return false
        return runCatching {
            val out = AdbSessionManager.execute(
                "pidof $NATIVE_PROCESS_NAME 2>/dev/null || pidof $PROCESS_NAME 2>/dev/null || true"
            )
            out.trim().isNotEmpty()
        }.getOrDefault(false)
    }

    /** Starts the embedded service once if the Shell session is connected. */
    fun ensureRunning(context: Context): Boolean {
        if (!AdbSessionManager.isConnected()) return false
        if (isRunning()) return true
        if (!starting.compareAndSet(false, true)) {
            repeat(20) {
                Thread.sleep(250)
                if (isRunning()) return true
            }
            return isRunning()
        }
        return try {
            startInternal(context)
        } finally {
            starting.set(false)
        }
    }

    /** 在后台线程启动内嵌服务，绝不阻塞主线程。 */
    fun ensureRunningAsync(context: Context) {
        if (!AdbSessionManager.isConnected()) return
        Thread({
            runCatching { ensureRunning(context.applicationContext) }
                .onFailure { Log.w(TAG, "ensureRunningAsync failed", it) }
        }, "saltfish-stellar-start").start()
    }

    /** Rebuilds Stellar config from current decisions and restarts the service. */
    fun syncAndRestart(context: Context) {
        runCatching { StellarCompatConfig.buildConfigJson(context) }
        if (!AdbSessionManager.isConnected()) return
        stopInternal()
        ensureRunning(context)
    }

    private fun saveLog(context: Context, text: String) {
        lastLog = text.take(4000)
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LOG, lastLog).apply()
        }
    }

    private fun startInternal(context: Context): Boolean {
        val apk = context.applicationInfo.sourceDir ?: return false
        val quotedApk = "'" + apk.replace("'", "'\\''") + "'"
        val log = StringBuilder()

        // 1) Stellar 原版原生启动器：与 Stellar 自己完全相同的启动方式。
        val starter = File(context.applicationInfo.nativeLibraryDir, "libstellar.so")
        if (starter.isFile) {
            val starterCmd = "'${starter.absolutePath.replace("'", "'\\''")}' --apk=$quotedApk 2>&1"
            log.append("$ ").append(starterCmd).append('\n')
            Log.i(TAG, "starting embedded Stellar via libstellar.so")
            val output = runCatching { AdbSessionManager.execute(starterCmd) }
                .onFailure { log.append("launcher error: ").append(it.message).append('\n') }
                .getOrDefault("")
            if (output.isNotBlank()) log.append(output).append('\n')
            repeat(20) {
                Thread.sleep(250)
                if (isRunning()) {
                    lastError = null
                    saveLog(context, log.toString())
                    Log.i(TAG, "embedded Stellar service started via libstellar.so")
                    return true
                }
            }
        } else {
            log.append("libstellar.so not found in ${context.applicationInfo.nativeLibraryDir}\n")
        }

        // 2) 回退：直接 app_process。
        val cmd = buildString {
            append("export CLASSPATH=").append(quotedApk).append("; ")
            append("nohup app_process -Djava.class.path=").append(quotedApk)
            append(" /system/bin --nice-name=").append(PROCESS_NAME)
            append(' ').append(MAIN_CLASS)
            append(" </dev/null >/dev/null 2>&1 &")
        }
        log.append("$ ").append(cmd).append('\n')
        Log.i(TAG, "falling back to app_process: $cmd")
        val output = runCatching { AdbSessionManager.execute(cmd) }
            .onFailure { lastError = it.message; log.append("app_process error: ").append(it.message).append('\n') }
            .getOrDefault("")
        if (output.isNotBlank()) log.append(output).append('\n')
        repeat(20) {
            Thread.sleep(250)
            if (isRunning()) {
                lastError = null
                saveLog(context, log.toString())
                Log.i(TAG, "embedded Stellar service started via app_process")
                return true
            }
        }
        lastError = "服务未启动（pidof 未发现 stellar_server）：${log.toString().takeLast(400)}"
        log.append(lastError).append('\n')
        saveLog(context, log.toString())
        Log.w(TAG, lastError ?: "service start timeout")
        return false
    }

    private fun stopInternal() {
        if (!AdbSessionManager.isConnected()) return
        runCatching {
            AdbSessionManager.execute(
                "for p in \$(pidof $NATIVE_PROCESS_NAME 2>/dev/null) \$(pidof $PROCESS_NAME 2>/dev/null); do kill -9 \$p 2>/dev/null; done; true"
            )
        }
        repeat(10) {
            Thread.sleep(150)
            if (!isRunning()) return
        }
    }
}
