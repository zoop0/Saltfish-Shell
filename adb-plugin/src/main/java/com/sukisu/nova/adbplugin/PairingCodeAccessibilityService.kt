package com.sukisu.nova.adbplugin

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * 免调试激活的配对码读取辅助：只在用户显式开启免调试会话时工作，
 * 读取系统无线调试配对弹窗的 6 位配对码与配对端口，并交给插件的
 * Stellar AdbPairingService 完成真正的配对（AdbPairingClient / AdbMdns）。
 */
class PairingCodeAccessibilityService : AccessibilityService() {
    companion object {
        const val KEY_ACTIVE = "auto_capture_active"
        private const val KEY_SUBMITTED = "auto_capture_submitted"

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, PairingCodeAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        fun setCaptureActive(context: Context, active: Boolean) {
            val editor = context.getSharedPreferences(AdbPairingService.STATE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ACTIVE, active)
            if (active) editor.putBoolean(KEY_SUBMITTED, false)
            editor.apply()
        }
    }

    private val prefs by lazy { getSharedPreferences(AdbPairingService.STATE_PREFS, MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val captureRunnable = Runnable { capturePairingCode() }

    override fun onCreate() {
        super.onCreate()
        PluginRuntime.appContext = applicationContext
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !prefs.getBoolean(KEY_ACTIVE, false)) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return
        val sourcePackage = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        val allowedPackage = sourcePackage.contains("settings") ||
            sourcePackage.contains("systemui") ||
            sourcePackage.startsWith("com.android.") ||
            sourcePackage.contains("huawei") || sourcePackage.contains("honor") ||
            sourcePackage.contains("miui") || sourcePackage.contains("oplus") ||
            sourcePackage.contains("coloros") || sourcePackage.contains("heytap") ||
            sourcePackage.contains("vivo") || sourcePackage.contains("bbk") ||
            sourcePackage.contains("samsung")
        if (!allowedPackage) return
        handler.removeCallbacks(captureRunnable)
        handler.post(captureRunnable)
        handler.postDelayed(captureRunnable, 180L)
        handler.postDelayed(captureRunnable, 420L)
    }

    private fun capturePairingCode() {
        if (!prefs.getBoolean(KEY_ACTIVE, false) ||
            prefs.getBoolean(KEY_SUBMITTED, false) ||
            prefs.getBoolean(AdbPairingService.KEY_AUTO_CAPTURE, false).not()
        ) return
        val root = rootInActiveWindow ?: return
        val visibleText = ArrayList<String>()
        collectVisibleText(root, visibleText, 0)
        val joined = visibleText.joinToString("\n")
        if (!isPairingCodePage(joined)) return
        val code = extractPairingCode(visibleText, joined) ?: return
        val endpoint = extractPairingEndpoint(joined)
        val port = endpoint?.second ?: prefs.getInt("found_port", -1).takeIf { it > 0 } ?: -1
        prefs.edit().putBoolean(KEY_SUBMITTED, true).apply()
        AdbPairingService.submitCapturedCode(applicationContext, code, port)
    }

    private fun isPairingCodePage(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        return listOf(
            "pairing code", "pair device with pairing code", "pair with pairing code",
            "pair code", "配对码", "配對碼", "使用配对码", "使用配對碼",
        ).any(value::contains)
    }

    private fun extractPairingEndpoint(joined: String): Pair<String, Int>? {
        val ipPort = Regex("(?<![0-9.])((?:\\d{1,3}\\.){3}\\d{1,3})\\s*[:：]\\s*(\\d{2,5})(?![0-9])").find(joined)
        if (ipPort != null) {
            val port = ipPort.groupValues[2].toIntOrNull()
            if (port != null && port in 1024..65535) return ipPort.groupValues[1] to port
        }
        val labelledPort = Regex("(?i)(?:port|端口|連接埠)\\s*[:：]?\\s*(\\d{2,5})(?![0-9])")
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (labelledPort != null && labelledPort in 1024..65535) {
            val ip = Regex("(?<![0-9.])((?:\\d{1,3}\\.){3}\\d{1,3})(?![0-9.])").find(joined)?.groupValues?.getOrNull(1)
            return (ip ?: "127.0.0.1") to labelledPort
        }
        return null
    }

    private fun extractPairingCode(nodes: List<String>, joined: String): String? {
        val labelled = Regex(
            "(?i)(?:pairing\\s*code|pair\\s*code|配对码|配對碼|使用配对码|使用配對碼)[^0-9]{0,48}(\\d(?:[\\s-]?\\d){5})",
        ).find(joined)?.groupValues?.getOrNull(1)
        if (labelled != null) labelled.filter(Char::isDigit).takeIf { it.length == 6 }?.let { return it }

        val candidates = nodes.mapNotNull { value ->
            val compact = value.trim()
            when {
                Regex("^\\d{6}$").matches(compact) -> compact
                Regex("^\\s*(\\d{3})[\\s-]?(\\d{3})\\s*$").matches(compact) -> compact.filter(Char::isDigit)
                else -> null
            }
        }.distinct()
        if (candidates.isNotEmpty()) return candidates.singleOrNull()

        var runStart = -1
        var runLength = 0
        for (index in nodes.indices) {
            val singleDigit = nodes[index].trim().length == 1 && nodes[index].trim()[0].isDigit()
            if (singleDigit) {
                if (runLength == 0) runStart = index
                runLength++
                if (runLength == 6) {
                    return nodes.subList(runStart, runStart + 6).joinToString("") { it.trim() }
                }
            } else {
                runLength = 0
                runStart = -1
            }
        }
        return null
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, output: MutableList<String>, depth: Int) {
        if (depth > 32) return
        node.text?.toString()?.takeIf(String::isNotBlank)?.let(output::add)
        node.contentDescription?.toString()?.takeIf(String::isNotBlank)?.let(output::add)
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collectVisibleText(it, output, depth + 1) }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(captureRunnable)
    }

    override fun onDestroy() {
        handler.removeCallbacks(captureRunnable)
        super.onDestroy()
    }
}
