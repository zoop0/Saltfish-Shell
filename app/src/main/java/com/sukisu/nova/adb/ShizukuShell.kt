package com.sukisu.nova.adb

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * 「使用 Shizuku 激活」的最小真实通道。
 *
 * 不伪造状态：只有 Shizuku Binder 存活、用户已给本应用授权、且通过
 * Shizuku.newProcess 执行 `id` 返回 uid=2000(shell) 或 uid=0(root) 时，
 * 才把会话标记为已连接。授权后的命令全部经 Shizuku 服务执行，因此
 * Shizuku 自己已授权给目标应用的 Shell 能力可以继续照常使用。
 */
object ShizukuShell {
    private const val TAG = "SaltfishShizuku"
    private const val PERMISSION_REQUEST_CODE = 4201
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"

    fun isManagerInstalled(context: Context): Boolean {
        val pm = context.packageManager
        return runCatching { pm.getPackageInfo(MANAGER_PACKAGE, 0) }.isSuccess ||
            runCatching { pm.getPackageInfo("moe.shizuku.manager", 0) }.isSuccess
    }

    fun pingBinder(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isPreV11(): Boolean = runCatching { Shizuku.isPreV11() }.getOrDefault(false)

    fun checkPermission(): Boolean {
        if (!pingBinder()) return false
        if (isPreV11()) return true
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission() {
        if (!pingBinder()) return
        runCatching {
            if (Shizuku.isPreV11()) {
                Shizuku.addBinderReceivedListenerSticky { }
            } else {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            }
        }.onFailure { Log.w(TAG, "requestPermission failed", it) }
    }

    fun addPermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.addRequestPermissionResultListener(listener) }
    }

    fun removePermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
    }

    fun addBinderListener(listener: IBinder.DeathRecipient? = null) = Unit

    /**
     * API 13.1.5 把 newProcess 标成了 private，但实现仍随 AAR 提供。
     * 通过反射调用它，保持 Shizuku 官方 Shell 进程通道（不额外引入 AIDL）。
     */
    private fun newProcess(command: String): Process {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        return try {
            method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.cause ?: e)
        }
    }

    fun execResult(command: String, timeoutMs: Long = 12_000L): AdbShellExecutionResult {
        val process = newProcess(command)
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val stderrThread = Thread {
            runCatching {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count <= 0) break
                        synchronized(stderr) { stderr.append(buffer, 0, count) }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        runCatching {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(1024)
                while (true) {
                    val count = reader.read(buffer)
                    if (count <= 0) break
                    synchronized(stdout) { stdout.append(buffer, 0, count) }
                }
            }
        }
        val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            throw IllegalStateException("Shizuku 命令执行超时")
        }
        stderrThread.join(500L)
        return AdbShellExecutionResult(stdout.toString(), stderr.toString(), process.exitValue())
    }

    fun exec(command: String): String {
        val result = execResult(command)
        return result.stdout + result.stderr
    }

    fun execStreaming(
        command: String,
        onStdout: (String) -> Unit,
        onStderr: (String) -> Unit,
    ): AdbShellExecutionResult {
        val process = newProcess(command)
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val lock = Any()
        val stderrThread = Thread {
            runCatching {
                process.errorStream.reader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count <= 0) break
                        val chunk = String(buffer, 0, count)
                        synchronized(lock) { stderr.append(chunk); onStderr(chunk) }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            process.inputStream.reader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(1024)
                while (true) {
                    val count = reader.read(buffer)
                    if (count <= 0) break
                    val chunk = String(buffer, 0, count)
                    synchronized(lock) { stdout.append(chunk); onStdout(chunk) }
                }
            }
            val exit = process.waitFor()
            stderrThread.join(500L)
            return AdbShellExecutionResult(stdout.toString(), stderr.toString(), exit)
        } finally {
            runCatching { process.destroy() }
        }
    }
}
