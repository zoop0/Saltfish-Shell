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

    /**
     * Root activation path: exactly like Stellar's Starter.internalCommand.
     * Execute libstellar.so --apk=<apk> directly through `su -c` and wait for
     * the forked stellar_server pid in the same root shell. No ADB session,
     * no extra provider round-trip, no fixed sleeps.
     */
    fun startFromRoot(context: Context): Boolean {
        runCatching { StellarCompatConfig.buildConfigJson(context) }
        val apk = context.applicationInfo.sourceDir ?: return false
        val quotedApk = shellQuote(apk)
        val starter = File(context.applicationInfo.nativeLibraryDir, "libstellar.so")
        val waitPid = "for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do " +
            "P=\$(pidof $NATIVE_PROCESS_NAME 2>/dev/null || pidof $PROCESS_NAME 2>/dev/null); " +
            "[ -n \"\$P\" ] && { echo \"__SF_PID__=\$P\"; exit 0; }; sleep 0.1; done; exit 1"
        val command = if (starter.isFile) {
            val starterPath = shellQuote(starter.absolutePath)
            "chmod 755 $starterPath 2>/dev/null; $starterPath --apk=$quotedApk >/data/local/tmp/saltfish_stellar_starter.log 2>&1; $waitPid"
        } else {
            "export CLASSPATH=$quotedApk; nohup app_process /system/bin --nice-name=$PROCESS_NAME $MAIN_CLASS >/data/local/tmp/saltfish_stellar_starter.log 2>&1 </dev/null & $waitPid"
        }
        val output = runSuCommand(command, 6_000L)
        val ok = output.contains("__SF_PID__=")
        if (ok) {
            lastError = null
            saveLog(context, "$ su -c '<stellar root starter>'\n$output")
            Log.i(TAG, "embedded Stellar service started directly via root")
        } else {
            val detail = runRootLog()
            lastError = "内嵌 Stellar 服务启动失败：${output.trim().ifBlank { detail.ifBlank { "pidof 未发现 stellar_server" } }.takeLast(500)}"
            saveLog(context, "$ su -c '<stellar root starter>'\n$output\n$detail")
            Log.w(TAG, lastError ?: "root start failed")
        }
        return ok
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun runSuCommand(command: String, timeoutMs: Long): String = runCatching {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    val buf = CharArray(1024)
                    while (true) {
                        val n = r.read(buf)
                        if (n <= 0) break
                        out.append(buf, 0, n)
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) runCatching { process.destroyForcibly() }
        reader.join(250L)
        out.toString()
    }.getOrDefault("")

    private fun runRootLog(): String = runCatching {
        ProcessBuilder("su", "-c", "tail -n 30 /data/local/tmp/saltfish_stellar_starter.log 2>/dev/null")
            .redirectErrorStream(true)
            .start()
            .inputStream.bufferedReader().use { it.readText() }
    }.getOrDefault("")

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

    /** Stops the embedded service using the current verified session transport. */
    fun stop(context: Context) {
        stopInternal()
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
