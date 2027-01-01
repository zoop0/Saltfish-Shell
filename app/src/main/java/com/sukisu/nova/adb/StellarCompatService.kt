package com.sukisu.nova.adb

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 启动内嵌在 Saltfish APK 里的 Stellar 服务端。
 *
 * 复用 Stellar 原版启动方式：以当前无线调试 / Root / Shizuku 的 Shell 身份运行
 * `app_process`，把 Saltfish 自己的 APK 作为 CLASSPATH，入口为
 * `roro.stellar.server.StellarService`。服务端启动后会自动向所有声明了
 * Shizuku / Stellar 兼容的应用推送真实 Binder，并在 Saltfish 本地读取
 * 「授权应用」页里的 询问 / 允许 / 拒绝 结果。
 */
object StellarCompatService {
    private const val TAG = "StellarCompatService"
    const val PROCESS_NAME = "saltfish_stellar_server"
    private const val MAIN_CLASS = "roro.stellar.server.StellarService"

    private const val NATIVE_PROCESS_NAME = "stellar_server"
    private val starting = AtomicBoolean(false)

    @Volatile
    var lastError: String? = null
        private set

    fun isRunning(): Boolean {
        if (!AdbSessionManager.isConnected()) return false
        return runCatching {
            val out = AdbSessionManager.execute(
                "pidof $PROCESS_NAME 2>/dev/null || pidof $NATIVE_PROCESS_NAME 2>/dev/null || true"
            )
            out.trim().isNotEmpty()
        }.getOrDefault(false)
    }

    /** Starts the embedded service once if the Shell session is connected. */
    fun ensureRunning(context: Context): Boolean {
        if (!AdbSessionManager.isConnected()) return false
        if (isRunning()) return true
        if (!starting.compareAndSet(false, true)) {
            // Another thread is already starting it; wait briefly for the process.
            repeat(15) {
                Thread.sleep(300)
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

    /** Rebuilds Stellar config from current decisions and restarts the service. */
    fun syncAndRestart(context: Context) {
        runCatching { StellarCompatConfig.buildConfigJson(context) }
        if (!AdbSessionManager.isConnected()) return
        stopInternal()
        ensureRunning(context)
    }

    private fun startInternal(context: Context): Boolean {
        val apk = context.applicationInfo.sourceDir ?: return false
        val quotedApk = "'" + apk.replace("'", "'\\''") + "'"
        val cmd = buildString {
            append("export CLASSPATH=").append(quotedApk).append("; ")
            append("nohup app_process -Djava.class.path=").append(quotedApk)
            append(" /system/bin --nice-name=").append(PROCESS_NAME)
            append(' ').append(MAIN_CLASS)
            append(" </dev/null >/dev/null 2>&1 &")
        }
        Log.i(TAG, "starting embedded Stellar service: $cmd")
        val output = runCatching { AdbSessionManager.execute(cmd) }
            .onFailure { lastError = it.message; Log.w(TAG, "start command failed", it) }
            .getOrDefault("")
        repeat(10) {
            Thread.sleep(300)
            if (isRunning()) {
                Log.i(TAG, "embedded Stellar service started")
                lastError = null
                return true
            }
        }
        // Fallback: Stellar 原版 libstellar.so 启动器（提取自 Stellar APK，保留原逻辑）。
        val starter = java.io.File(context.applicationInfo.nativeLibraryDir, "libstellar.so")
        if (starter.isFile) {
            val starterCmd = "'" + starter.absolutePath.replace("'", "'\\''") + "' --apk=" + quotedApk
            Log.i(TAG, "falling back to embedded libstellar.so")
            val fallbackOutput = runCatching { AdbSessionManager.execute(starterCmd) }
                .onFailure { lastError = it.message }
                .getOrDefault("")
            repeat(20) {
                Thread.sleep(300)
                if (isRunning()) {
                    Log.i(TAG, "embedded Stellar service started via libstellar.so")
                    lastError = null
                    return true
                }
            }
            lastError = "服务未启动：${fallbackOutput.take(200)}"
        } else {
            lastError = "服务未启动：${output.take(200)}"
        }
        Log.w(TAG, lastError ?: "service start timeout")
        return false
    }

    private fun stopInternal() {
        if (!AdbSessionManager.isConnected()) return
        runCatching {
            AdbSessionManager.execute(
                "for p in \$(pidof $PROCESS_NAME 2>/dev/null) \$(pidof $NATIVE_PROCESS_NAME 2>/dev/null); do kill -9 \$p 2>/dev/null; done; true"
            )
        }
        repeat(10) {
            Thread.sleep(150)
            if (!isRunning()) return
        }
    }
}
