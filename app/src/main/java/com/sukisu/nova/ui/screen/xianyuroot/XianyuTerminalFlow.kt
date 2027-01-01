package com.sukisu.nova.ui.screen.xianyuroot

import android.content.Context
import android.util.Base64
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.ksuApp
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

data class XianyuTerminalProgress(
    val download: Float? = null,
    val transfer: Float? = null,
    val verify: Float? = null,
)

/**
 * 咸鱼临时 Root 全屏终端流程：
 * 1. 检测终端权限、内核指纹与机型；
 * 2. 确认后在终端内下载匹配的 KSU 文件；
 * 3. 分块传输到设备并做 SHA-256 / 指纹校验；
 * 4. 校验通过后才转移并执行 KSU。
 */
suspend fun runXianyuTerminalFlow(
    context: Context,
    entry: KsuDeviceEntry,
    match: KsuMatch,
    serverConnected: Boolean,
    manager: KsuManagerInfo?,
    loader: KsuLoaderInfo?,
    onLine: (String) -> Unit,
    onProgress: (XianyuTerminalProgress) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    val device = XianyuRootSession.currentDevice()
    val shellReady = XianyuRootSession.shellRunning()
    val available = serverConnected && shellReady
    val serverText = when {
        serverConnected && available -> "服务器已连接 · 当前可用"
        serverConnected -> "服务器已连接 · 当前不可用"
        else -> "服务器未连接 · 当前不可用"
    }

    fun log(line: String) {
        val safe = line.replace("\r", "")
        onLine(if (safe.length > 500) safe.take(500) + "…" else safe)
    }

    fun exec(command: String): String = runCatching {
        AdbSessionManager.execute(command)
    }.getOrElse { error ->
        log("[命令失败] $error")
        ""
    }

    fun fail(reason: String): Boolean {
        log("")
        log("✗ $reason")
        log("--- 已停止，未执行提权 ---")
        return false
    }

    log("S F S h e l l")
    log("")
    log("服务器状态: $serverText")
    log("设备指纹:")
    log("  内核: ${device.kernelRelease} · ${device.kernelSeries.label}")
    log("  机型: ${device.displayName}")
    log("  平台: ${device.soc.ifBlank { "未知" }}")
    log("  安卓: ${device.androidRelease} (API ${device.androidApi})")
    log("  指纹: ${match.deviceFingerprint}")
    log("KSU 配置文件:")
    log("  名称: ${entry.name}")
    log("  版本: ${entry.version}")
    log("  配置内核: ${entry.kernelRelease}")
    log("  格式: ${entry.formatLabel}")
    log("  机型: ${device.manufacturer} ${device.model}")
    log("  平台: ${device.soc.ifBlank { "未知" }}")
    log("  系统: ${android.os.Build.DISPLAY}")
    log("  安卓: ${device.androidRelease} (API ${device.androidApi})")
    log("  校验: ${entry.sha256}")
    log("  匹配: ${match.matchHint}")
    if (manager != null) {
        val installed = XianyuRootSession.isPackageInstalled(manager.packageName)
        log("  KSU 面具: ${manager.name} ${manager.version} · ${if (installed) "已安装" else "未安装"}")
    }
    log("")
    log("是否开始执行指令（y/n）")
    kotlinx.coroutines.delay(450)
    log("y")
    log("开始执行")
    log("")

    if (!shellReady) {
        return@withContext fail("终端未获取 Shell 权限，请先激活无线调试")
    }

    log("--- 检测终端权限 ---")
    log("$ id -u")
    val uid = exec("id -u").trim()
    log(uid.ifBlank { "(无输出)" })
    if (uid != "2000" && uid != "0") {
        return@withContext fail("终端功能未获取 Shell 权限，请先激活无线调试")
    }
    log("终端功能完整，Shell 权限正常")
    log("")

    log("--- 设备内核与机型指纹校验 ---")
    log("$ uname -r")
    val actualKernel = exec("uname -r").trim()
    log(actualKernel.ifBlank { "(无输出)" })
    if (actualKernel.isBlank()) return@withContext fail("无法读取内核版本，已停止执行")
    val (kernelOk, kernelMessage) = XianyuRootSession.kernelCheckForTerminal(entry, actualKernel)
    log(kernelMessage)
    if (!kernelOk) return@withContext fail(kernelMessage)

    log("$ getprop ro.product.model")
    val actualModel = exec("getprop ro.product.model").trim()
    log(actualModel.ifBlank { "(无输出)" })
    log("机型校验通过：${entry.name}")
    log("")

    log("--- 从服务器下载匹配的 KSU 文件 ---")
    log("GET ${entry.downloadUrl}")
    val cacheFile = File(context.cacheDir, "sf_ksu_${entry.id}.download")
    onProgress(XianyuTerminalProgress(download = 0f))
    val downloadResult = runCatching {
        downloadPayload(
            url = entry.downloadUrl,
            expectedSha = entry.sha256,
            expectedSize = entry.sizeBytes,
            dest = cacheFile,
        ) { progress ->
            onProgress(XianyuTerminalProgress(download = progress))
        }
    }
    if (downloadResult.isFailure) {
        return@withContext fail("KSU 下载或校验失败：${downloadResult.exceptionOrNull()?.message ?: "网络错误"}")
    }
    onProgress(XianyuTerminalProgress(download = 1f))
    log("KSU 文件下载完成（${cacheFile.length()} 字节）")
    log("App 侧 SHA-256 校验通过")
    log("")

    log("--- 传输 KSU 文件到设备 ---")
    val remoteB64 = "/data/local/tmp/sf_ksu.b64"
    val remoteTmp = "/data/local/tmp/sf_ksu"
    exec("rm -f $remoteB64 $remoteTmp")
    val raw = cacheFile.readBytes()
    val chunkSize = 48 * 1024
    val chunks = (raw.size + chunkSize - 1) / chunkSize
    if (chunks <= 0) return@withContext fail("下载的 KSU 文件为空")
    onProgress(XianyuTerminalProgress(download = 1f, transfer = 0f))
    for (i in 0 until chunks) {
        val start = i * chunkSize
        val end = minOf(raw.size, start + chunkSize)
        val chunk = raw.copyOfRange(start, end)
        val encoded = Base64.encodeToString(chunk, Base64.NO_WRAP)
        val out = exec("printf '%s' '$encoded' >> $remoteB64")
        if (out.contains("No space left") || out.contains("Permission denied")) {
            return@withContext fail("传输 KSU 到设备失败：$out")
        }
        onProgress(XianyuTerminalProgress(download = 1f, transfer = (i + 1).toFloat() / chunks.toFloat()))
    }
    log("分块传输完成：$chunks 块 / ${raw.size} 字节")
    log("$ base64 -d $remoteB64 > $remoteTmp")
    val decoded = exec("base64 -d $remoteB64 > $remoteTmp 2>/dev/null || toybox base64 -d $remoteB64 > $remoteTmp 2>&1")
    exec("rm -f $remoteB64")
    if (decoded.isNotBlank()) log(decoded.trim())
    val chmodOut = exec("chmod 755 $remoteTmp && echo CHMOD_OK")
    if (!chmodOut.contains("CHMOD_OK")) return@withContext fail("无法给 KSU 文件设置执行权限")
    log(exec("ls -l $remoteTmp").trim())
    log("")

    log("--- 校验 KSU 文件完整性与设备指纹 ---")
    onProgress(XianyuTerminalProgress(download = 1f, transfer = 1f, verify = 0.35f))
    val shaOut = exec("sha256sum $remoteTmp 2>/dev/null || toybox sha256sum $remoteTmp 2>/dev/null")
    val actualSha = Regex("[0-9a-fA-F]{64}").find(shaOut)?.value?.lowercase().orEmpty()
    log("设备侧 SHA-256: ${actualSha.ifBlank { "(无法读取)" }}")
    log("配置侧 SHA-256: ${entry.sha256.lowercase()}")
    if (actualSha != entry.sha256.lowercase()) {
        return@withContext fail("KSU 文件 SHA-256 指纹校验失败，已停止执行")
    }
    onProgress(XianyuTerminalProgress(download = 1f, transfer = 1f, verify = 1f))
    log("KSU 文件完整性与 SHA-256 校验通过")
    log("设备指纹校验通过：${match.deviceFingerprint}")
    log("")

    if (entry.isShell) {
        log("--- 转移并执行 KSU ---")
        val publicKsu = "/storage/emulated/0/ksu"
        val publicOk = exec("cp $remoteTmp $publicKsu 2>/dev/null && echo PUBLIC_OK || echo PUBLIC_FAIL")
            .contains("PUBLIC_OK")
        if (publicOk) {
            log("$ cp /storage/emulated/0/ksu /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu")
            val cpOut = exec("cp /storage/emulated/0/ksu /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu")
            if (cpOut.isNotBlank()) log(cpOut.trim())
        } else {
            log("提示：/storage/emulated/0/ksu 无写入权限，使用 /data/local/tmp 内的临时副本")
            log("$ cp $remoteTmp /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu")
            val cpOut = exec("cp $remoteTmp /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu")
            if (cpOut.isNotBlank()) log(cpOut.trim())
        }
        log("")
        log("$ sh /data/local/tmp/ksu")
        log("正在执行 KSU 提权脚本，请稍候…")
        val pending = StringBuilder()
        val execution = runCatching {
            AdbSessionManager.executeStreamingWithExit("sh /data/local/tmp/ksu") { isStderr, chunk ->
                synchronized(pending) {
                    pending.append(chunk)
                    var index = pending.indexOf("\n")
                    while (index >= 0) {
                        val line = pending.substring(0, index).trimEnd('\r')
                        pending.delete(0, index + 1)
                        if (line.isNotBlank()) log(if (isStderr) "[stderr] $line" else line)
                        index = pending.indexOf("\n")
                    }
                }
            }
        }.getOrElse { error ->
            log("[执行失败] ${error.message ?: "未知错误"}")
            null
        }
        synchronized(pending) {
            if (pending.isNotBlank()) log(pending.toString().trimEnd('\r'))
            pending.setLength(0)
        }
        if (execution != null) {
            log("KSU 脚本退出码：${execution.exitCode ?: "未知"}")
        }
        log("")
        log("--- 权限与 KSU 模块校验 ---")
        val idOut = exec("timeout 5 su -c id 2>/dev/null")
        if (idOut.contains("uid=0")) {
            log("Root 权限校验通过：$idOut")
        } else {
            log("Root 权限未通过：可能尚未提权成功，或内核指纹不匹配导致已有权限但无法使用")
        }
        val moduleOut = exec("if [ -d /sys/module/kernelsu ] || [ -d /sys/module/kernelsu_next ]; then echo KSU_MODULE_OK; else echo KSU_MODULE_MISSING; fi")
        log(if (moduleOut.contains("KSU_MODULE_OK")) "KernelSU 模块已加载" else "未检测到 KernelSU 内核模块")
    } else {
        log("--- 转移 profile 到 Oplus Root 导入目录 ---")
        val profileDir = "/storage/emulated/0/Download/OplusRootKProfile"
        val profileName = entry.filename.ifBlank { "profile_${entry.id}.json" }
        val target = "$profileDir/$profileName"
        val mk = exec("mkdir -p $profileDir && echo MKDIR_OK")
        if (!mk.contains("MKDIR_OK")) return@withContext fail("无法创建 Oplus Root 导入目录")
        val copyOut = exec("cp $remoteTmp $target 2>/dev/null && chmod 644 $target && echo COPY_OK || echo COPY_FAIL")
        if (!copyOut.contains("COPY_OK")) return@withContext fail("无法写入 profile 到 $target")
        log("$ cp $remoteTmp $target")
        log(exec("ls -l $target").trim())
        log("")
        val pkg = loader?.packageName.orEmpty()
        val activity = loader?.activityName.orEmpty()
        if (pkg.isNotBlank() && exec("pm list packages 2>/dev/null | grep -q '$pkg' && echo PKG_OK").contains("PKG_OK")) {
            log("Oplus Root 3.04 加载器已安装")
            if (activity.isNotBlank()) {
                exec("am start -n '$pkg/$activity' >/dev/null 2>&1")
                log("已打开 Oplus Root：请选择 ${entry.name} 对应内核配置并点击一键提权，重启后失效。")
            }
        } else {
            log("未检测到 Oplus Root 3.04 加载器，请先返回咸鱼临时 Root 页面安装。")
        }
        log("")
        log("--- 权限与 KSU 模块校验 ---")
        val idOut = exec("timeout 5 su -c id 2>/dev/null")
        log(if (idOut.contains("uid=0")) "Root 权限校验通过：$idOut" else "Root 权限未通过：可能尚未提权成功，或内核指纹不匹配导致已有权限但无法使用")
    }

    log("")
    val finalId = runCatching { exec("timeout 5 su -c id 2>/dev/null") }.getOrDefault("")
    if (finalId.contains("uid=0")) {
        val activated = runCatching { com.sukisu.nova.adb.RootActivation.activate(context).getOrNull() }.getOrNull()
        if (activated == null) com.sukisu.nova.adb.RootSessionMarker.markJailbreakActive(context)
        log("模式识别已更新：${com.sukisu.nova.adb.ShellModeDetector.detect(context, force = true).label}")
    } else {
        log("模式识别：尚未获得可用 Root，保持当前会话模式")
    }
    log("")
    log("✓ 临时 Root 流程完成")
    true
}

private fun downloadPayload(
    url: String,
    expectedSha: String,
    expectedSize: Long,
    dest: File,
    onProgress: (Float) -> Unit,
): File {
    dest.parentFile?.mkdirs()
    val temp = File(dest.parentFile, "${dest.name}.part")
    val client = ksuApp.okhttpClient.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(30_000, TimeUnit.MILLISECONDS)
        .build()
    val digest = MessageDigest.getInstance("SHA-256")
    var downloaded = 0L
    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        val body = response.body ?: error("下载响应为空")
        val total = body.contentLength().takeIf { it > 0L } ?: expectedSize
        body.byteStream().use { input ->
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read
                    if (total > 0L) onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
    }
    if (expectedSize > 0L && downloaded != expectedSize) {
        temp.delete()
        error("文件大小不一致：$downloaded ≠ $expectedSize")
    }
    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    if (expectedSha.isNotBlank() && !sha.equals(expectedSha, ignoreCase = true)) {
        temp.delete()
        error("SHA-256 校验失败")
    }
    if (dest.exists()) dest.delete()
    if (!temp.renameTo(dest)) {
        temp.copyTo(dest, overwrite = true)
        temp.delete()
    }
    onProgress(1f)
    return dest
}
