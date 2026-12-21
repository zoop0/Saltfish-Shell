package com.sukisu.nova.adb

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.util.Locale

/** Reads only the Android Settings pairing-code screen during an explicitly started activation. */
class PairingCodeAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "SaltfishPairingA11y"
        private const val KEY_ACTIVE = "auto_capture_active"
        private const val KEY_SUBMITTED = "auto_capture_submitted"

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, PairingCodeAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        fun setCaptureActive(context: Context, active: Boolean) {
            context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ACTIVE, active).apply()
        }
    }

    private val prefs by lazy { getSharedPreferences(AdbPairingService.PREFS, MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !prefs.getBoolean(KEY_ACTIVE, false)) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return
        val packageName = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (!packageName.contains("settings") && !packageName.contains("systemui")) return
        if (prefs.getBoolean(KEY_SUBMITTED, false) || prefs.getString("state", "idle") != "found") return

        val root = rootInActiveWindow ?: return
        val visibleText = ArrayList<String>()
        collectVisibleText(root, visibleText, 0)
        val joined = visibleText.joinToString("\n")
        if (!isPairingCodePage(joined)) return
        val code = extractPairingCode(visibleText, joined) ?: return
        val host = prefs.getString("found_host", "").orEmpty()
        val port = prefs.getInt("found_port", -1)
        if (host.isBlank() || port !in 1..65535) return

        prefs.edit().putBoolean(KEY_SUBMITTED, true).apply()
        try {
            ContextCompat.startForegroundService(this, AdbPairingService.replyIntent(this, host, port, code))
            setCaptureActive(this, false)
            mainHandler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 220L)
            mainHandler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 520L)
        } catch (error: Throwable) {
            prefs.edit().putBoolean(KEY_SUBMITTED, false).apply()
            Log.w(TAG, "Automatic submission failed; manual pairing remains available", error)
        }
    }

    private fun isPairingCodePage(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        return listOf(
            "pairing code", "pair device with pairing code", "pair with pairing code",
            "配对码", "配對碼", "使用配对码", "使用配對碼",
            "wireless debugging", "无线调试", "無線偵錯",
        ).any(value::contains)
    }

    private fun extractPairingCode(nodes: List<String>, joined: String): String? {
        val labelled = Regex(
            "(?i)(?:pairing\\s*code|配对码|配對碼)[^0-9]{0,24}(\\d{3}[- ]?\\d{3})",
        ).find(joined)?.groupValues?.getOrNull(1)
        if (labelled != null) return labelled.filter(Char::isDigit).takeIf { it.length == 6 }
        val candidates = nodes.mapNotNull { value ->
            Regex("^\\s*(\\d{3})[- ]?(\\d{3})\\s*$").matchEntire(value)?.let {
                it.groupValues[1] + it.groupValues[2]
            }
        }.distinct()
        return candidates.singleOrNull()
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, output: MutableList<String>, depth: Int) {
        if (depth > 32) return
        node.text?.toString()?.takeIf(String::isNotBlank)?.let(output::add)
        node.contentDescription?.toString()?.takeIf(String::isNotBlank)?.let(output::add)
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collectVisibleText(it, output, depth + 1) }
        }
    }

    override fun onInterrupt() = Unit
}
