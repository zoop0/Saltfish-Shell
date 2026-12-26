package com.sukisu.nova.adb

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Captures the pairing code only while the user has explicitly started
 * automatic wireless activation. Events from other apps are ignored.
 */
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
            val editor = context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ACTIVE, active)
            if (active) editor.putBoolean(KEY_SUBMITTED, false)
            editor.apply()
        }
    }

    private val prefs by lazy { getSharedPreferences(AdbPairingService.PREFS, MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureRunnable = Runnable { capturePairingCode() }
    private var returnToAppAttempts = 0
    private var connectedFirstSeenAt = 0L
    private val returnToAppRunnable = object : Runnable {
        override fun run() {
            val state = prefs.getString("state", "idle")
            if (state == "connected" && AdbSessionManager.isConnected()) {
                if (connectedFirstSeenAt == 0L) connectedFirstSeenAt = SystemClock.uptimeMillis()
                // Let the top island finish its success animation before jumping
                // back into Saltfish Shell.
                if (SystemClock.uptimeMillis() - connectedFirstSeenAt >= 2_500L) {
                    launchApp()
                    returnToAppAttempts = 0
                    connectedFirstSeenAt = 0L
                    return
                }
                mainHandler.postDelayed(this, 300L)
                return
            }
            connectedFirstSeenAt = 0L
            if (state in setOf("failed", "idle") || returnToAppAttempts >= 40) {
                returnToAppAttempts = 0
                return
            }
            returnToAppAttempts++
            mainHandler.postDelayed(this, 500L)
        }
    }

    private fun launchApp() {
        runCatching {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
                startActivity(launch)
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }.onFailure {
            Log.w(TAG, "Unable to return to Saltfish Shell after pairing submission", it)
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !prefs.getBoolean(KEY_ACTIVE, false)) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return

        // OEM Settings packages normally retain "settings" in their package name.
        // Keep this allow-filter in addition to the active-session flag so the
        // service never parses arbitrary app content.
        val sourcePackage = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        // Most OEMs keep "settings" in the package, but HarmonyOS / ColorOS /
        // MIUI pairing dialogs can be hosted by other system packages. The
        // active-session guard plus the pairing-code page text check below are
        // the real safeguards; this list just excludes ordinary third-party apps.
        val allowedPackage = sourcePackage.contains("settings") ||
            sourcePackage.contains("systemui") ||
            sourcePackage.startsWith("com.android.") ||
            sourcePackage.contains("huawei") || sourcePackage.contains("honor") ||
            sourcePackage.contains("miui") || sourcePackage.contains("oplus") ||
            sourcePackage.contains("coloros") || sourcePackage.contains("heytap") ||
            sourcePackage.contains("vivo") || sourcePackage.contains("bbk") ||
            sourcePackage.contains("samsung")
        if (!allowedPackage) return

        // Settings often builds the pairing dialog in several accessibility
        // updates. Retry briefly so a partially populated node tree is not missed.
        mainHandler.removeCallbacks(captureRunnable)
        mainHandler.post(captureRunnable)
        mainHandler.postDelayed(captureRunnable, 180L)
        mainHandler.postDelayed(captureRunnable, 420L)
    }

    private fun capturePairingCode() {
        val state = prefs.getString("state", "idle")
        if (!prefs.getBoolean(KEY_ACTIVE, false) ||
            prefs.getBoolean(KEY_SUBMITTED, false) ||
            state !in setOf("searching", "found")
        ) return

        val root = rootInActiveWindow ?: return
        val visibleText = ArrayList<String>()
        collectVisibleText(root, visibleText, 0)
        val joined = visibleText.joinToString("\n")
        if (!isPairingCodePage(joined)) return

        val code = extractPairingCode(visibleText, joined) ?: return
        // The system pairing dialog shows both "IP address & port" and the
        // six-digit code. Capture the pairing port from that dialog too, so
        // pairing does not depend on mDNS / MulticastLock / AP isolation.
        val endpoint = extractPairingEndpoint(visibleText, joined)
        val host = "127.0.0.1"
        val port = endpoint?.second
            ?: prefs.getInt("found_port", -1).let { if (it > 0) it else -1 }

        // The code can appear before mDNS resolves the pairing port. Queue it
        // immediately; the service will submit it as soon as the endpoint is
        // discovered, and the island overlay shows "正在配对中" meanwhile.
        val editor = prefs.edit()
            .putBoolean(KEY_SUBMITTED, true)
            .putString(AdbPairingService.KEY_PENDING_CODE, code)
            .putLong(AdbPairingService.KEY_CODE_CAPTURED_AT, System.currentTimeMillis())
        if (port > 0) {
            editor.putString("found_host", host)
                .putInt("found_port", port)
                .putString("captured_pair_host", endpoint?.first?.takeIf { it.isNotBlank() } ?: host)
            if (state == "searching") editor.putString("state", "found")
        }
        editor.apply()
        // The pairing service is already running in the foreground. Do NOT call
        // startForegroundService here: on Android 12+ the app is in the background
        // while system Settings is on screen, and background FGS starts are blocked.
        // The running service is notified directly (and also observes the queued
        // code via its SharedPreferences listener).
        if (AdbPairingService.isPairingServiceRunning()) {
            AdbPairingService.notifyPendingCodeQueued()
            setCaptureActive(this, false)
            returnToAppAttempts = 0
            mainHandler.removeCallbacks(returnToAppRunnable)
            mainHandler.postDelayed(returnToAppRunnable, 400L)
        } else {
            try {
                ContextCompat.startForegroundService(
                    this,
                    AdbPairingService.replyIntent(this, host, port, code),
                )
                setCaptureActive(this, false)
                returnToAppAttempts = 0
                mainHandler.removeCallbacks(returnToAppRunnable)
                mainHandler.postDelayed(returnToAppRunnable, 400L)
            } catch (error: Throwable) {
                // Leave the submitted flag set only for the queued prefs path:
                // once the user returns to Saltfish Shell the service listener can
                // still pick it up. Reset so a second event can retry if not running.
                prefs.edit().putBoolean(KEY_SUBMITTED, false).apply()
                Log.w(TAG, "Automatic submission failed; manual pairing remains available", error)
            }
        }
    }

    private fun isPairingCodePage(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        return listOf(
            "pairing code", "pair device with pairing code", "pair with pairing code",
            "pair code", "配对码", "配對碼", "使用配对码", "使用配對碼",
        ).any(value::contains)
    }

    private fun extractPairingEndpoint(nodes: List<String>, joined: String): Pair<String, Int>? {
        val ipPort = Regex(
            "(?<![0-9.])((?:\\d{1,3}\\.){3}\\d{1,3})\\s*[:：]\\s*(\\d{2,5})(?![0-9])",
        ).find(joined)
        if (ipPort != null) {
            val host = ipPort.groupValues[1]
            val port = ipPort.groupValues[2].toIntOrNull()
            if (port != null && port in 1024..65535) return host to port
        }
        val labelledPort = Regex(
            "(?i)(?:port|端口|連接埠)\\s*[:：]?\\s*(\\d{2,5})(?![0-9])",
        ).find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (labelledPort != null && labelledPort in 1024..65535) {
            val ip = Regex("(?<![0-9.])((?:\\d{1,3}\\.){3}\\d{1,3})(?![0-9.])")
                .find(joined)?.groupValues?.getOrNull(1)
            return (ip ?: "127.0.0.1") to labelledPort
        }
        return null
    }

    private fun extractPairingCode(nodes: List<String>, joined: String): String? {
        // Support codes rendered as "123456", "123 456", "123-456", or
        // split across adjacent accessibility text nodes.
        val labelled = Regex(
            "(?i)(?:pairing\\s*code|pair\\s*code|配对码|配對碼|使用配对码|使用配對碼)[^0-9]{0,48}(\\d(?:[\\s-]?\\d){5})",
        ).find(joined)?.groupValues?.getOrNull(1)
        if (labelled != null) {
            labelled.filter(Char::isDigit).takeIf { it.length == 6 }?.let { return it }
        }

        val candidates = nodes.mapNotNull { value ->
            val compact = value.trim()
            when {
                Regex("^\\d{6}$").matches(compact) -> compact
                Regex("^\\s*(\\d{3})[\\s-]?(\\d{3})\\s*$").matches(compact) ->
                    compact.filter(Char::isDigit)
                else -> null
            }
        }.distinct()
        if (candidates.isNotEmpty()) return candidates.singleOrNull()

        // Some OEM dialogs expose the six code digits as six separate text nodes.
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
        mainHandler.removeCallbacks(captureRunnable)
        mainHandler.removeCallbacks(returnToAppRunnable)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(captureRunnable)
        mainHandler.removeCallbacks(returnToAppRunnable)
        super.onDestroy()
    }
}
