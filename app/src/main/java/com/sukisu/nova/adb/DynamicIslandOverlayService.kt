package com.sukisu.nova.adb

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputFilter
import android.util.TypedValue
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

    private val islandListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshIsland() }
    private val pairingListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshIsland() }

    override fun onCreate() {
        super.onCreate()
        islandPrefs.registerOnSharedPreferenceChangeListener(islandListener)
        pairingPrefs.registerOnSharedPreferenceChangeListener(pairingListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshIsland()
        return START_STICKY
    }

    private fun refreshIsland() {
        val state = pairingPrefs.getString("state", "idle") ?: "idle"
        val previousState = lastPairingState
        lastPairingState = state
        val pairingActive = state in setOf("searching", "found", "working", "connecting", "success", "connected", "failed")
        val persistent = islandPrefs.getBoolean("persistent", false)
        val manuallyEnabled = islandPrefs.getBoolean("enabled", false)
        // Always prefer the island while pairing, even if the user has not enabled
        // a permanently visible island. Outside pairing, respect the appearance setting.
        if (Build.VERSION.SDK_INT < 26 || !Settings.canDrawOverlays(this) || (!pairingActive && !manuallyEnabled) || (!pairingActive && !persistent)) {
            removeIsland()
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
        codeInput?.visibility = if (state == "found") View.VISIBLE else View.GONE
        submitButton?.visibility = if (state == "found") View.VISIBLE else View.GONE
        if (state == "found") {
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
                codeInput?.let { input ->
                    input.post {
                        input.requestFocus()
                        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            } else if (state != "found" && previousState == "found") {
                (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(codeInput?.windowToken, 0)
                codeInput?.clearFocus()
            }
        }.onFailure { stopSelf() }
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
                val code = input.text?.toString().orEmpty()
                val port = pairingPrefs.getInt("found_port", -1)
                if (code.length == 6 && port > 0) {
                    runCatching {
                        ContextCompat.startForegroundService(this@DynamicIslandOverlayService,
                            AdbPairingService.replyIntent(this@DynamicIslandOverlayService, port, code))
                        pairingPrefs.edit().putString("state", "working").apply()
                        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                            ?.hideSoftInputFromWindow(input.windowToken, 0)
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

    private fun removeIsland() {
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(codeInput?.windowToken, 0)
        codeInput?.clearFocus()
        container?.let { view ->
            runCatching { if (view.parent != null) windowManager.removeView(view) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        islandPrefs.unregisterOnSharedPreferenceChangeListener(islandListener)
        pairingPrefs.unregisterOnSharedPreferenceChangeListener(pairingListener)
        removeIsland()
        container = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
