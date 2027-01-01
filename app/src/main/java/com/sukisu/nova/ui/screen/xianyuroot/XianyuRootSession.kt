package com.sukisu.nova.ui.screen.xianyuroot

import android.content.Context
import android.os.Build
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.data.repository.RemoteManifestClient
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class KsuDeviceEntry(
    val id: String,
    val model: String,
    val name: String,
    val version: String,
    val androidVersion: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val filename: String = "ksu",
)

object XianyuRootSession {
    @Volatile
    var pendingScript: String? = null

    fun consumePendingScript(): String? {
        val script = pendingScript
        pendingScript = null
        return script
    }

    fun shellRunning(): Boolean = AdbSessionManager.isConnected()

    /** 尝试写入 /storage/emulated/0/ksu；新系统无权限时回退到应用外置目录。 */
    fun preferredKsuFile(context: Context): File {
        val public = File("/storage/emulated/0/ksu")
        val usable = runCatching {
            if (public.exists()) public.canWrite() else public.parentFile?.canWrite() == true
        }.getOrDefault(false)
        if (usable) return public
        val external = context.getExternalFilesDir(null) ?: context.filesDir
        return File(external, "ksu")
    }

    suspend fun fetchCatalog(): Result<List<KsuDeviceEntry>?> = withContext(Dispatchers.IO) {
        runCatching {
            val client = ksuApp.okhttpClient.newBuilder()
                .callTimeout(8_000, TimeUnit.MILLISECONDS)
                .connectTimeout(5_000, TimeUnit.MILLISECONDS)
                .readTimeout(6_000, TimeUnit.MILLISECONDS)
                .build()
            var raw: String? = null
            runCatching {
                client.newCall(TianaBackend.request("/ksu-manifest/stable").get().build()).execute().use { response ->
                    if (response.isSuccessful) raw = response.body.string().takeIf { it.isNotBlank() }
                }
            }
            if (raw == null) {
                raw = runCatching {
                    RemoteManifestClient.fetchText(
                        client,
                        "docs/ksu-devices.json",
                        "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/ksu-devices.json",
                    )
                }.getOrNull()
            }
            parseCatalog(raw.orEmpty())
        }
    }

    private fun parseCatalog(raw: String): List<KsuDeviceEntry>? {
        if (raw.isBlank()) return null
        val root = JSONObject(raw)
        val array = root.optJSONArray("entries") ?: return emptyList()
        val entries = ArrayList<KsuDeviceEntry>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val url = o.optString("downloadUrl").trim()
            val sha = o.optString("sha256").trim().lowercase()
            if (url.isEmpty() || sha.length != 64) continue
            entries += KsuDeviceEntry(
                id = o.optString("id").ifBlank { "ksu-$i" },
                model = o.optString("model").trim(),
                name = o.optString("name").ifBlank { "KernelSU 临时 Root" },
                version = o.optString("version").ifBlank { "未知版本" },
                androidVersion = o.optString("androidVersion").trim(),
                downloadUrl = url,
                sha256 = sha,
                sizeBytes = o.optLong("sizeBytes", 0L),
                filename = o.optString("filename").ifBlank { "ksu" },
            )
        }
        return entries
    }

    fun matchesDevice(entry: KsuDeviceEntry): Boolean {
        if (entry.model.isEmpty()) return false
        val target = entry.model.lowercase()
        val fingerprints = listOf(
            Build.MODEL,
            Build.DEVICE,
            Build.PRODUCT,
            "${Build.MANUFACTURER} ${Build.MODEL}",
        ).filter { it.isNotBlank() }.map { it.lowercase() }
        return fingerprints.any { it == target || it.contains(target) || target.contains(it) }
    }

    fun buildTerminalScript(
        entry: KsuDeviceEntry,
        localPath: String,
        serverConnected: Boolean,
        shellReady: Boolean,
    ): String {
        val available = serverConnected && shellReady
        val serverText = if (serverConnected) {
            if (available) "服务器已连接 · 当前可用" else "服务器已连接 · 当前不可用"
        } else "服务器未连接 · 当前不可用"
        val escapedPath = localPath.replace("'", "'\\''")
        val config = """
            S F S h e l l

            服务器状态: $serverText
            KSU 配置文件:
              名称: ${entry.name}
              版本: ${entry.version}
              机型: ${Build.MANUFACTURER} ${Build.MODEL}
              系统: ${Build.DISPLAY}
              安卓: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
              文件: $localPath
              校验: ${entry.sha256}

            是否开始执行指令（y/n）
            y
            开始执行
        """.trimIndent()
        val command = """
            cp /storage/emulated/0/ksu /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu
            sh /data/local/tmp/ksu
        """.trimIndent()
        // 终端真正执行的是带真实文件路径的校验与提权脚本；未连接 Shell 时只做权限探测并停止。
        val script = buildString {
            appendLine("echo '${config.replace("'", "'\\''")}'")
            appendLine("echo '--- 检测终端权限 ---'")
            appendLine("id -u")
            appendLine("if [ \"\$(id -u)\" != '2000' ] && [ \"\$(id -u)\" != '0' ]; then echo '终端功能未获取 Shell 权限，请先激活无线调试'; exit 1; fi")
            appendLine("echo '终端功能完整，Shell 权限正常'")
            appendLine("echo '--- 校验 KSU 文件 ---'")
            appendLine("if [ -f '$escapedPath' ]; then ls -l '$escapedPath'; else echo '未找到 KSU 文件：$escapedPath'; exit 1; fi")
            appendLine("echo '--- 转移并执行 KSU ---'")
            appendLine("echo 'cp /storage/emulated/0/ksu /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu'")
            appendLine("if [ '$escapedPath' != '/storage/emulated/0/ksu' ]; then cp '$escapedPath' /data/local/tmp/ksu; else cp /storage/emulated/0/ksu /data/local/tmp/ksu; fi && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu")
            appendLine("echo 'sh /data/local/tmp/ksu'")
            appendLine("sh /data/local/tmp/ksu")
        }
        return if (shellReady) script else "echo '$config'\necho '终端未获取 Shell 权限，请先激活无线调试'\nexit 1"
    }
}
