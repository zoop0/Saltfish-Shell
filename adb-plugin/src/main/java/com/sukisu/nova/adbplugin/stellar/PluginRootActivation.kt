package com.sukisu.nova.adbplugin.stellar

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Root activation inside the plugin process.
 *
 * `su` is invoked by the plugin package itself, so the root manager only ever
 * asks the user to grant Root to the Saltfish ADB plugin. The same root shell
 * also starts the embedded Stellar server from the main app APK, then the
 * plugin reports the final activation result back to the main app.
 */
internal object PluginRootActivation {
    private const val TAG = "PluginRootActivation"
    private const val MAIN_PACKAGE = "com.sukisu.nova"
    private const val MAIN_SERVER_CLASS = "roro.stellar.server.StellarService"
    private const val LOG_FILE = "/data/local/tmp/saltfish_plugin_stellar.log"

    data class Result(
        val ok: Boolean,
        val permanent: Boolean,
        val modeLabel: String,
        val summary: String,
        val output: String,
    )

    fun activate(context: Context): Result {
        val mainInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getApplicationInfo(
                    MAIN_PACKAGE,
                    PackageManager.ApplicationInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getApplicationInfo(MAIN_PACKAGE, 0)
            }
        }.getOrNull()
            ?: return Result(false, false, "ADB", "无法读取主应用 $MAIN_PACKAGE，请先安装 Saltfish Shell", "")

        val apk = mainInfo.sourceDir ?: return Result(false, false, "ADB", "无法读取主应用 APK 路径", "")
        val starter = File(mainInfo.nativeLibraryDir, "libstellar.so")
        val startCommand = if (starter.isFile) {
            "chmod 755 ${quote(starter.absolutePath)} 2>/dev/null; ${quote(starter.absolutePath)} --apk=${quote(apk)} >$LOG_FILE 2>&1"
        } else {
            "export CLASSPATH=${quote(apk)}; nohup app_process -Djava.class.path=${quote(apk)} " +
                "/system/bin --nice-name=saltfish_stellar_server $MAIN_SERVER_CLASS < /dev/null >$LOG_FILE 2>&1 &"
        }

        val script = buildString {
            appendLine("echo __SF_UID__")
            appendLine("id -u")
            appendLine("echo __SF_PATH__")
            appendLine("command -v su 2>/dev/null || which su 2>/dev/null")
            appendLine("readlink -f \$(command -v su 2>/dev/null) 2>/dev/null")
            appendLine("echo __SF_VER__")
            appendLine("su -v 2>/dev/null")
            appendLine("su --version 2>/dev/null")
            appendLine("echo __SF_IND__")
            appendLine("pm list packages 2>/dev/null | grep -Ei 'magisk|kernelsu|apatch|sukisu|superuser'")
            appendLine(
                "ls -d /data/adb/magisk /data/adb/modules /data/adb/ksu /data/adb/ap /data/adb/ksud " +
                    "/sbin/.magisk /data/local/tmp/ksu* /data/local/tmp/ksud* /data/local/tmp/su* 2>/dev/null"
            )
            appendLine("echo __SF_START__")
            appendLine(startCommand)
            appendLine(
                "for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30 31 32 33 34 35 36 37 38 39 40; do " +
                    "P=\$(pidof stellar_server 2>/dev/null || pidof saltfish_stellar_server 2>/dev/null); " +
                    "[ -n \"\$P\" ] && { echo \"__SF_PID__=\$P\"; exit 0; }; sleep 0.1; done"
            )
            appendLine("echo __SF_FAIL__")
            appendLine("tail -n 30 $LOG_FILE 2>&1")
            appendLine("exit 1")
        }

        val run = runSu(script, 20_000L)
        val output = run.output
        fun section(name: String): String {
            val start = output.indexOf(name)
            if (start < 0) return ""
            val after = output.substring(start + name.length)
            val next = Regex("__SF_(UID|PATH|VER|IND|START|PID|FAIL)__").find(after)?.range?.first ?: after.length
            return after.substring(0, next)
        }

        val uid = section("__SF_UID__").lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
            ?.toIntOrNull()
        if (uid != 0) {
            val msg = when {
                run.timedOut -> "Root 授权超时：请在弹出的 Root 管理器中允许「咸鱼 ADB 服务插件」获取 Root"
                else -> "未检测到可用 Root（su 不存在或插件尚未获得 Root 授权）"
            }
            Log.w(TAG, "root probe failed uid=$uid timedOut=${run.timedOut} output=${output.take(300)}")
            return Result(false, false, "ADB", msg, output)
        }

        val suPath = section("__SF_PATH__").lineSequence().map { it.trim() }
            .filter { it.isNotBlank() }.distinct().joinToString(" ")
        val version = section("__SF_VER__").lineSequence().map { it.trim() }
            .filter { it.isNotBlank() }.joinToString(" · ")
        val indicators = section("__SF_IND__")
        val combined = listOf(suPath, version, indicators).joinToString("\n")
        val tempSignal = Regex(
            "(/data/local/tmp|/tmp/|temporary|临时|ksu_tmp|tmp_root|tmp-ksu)",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(combined)
        val managerSignal = Regex(
            "(magisk|kernelsu|apatch|superuser|sukisu|/data/adb/modules|/data/adb/magisk|/data/adb/ksu|/data/adb/ap)",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(combined)
        val systemSu = suPath.split(Regex("\\s+")).any { path ->
            path.startsWith("/system/") || path.startsWith("/vendor/") ||
                path.startsWith("/product/") || path.startsWith("/sbin/")
        }
        val permanent = !tempSignal && (managerSignal || systemSu)
        val modeLabel = if (permanent) "Root" else "越狱模式"
        val manager = when {
            version.contains("magisk", true) || indicators.contains("magisk", true) -> "Magisk"
            version.contains("kernelsu", true) || indicators.contains("ksu", true) -> "KernelSU"
            version.contains("apatch", true) || indicators.contains("/data/adb/ap", true) -> "APatch"
            else -> "系统 Root"
        }
        val summary = if (permanent) {
            "检测到永久 Root（$manager），标识 Root" + if (version.isNotBlank()) " · ${version.take(60)}" else ""
        } else {
            "检测到临时 Root，标识 越狱模式" + if (version.isNotBlank()) " · ${version.take(60)}" else ""
        }

        val pid = Regex("__SF_PID__=([0-9]+(?:\\s+[0-9]+)*)")
            .find(output)
            ?.groupValues
            ?.get(1)
            ?.trim()
            .orEmpty()
        if (pid.isBlank()) {
            val failLog = section("__SF_FAIL__").trim().ifBlank {
                if (run.timedOut) {
                    "启动超时（20 秒）。最后输出：" + output.takeLast(500)
                } else {
                    output.takeLast(500)
                }
            }
            val msg = "Root 已授权，但内嵌 Stellar 服务启动失败：" +
                failLog.ifBlank { "pidof 未发现 stellar_server" }
            Log.w(TAG, "root granted but stellar server failed: $failLog")
            return Result(false, permanent, modeLabel, msg, output)
        }
        Log.i(TAG, "plugin root activation ok permanent=$permanent pid=$pid")
        return Result(true, permanent, modeLabel, summary, output)
    }

    private data class SuRun(val output: String, val timedOut: Boolean)

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun runSu(script: String, timeoutMs: Long): SuRun {
        return runCatching {
            val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count <= 0) break
                            output.append(buffer, 0, count)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) runCatching { process.destroyForcibly() }
            reader.join(300L)
            SuRun(output.toString(), timedOut = !finished)
        }.getOrElse { SuRun(it.message.orEmpty(), timedOut = false) }
    }
}
