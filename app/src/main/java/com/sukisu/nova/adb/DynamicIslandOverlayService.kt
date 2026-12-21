package com.sukisu.nova.adb

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.util.TypedValue
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.content.Context.INPUT_METHOD_SERVICE
import android.view.View
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.text.InputType
import androidx.core.content.ContextCompat
import com.sukisu.nova.R
import com.sukisu.nova.ui.MainActivity

class DynamicIslandOverlayService : Service() {
    private val islandPrefs by lazy { getSharedPreferences("saltfish_dynamic_island", MODE_PRIVATE) }
    private val pairingPrefs by lazy { getSharedPreferences(AdbPairingService.PREFS, MODE_PRIVATE) }
    private val windowManager by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private var container: LinearLayout? = null
    private var statusView: TextView? = null
    private var codeInput: EditText? = null
    private var submitButton: Button? = null
    private var params: LayoutParams? = null
    private var lastPairingState: String? = null
    private var foregroundActive = false
    private var codeEntryRequested = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideCompletedRunnable = Runnable {
        val state = pairingPrefs.getString("state", "idle") ?: "idle"
        val manuallyEnabled = islandPrefs.getBoolean("enabled", false) && islandPrefs.getBoolean("persistent", false)
        if (state in setOf("success", "connected", "failed") && !manuallyEnabled) {
            removeIsland()
            stopForegroundIfNeeded()
            stopSelf()
        }
    }

    companion object {
        private const val CHANNEL_ID = "saltfish_dynamic_island"
        private const val NOTIFICATION_ID = 7312
    }

    private val islandListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshIsland() }
    private val pairingListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshIsland() }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.island_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
            )
        }
        islandPrefs.registerOnSharedPreferenceChangeListener(islandListener)
        pairingPrefs.registerOnSharedPreferenceChangeListener(pairingListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshIsland()
        val state = pairingPrefs.getString("state", "idle") ?: "idle"
        val active = state in setOf("searching", "found", "working", "connecting") ||
            islandPrefs.getBoolean("enabled", false) && islandPrefs.getBoolean("persistent", false)
        return if (active && Settings.canDrawOverlays(this)) START_STICKY else START_NOT_STICKY
    }

    private fun refreshIsland() {
        val state = pairingPrefs.getString("state", "idle") ?: "idle"
        val previousState = lastPairingState
        lastPairingState = state
        val pairingActive = state in setOf("searching", "found", "working", "connecting")
        val completed = state in setOf("success", "connected", "failed")
        val manuallyEnabled = islandPrefs.getBoolean("enabled", false) && islandPrefs.getBoolean("persistent", false)
        val overlayAllowed = Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(this)
        if (completed && !manuallyEnabled) {
            // Keep the result visible briefly so success/failure is not hidden by
            // the immediate end of the pairing foreground session.
            mainHandler.removeCallbacks(hideCompletedRunnable)
            mainHandler.postDelayed(hideCompletedRunnable, 4_500L)
        } else {
            mainHandler.removeCallbacks(hideCompletedRunnable)
        }
        val shouldShow = manuallyEnabled || pairingActive || completed
        if (overlayAllowed && shouldShow) ensureForeground()
        else stopForegroundIfNeeded()
        // Always prefer the island while pairing. Keep a short completion result
        // after pairing, then return to the user's persistent-display preference.
        if (!overlayAllowed || !shouldShow) {
            removeIsland()
            stopForegroundIfNeeded()
            stopSelf()
            return
        }
        ensureIsland()
        val widthFraction = islandPrefs.getFloat("length", 0.78f).coerceIn(0.45f, 1f)
        val scale = islandPrefs.getFloat("size", 1f).coerceIn(0.75f, 1.3f)
        val displayWidth = resources.displayMetrics.widthPixels
        params?.width = (displayWidth * widthFraction).toInt()
        params?.gravity = if (islandPrefs.getString("position", "top") == "bottom") {
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        } else {
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
        params?.y = dp(42)
        statusView?.textSize = 13f * scale
        statusView?.text = getString(
            when (state) {
                "searching" -> R.string.pairing_island_searching
                "found" -> R.string.pairing_island_found
                "working", "connecting" -> R.string.pairing_island_working
                "success", "connected" -> R.string.pairing_island_success
                "failed" -> R.string.pairing_island_failed
                else -> R.string.pairing_island_ready
            },
        )
        if (state != "found") codeEntryRequested = false
        codeInput?.visibility = if (state == "found" && codeEntryRequested) View.VISIBLE else View.GONE
        submitButton?.visibility = if (state == "found") View.VISIBLE else View.GONE
        submitButton?.text = getString(if (codeEntryRequested) R.string.pairing_submit_code else R.string.pairing_enter_code)
        if (state == "found" && codeEntryRequested) {
            params?.flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            params?.flags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        runCatching {
            val view = container ?: return
            val layoutParams = params ?: return
            if (view.parent == null) {
                windowManager.addView(view, layoutParams)
            } else {
                windowManager.updateViewLayout(view, layoutParams)
            }
            if (state == "found" && previousState != "found") {
                codeEntryRequested = false
                codeInput?.clearFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(codeInput?.windowToken, 0)
            } else if (state != "found" && previousState == "found") {
                (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(codeInput?.windowToken, 0)
                codeInput?.clearFocus()
            }
        }.onFailure { error ->
            // Opening Android Developer Options temporarily backgrounds the app. Keep the
            // foreground service alive if an overlay update is rejected, so the
            // pairing listener can retry when the pairing state changes.
            Log.w("SaltfishDynamicIsland", "Unable to update pairing overlay", error)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val state = pairingPrefs.getString("state", "idle") ?: "idle"
        val pairingActive = state in setOf("searching", "found", "working", "connecting")
        val manuallyEnabled = islandPrefs.getBoolean("enabled", false) && islandPrefs.getBoolean("persistent", false)
        if (Settings.canDrawOverlays(this) && (pairingActive || manuallyEnabled)) {
            runCatching {
                val restart = Intent(applicationContext, DynamicIslandOverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(restart)
                } else {
                    startService(restart)
                }
            }.onFailure { Log.w("SaltfishDynamicIsland", "Unable to restart overlay service", it) }
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun ensureIsland() {
        if (container != null) return
        val scale = islandPrefs.getFloat("size", 1f).coerceIn(0.75f, 1.3f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp((16 * scale).toInt()), dp((10 * scale).toInt()), dp((16 * scale).toInt()), dp((10 * scale).toInt()))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(36).toFloat()
                setColor(Color.rgb(24, 24, 30))
                setStroke(dp(1), Color.argb(55, 255, 255, 255))
            }
        }
        val status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * scale)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(4), dp(4))
            isClickable = true
            setOnClickListener { openApp() }
        }
        val input = EditText(this).apply {
            hint = getString(R.string.pairing_input_hint)
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            textSize = 16f * scale
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            isSingleLine = true
            visibility = View.GONE
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val button = Button(this).apply {
            text = getString(R.string.pairing_enter_code)
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener {
                if (!codeEntryRequested) {
                    codeEntryRequested = true
                    refreshIsland()
                    input.post {
                        input.requestFocus()
                        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                    }
                    return@setOnClickListener
                }
                val code = input.text?.toString().orEmpty()
                val host = pairingPrefs.getString("found_host", "").orEmpty()
                val port = pairingPrefs.getInt("found_port", -1)
                if (code.length == 6 && host.isNotBlank() && port > 0) {
                    runCatching {
                        ContextCompat.startForegroundService(this@DynamicIslandOverlayService,
                            AdbPairingService.replyIntent(this@DynamicIslandOverlayService, host, port, code))
                        pairingPrefs.edit().putString("state", "working").apply()
                        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                            ?.hideSoftInputFromWindow(input.windowToken, 0)
                    }.onFailure { error ->
                        statusView?.text = getString(R.string.pairing_start_failed)
                        Log.w("SaltfishDynamicIsland", "Unable to submit pairing code", error)
                    }
                }
            }
        }
        root.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        container = root
        statusView = status
        codeInput = input
        submitButton = button
        params = LayoutParams(
            (resources.displayMetrics.widthPixels * islandPrefs.getFloat("length", 0.78f)).toInt(),
            LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(42)
        }
    }

    private fun ensureForeground() {
        if (foregroundActive) return
        val openApp = PendingIntent.getActivity(
            this,
            7312,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.island_notification_title))
            .setContentText(getString(R.string.island_notification_summary))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        foregroundActive = true
    }

    private fun stopForegroundIfNeeded() {
        if (!foregroundActive) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundActive = false
    }

    private fun removeIsland() {
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(codeInput?.windowToken, 0)
        codeInput?.clearFocus()
        container?.let { view ->
            runCatching { if (view.parent != null) windowManager.removeView(view) }
        }
    }

    private fun openApp() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }.onFailure { Log.w("SaltfishDynamicIsland", "Unable to open Saltfish Shell", it) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        mainHandler.removeCallbacks(hideCompletedRunnable)
        islandPrefs.unregisterOnSharedPreferenceChangeListener(islandListener)
        pairingPrefs.unregisterOnSharedPreferenceChangeListener(pairingListener)
        removeIsland()
        stopForegroundIfNeeded()
        container = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
