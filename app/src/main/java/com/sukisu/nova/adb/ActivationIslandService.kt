package com.sukisu.nova.adb

import com.sukisu.nova.R
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/**
 * 顶部“灵动岛”式引导浮窗，用于免调试激活：
 *  - 第 1 步：打开开发者选项（已开启则自动越过）
 *  - 第 2 步：找到并打开“无线调试”
 *  - 第 3 步：点击“使用配对码配对设备”
 *  - 读取到配对码后显示“正在配对中…”
 *  - 连接成功后胶囊收缩为圆角方块，播放圆圈打对勾动画
 */
class ActivationIslandService : Service() {
    companion object {
        private const val TAG = "SaltfishActivationIsland"
        private const val CHANNEL = "saltfish_activation_island_v1"
        private const val NOTIFICATION_ID = 733
        private const val MAX_LIFETIME_MS = 180_000L
        private const val SUCCESS_HOLD_MS = 2_600L

        fun startIntent(context: Context) = Intent(context, ActivationIslandService::class.java)

        private fun canDrawOverlay(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var islandView: IslandView? = null
    private var finished = false
    private var successShown = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (finished) return
            refreshIsland()
            if (!finished) handler.postDelayed(this, 320L)
        }
    }

    private val stopRunnable = Runnable { stopSelfAndRemove() }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "免调试激活引导", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle("正在引导免调试激活")
            .setContentText("请按顶部灵动岛提示操作，配对将自动完成。")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (!canDrawOverlay(this)) {
            Log.w(TAG, "Overlay permission missing; island fallback is the notification")
            stopSelf()
            return START_NOT_STICKY
        }
        if (islandView == null) attachIsland()
        finished = false
        successShown = false
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
        handler.removeCallbacks(stopRunnable)
        handler.postDelayed(stopRunnable, MAX_LIFETIME_MS)
        return START_NOT_STICKY
    }

    private fun attachIsland() {
        val wm = windowManager ?: return
        val view = IslandView(this)
        val statusBarHeight = resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }?.let { resources.getDimensionPixelSize(it) } ?: dp(28)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight + dp(8)
            alpha = 0f
        }
        try {
            wm.addView(view, params)
            islandView = view
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(220L).start()
        } catch (error: Throwable) {
            Log.w(TAG, "Unable to add island overlay", error)
            stopSelf()
        }
    }

    private fun refreshIsland() {
        val view = islandView ?: return
        val prefs = getSharedPreferences(AdbPairingService.PREFS, MODE_PRIVATE)
        val state = prefs.getString("state", "idle") ?: "idle"
        val devOptionsEnabled = runCatching {
            Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)
        val wirelessEnabled = runCatching {
            Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
        val capturedAt = prefs.getLong(AdbPairingService.KEY_CODE_CAPTURED_AT, 0L)
        val codeCaptured = capturedAt > 0L && System.currentTimeMillis() - capturedAt < 180_000L

        when {
            state == "connected" -> {
                if (!successShown) {
                    successShown = true
                    finished = true
                    handler.removeCallbacks(pollRunnable)
                    view.showSuccess()
                    handler.removeCallbacks(stopRunnable)
                    handler.postDelayed(stopRunnable, SUCCESS_HOLD_MS)
                }
            }
            state == "working" -> view.showPill(IslandView.Mode.PAIRING, "正在配对中…")
            state == "connecting" -> view.showPill(IslandView.Mode.PAIRING, "正在配对中…")
            state == "waiting_wireless" && devOptionsEnabled ->
                view.showPill(IslandView.Mode.STEP_WIRELESS, "第 2 步 · 找到并打开「无线调试」")
            !devOptionsEnabled ->
                view.showPill(IslandView.Mode.STEP_DEVELOPER, "第 1 步 · 打开开发者选项")
            !wirelessEnabled ->
                view.showPill(IslandView.Mode.STEP_WIRELESS, "第 2 步 · 找到并打开「无线调试」")
            codeCaptured || state == "found" && prefs.getBoolean("auto_capture_submitted", false) ->
                view.showPill(IslandView.Mode.PAIRING, "正在配对中…")
            state == "failed" && prefs.getBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false) ->
                view.showPill(IslandView.Mode.STEP_WIRELESS, "第 2 步 · 找到并打开「无线调试」")
            state == "failed" ->
                view.showPill(IslandView.Mode.STEP_PAIR_CODE, "第 3 步 · 重新点击「使用配对码配对设备」")
            else ->
                view.showPill(IslandView.Mode.STEP_PAIR_CODE, "第 3 步 · 点击「使用配对码配对设备」")
        }
    }

    private fun stopSelfAndRemove() {
        finished = true
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(stopRunnable)
        islandView?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        islandView = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finished = true
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(stopRunnable)
        islandView?.let { runCatching { windowManager?.removeView(it) } }
        islandView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics,
    ).toInt()

    /**
     * Custom-drawn island: a pill that morphs into a rounded square with an
     * animated circle-check. Everything is Canvas-drawn so it works on
     * Android 10+ without needing RenderEffect/Blur APIs.
     */
    private class IslandView(context: Context) : View(context) {
        enum class Mode { STEP_DEVELOPER, STEP_WIRELESS, STEP_PAIR_CODE, PAIRING }

        private val density = resources.displayMetrics.density
        private val pillHeight = 44f * density
        private val successSize = 60f * density
        private val horizontalPadding = 20f * density
        private val dotSize = 8f * density
        private val dotGap = 10f * density
        private val maxPillWidth = resources.displayMetrics.widthPixels - 36f * density

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F216171E")
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = Color.parseColor("#33FFFFFF")
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF5AD1C4")
        }
        private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor("#FF7CE7D8")
        }
        private val spinnerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            color = Color.parseColor("#33FFFFFF")
        }
        private val successCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF30D158")
        }
        private val successRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = Color.parseColor("#66FFFFFF")
        }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }
        private val rect = RectF()
        private val checkPath = Path()
        private val checkMeasure = PathMeasure()
        private val checkSegment = Path()

        private var currentText = ""
        private var currentMode = Mode.STEP_DEVELOPER
        private var textWidth = 0f
        private var currentWidth = 280f * density
        private var currentHeight = pillHeight
        private var morph = 0f
        private var checkProgress = 0f
        private var checkScale = 1f
        private var spinnerAngle = 0f
        private var successMode = false
        private var morphAnimator: ValueAnimator? = null
        private var checkAnimator: ValueAnimator? = null
        private var spinnerAnimator: ValueAnimator? = null

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            elevation = 14f * density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, min(view.width, view.height) / 2f)
                }
            }
        }

        fun showPill(mode: Mode, text: String) {
            if (successMode) return
            val changed = mode != currentMode || text != currentText
            if (!changed) return
            currentMode = mode
            currentText = text
            textWidth = textPaint.measureText(text)
            val desired = horizontalPadding * 2f + dotSize + dotGap + textWidth
            currentWidth = min(max(desired, 150f * density), maxPillWidth)
            currentHeight = pillHeight
            updateSpinner()
            requestLayout()
            invalidate()
        }

        fun showSuccess() {
            if (successMode) return
            successMode = true
            updateSpinner()
            val startWidth = currentWidth
            val startHeight = currentHeight
            morphAnimator?.cancel()
            morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 420L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    morph = it.animatedValue as Float
                    currentWidth = lerp(startWidth, successSize, morph)
                    currentHeight = lerp(startHeight, successSize, morph)
                    requestLayout()
                    invalidate()
                }
                start()
            }
            checkAnimator?.cancel()
            checkAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 360L
                startDelay = 200L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    checkProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            // Small pop after the morph lands.
            postDelayed({
                ValueAnimator.ofFloat(0.82f, 1f).apply {
                    duration = 320L
                    interpolator = OvershootInterpolator(1.6f)
                    addUpdateListener {
                        checkScale = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }, 230L)
            val glow = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 600L
                addUpdateListener { invalidate() }
                start()
            }
            glow.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    invalidate()
                }
            })
        }

        private fun updateSpinner() {
            val needSpinner = !successMode && currentMode == Mode.PAIRING
            if (needSpinner && spinnerAnimator == null) {
                spinnerAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = 900L
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener {
                        spinnerAngle = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else if (!needSpinner) {
                spinnerAnimator?.cancel()
                spinnerAnimator = null
                spinnerAngle = 0f
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                currentWidth.toInt().coerceAtLeast(1),
                currentHeight.toInt().coerceAtLeast(1),
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val m = successMode && morph > 0.55f

            val radius = if (successMode) {
                lerp(h / 2f, successSize * 0.28f, morph)
            } else {
                h / 2f
            }
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            val borderRect = RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f)
            canvas.drawRoundRect(borderRect, radius, radius, borderPaint)

            if (m) {
                drawSuccess(canvas, w, h)
                return
            }

            val centerY = h / 2f
            val startX = horizontalPadding
            val textBaseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
            if (currentMode == Mode.PAIRING) {
                val cx = startX + dotSize / 2f
                val r = 7f * density
                canvas.drawCircle(cx, centerY, r, spinnerTrackPaint)
                canvas.drawArc(cx - r, centerY - r, cx + r, centerY + r, spinnerAngle - 90f, 250f, false, spinnerPaint)
                canvas.drawText(
                    clipText(currentWidth - startX - dotSize - dotGap - horizontalPadding),
                    startX + dotSize + dotGap,
                    textBaseline,
                    textPaint,
                )
            } else {
                canvas.drawCircle(startX + dotSize / 2f, centerY, dotSize / 2f, dotPaint)
                canvas.drawText(
                    clipText(currentWidth - startX - dotSize - dotGap - horizontalPadding),
                    startX + dotSize + dotGap,
                    textBaseline,
                    textPaint,
                )
            }
        }

        private fun clipText(available: Float): String {
            if (textPaint.measureText(currentText) <= available) return currentText
            var end = currentText.length
            while (end > 1 && textPaint.measureText(currentText, 0, end) + textPaint.measureText("…") > available) {
                end--
            }
            return currentText.substring(0, end) + "…"
        }

        private fun drawSuccess(canvas: Canvas, w: Float, h: Float) {
            val cx = w / 2f
            val cy = h / 2f
            val baseRadius = min(w, h) / 2f
            val circleRadius = (baseRadius - 7f * density) * checkScale
            canvas.drawCircle(cx, cy, circleRadius + 2f * density, successRingPaint)
            canvas.drawCircle(cx, cy, circleRadius, successCirclePaint)

            val inner = circleRadius * 0.9f
            checkPath.reset()
            checkPath.moveTo(cx - inner * 0.38f, cy + inner * 0.02f)
            checkPath.lineTo(cx - inner * 0.08f, cy + inner * 0.32f)
            checkPath.lineTo(cx + inner * 0.42f, cy - inner * 0.30f)
            checkMeasure.setPath(checkPath, false)
            checkSegment.reset()
            val length = checkMeasure.length
            checkMeasure.getSegment(0f, length * checkProgress.coerceIn(0f, 1f), checkSegment, true)
            canvas.drawPath(checkSegment, checkPaint)
        }

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

        override fun onDetachedFromWindow() {
            morphAnimator?.cancel()
            checkAnimator?.cancel()
            spinnerAnimator?.cancel()
            super.onDetachedFromWindow()
        }
    }
}