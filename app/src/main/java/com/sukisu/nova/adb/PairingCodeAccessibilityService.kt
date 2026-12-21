package com.sukisu.nova.adb

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !prefs.getBoolean(KEY_ACTIVE, false)) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return

        // OEM Settings packages normally retain "settings" in their package name.
        // Keep this allow-filter in addition to the active-session flag so the
        // service never parses arbitrary app content.
        val sourcePackage = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (!sourcePackage.contains("settings") && !sourcePackage.contains("systemui")) return

        // Settings often builds the pairing dialog in several accessibility
        // updates. Retry briefly so a partially populated node tree is not missed.
        mainHandler.removeCallbacks(captureRunnable)
        mainHandler.post(captureRunnable)
        mainHandler.postDelayed(captureRunnable, 180L)
        mainHandler.postDelayed(captureRunnable, 420L)
    }

    private fun capturePairingCode() {
        if (!prefs.getBoolean(KEY_ACTIVE, false) ||
            prefs.getBoolean(KEY_SUBMITTED, false) ||
            prefs.getString("state", "idle") != "found"
        ) return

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
            ContextCompat.startForegroundService(
                this,
                AdbPairingService.replyIntent(this, host, port, code),
            )
            setCaptureActive(this, false)

            // Open the app directly after submitting. A fixed number of BACK
            // actions is OEM-dependent and can accidentally leave the app too.
            mainHandler.postDelayed({
                runCatching {
                    val launch = packageManager.getLaunchIntentForPackage(packageName)
                    if (launch != null) {
                        launch.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                        startActivity(launch)
                    } else {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }.onFailure {
                    Log.w(TAG, "Unable to return to Saltfish Shell after pairing submission", it)
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }, 320L)
        } catch (error: Throwable) {
            prefs.edit().putBoolean(KEY_SUBMITTED, false).apply()
            Log.w(TAG, "Automatic submission failed; manual pairing remains available", error)
        }
    }

    private fun isPairingCodePage(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        return listOf(
            "pairing code", "pair device with pairing code", "pair with pairing code",
            "pair code", "配对码", "配對碼", "使用配对码", "使用配對碼",
        ).any(value::contains)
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
            Regex("^\\s*(\\d{3})[\\s-]?(\\d{3})\\s*$").matchEntire(value)?.let {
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

    override fun onInterrupt() {
        mainHandler.removeCallbacks(captureRunnable)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(captureRunnable)
        super.onDestroy()
    }
}
