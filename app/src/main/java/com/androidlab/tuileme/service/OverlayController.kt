package com.androidlab.tuileme.service

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.OtaEvaluation
import com.androidlab.tuileme.data.OtaEvaluator
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.OtaStateSnapshot
import com.androidlab.tuileme.data.WaitPhase
import com.androidlab.tuileme.databinding.CarOverlayBinding
import com.androidlab.tuileme.ui.CarDashboardActivity
import com.androidlab.tuileme.ui.widgets.RollingNumberView
import com.androidlab.tuileme.util.PermissionUtil
import java.util.Locale
import kotlin.math.abs

/**
 * 车机悬浮窗：等待态琥珀胶囊（大号毫秒倒计时），确认态整条切蓝呼吸闪烁「难道说！！！」。
 *
 * - 由 [OtaMonitorService] 持有并驱动；[update] 传入最新 core 快照，[destroy] 随 Service 销毁。
 * - 仅当 `store.overlayEnabled && PermissionUtil.canDrawOverlays` 时才 addView；权限被收回立即优雅隐藏。
 * - 倒计时用 Choreographer 逐帧刷新；确认闪烁 320ms 半周期（约 1.56Hz）；减少动效时静态蓝、数字照常更新。
 * - 点按（非拖动）通过 PendingIntent 打开 MainActivity（NEW_TASK | CLEAR_TOP）；可上下左右拖动。
 */
class OverlayController(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val repo = OtaRepository.get(appContext)
    private val store = repo.store
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = appContext.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop

    private var binding: CarOverlayBinding? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var shown = false
    private var destroyed = false
    private var lastSnapshot: OtaStateSnapshot? = null
    private var lastConfirmed = false
    private var lastReduceMotion = false

    private var tickerRunning = false
    private var blinkAnimator: ValueAnimator? = null
    private var blinkDrawable: GradientDrawable? = null

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var openIntent: PendingIntent? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!tickerRunning || destroyed) return
            val b = binding
            val snap = lastSnapshot
            if (b != null && snap != null) {
                try {
                    updateTimeTexts(b, snap, System.currentTimeMillis())
                } catch (_: Throwable) {
                    // 单帧异常不影响后续帧
                }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * 用最新快照刷新悬浮窗；由 Service 在启动、OtaStateBus 变更、每秒循环时调用。
     * 配置关闭或权限缺失时自动隐藏，不抛异常。
     */
    fun update(snapshot: OtaStateSnapshot) {
        if (destroyed) return
        lastSnapshot = snapshot
        if (!store.overlayEnabled || !PermissionUtil.canDrawOverlays(appContext)) {
            hideInternal()
            return
        }
        if (!ensureShown()) return
        try {
            render(snapshot, System.currentTimeMillis())
        } catch (t: Throwable) {
            Log.w(TAG, "render failed: ${t.javaClass.simpleName}")
        }
    }

    /** Service onDestroy 调用：停止逐帧刷新/闪烁动画、移除悬浮窗。 */
    fun destroy() {
        destroyed = true
        lastSnapshot = null
        hideInternal()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureShown(): Boolean {
        if (shown && binding != null) return true
        val b = try {
            CarOverlayBinding.inflate(LayoutInflater.from(appContext))
        } catch (t: Throwable) {
            Log.w(TAG, "inflate failed: ${t.javaClass.simpleName}")
            return false
        }
        val root = b.root
        // RollingNumberView：主倒计时 320ms 翻页；毫秒 0 + animate=false 逐帧精确 snap。方向在 updateTimeTexts 按阶段设置。
        b.tvOverlayMain.setRollDuration(ROLL_MAIN_MS)
        b.tvOverlayMs.setRollDuration(0L)
        b.tvOverlayMs.setAnimationsEnabled(false)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(20f)
            // 让出顶栏（设置按钮所在区域）与状态栏；可拖动到任意安全位置
            y = dp(76f) + statusBarHeight()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        root.setOnClickListener { sendOpenApp() }
        root.setOnTouchListener { v, event -> handleTouch(v, event) }
        try {
            windowManager.addView(root, params)
        } catch (t: Throwable) {
            // 权限被撤销 / 窗口令牌异常：不添加、不崩
            Log.w(TAG, "addView failed: ${t.javaClass.simpleName}")
            binding = null
            layoutParams = null
            shown = false
            return false
        }
        binding = b
        layoutParams = params
        shown = true
        lastConfirmed = false
        lastReduceMotion = false
        startTicker()
        return true
    }

    private fun hideInternal() {
        stopTicker()
        cancelBlink()
        val b = binding
        if (b != null && shown) {
            try {
                windowManager.removeView(b.root)
            } catch (t: Throwable) {
                Log.w(TAG, "removeView failed: ${t.javaClass.simpleName}")
            }
        }
        binding = null
        layoutParams = null
        shown = false
        lastConfirmed = false
        lastReduceMotion = false
    }

    // ------------------------------------------------------------ touch / click

    private fun handleTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = layoutParams?.x ?: 0
                startY = layoutParams?.y ?: 0
                dragging = false
                v.isPressed = true
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                if (dragging) {
                    val p = layoutParams ?: return true
                    val (screenW, screenH) = screenSize()
                    val w = v.width.coerceAtLeast(1)
                    val h = v.height.coerceAtLeast(1)
                    val maxX = (screenW - w).coerceAtLeast(0)
                    val maxY = (screenH - h).coerceAtLeast(0)
                    // Gravity.END：x 是距右边缘的偏移，向右拖 → x 减小
                    val nx = (startX - dx.toInt()).coerceIn(0, maxX)
                    val ny = (startY + dy.toInt()).coerceIn(0, maxY)
                    if (nx != p.x || ny != p.y) {
                        p.x = nx
                        p.y = ny
                        try {
                            windowManager.updateViewLayout(v, p)
                        } catch (_: Throwable) {
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                v.isPressed = false
                val wasDrag = dragging
                dragging = false
                if (!wasDrag) v.performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                dragging = false
                return true
            }
        }
        return false
    }

    private fun sendOpenApp() {
        try {
            val pi = openIntent ?: PendingIntent.getActivity(
                appContext,
                0,
                Intent(appContext, CarDashboardActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { openIntent = it }
            pi.send()
        } catch (t: Throwable) {
            Log.w(TAG, "open app failed: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------ render

    private fun render(snap: OtaStateSnapshot, now: Long) {
        val b = binding ?: return
        val eval = evalAt(snap, now)
        val confirmed = eval?.phase == WaitPhase.CONFIRMED || snap.confirmedRecord != null
        val reduceMotion = store.reduceMotion
        // 减少动效时关闭翻页（静态切换）；系统动画缩放由 widget 内部自动检测并降级为 snap
        b.tvOverlayMain.setAnimationsEnabled(!reduceMotion)

        if (confirmed != lastConfirmed || (confirmed && reduceMotion != lastReduceMotion)) {
            lastConfirmed = confirmed
            lastReduceMotion = reduceMotion
            applyConfirmedAppearance(b, confirmed, reduceMotion)
        }

        if (confirmed) {
            val rec = snap.confirmedRecord ?: snap.record
            val version = rec?.version?.trim().orEmpty()
            setText(
                b.tvOverlayConfirmedSub,
                if (version.isNotEmpty()) {
                    appContext.getString(R.string.car_overlay_confirmed_sub, version)
                } else {
                    appContext.getString(R.string.car_overlay_confirmed_sub_unknown)
                }
            )
            b.root.contentDescription = appContext.getString(R.string.car_overlay_cd_confirmed)
            return
        }

        val record = snap.record
        val old = record?.hasUpdate == true && eval?.hasOldUpdate == true
        val unverifiable = record?.hasUpdate == true && eval?.hasUnverifiableUpdate == true
        val tagRes = when {
            old -> R.string.car_overlay_old_tag
            unverifiable -> R.string.car_overlay_unverifiable_tag
            snap.lastError != null -> R.string.car_overlay_error_tag
            else -> 0
        }
        if (tagRes != 0) {
            b.tvOverlayTag.visibility = View.VISIBLE
            setText(b.tvOverlayTag, appContext.getString(tagRes))
        } else {
            b.tvOverlayTag.visibility = View.GONE
        }

        b.viewOverlayDot.visibility = View.VISIBLE
        b.viewOverlayDot.setBackgroundResource(R.drawable.bg_car_dot_amber)
        b.tvOverlayKicker.setTextColor(ContextCompat.getColor(appContext, R.color.amber_soft))
        setText(
            b.tvOverlayKicker,
            appContext.getString(
                if (eval?.phase == WaitPhase.WINDOW_OPEN) R.string.car_overlay_window_kicker
                else R.string.car_overlay_wait_kicker
            )
        )
        b.rowOverlayTime.visibility = View.VISIBLE
        b.tvOverlayConfirmed.visibility = View.GONE
        b.tvOverlayConfirmedSub.visibility = View.GONE
        b.root.contentDescription = appContext.getString(R.string.car_overlay_cd_wait)
        updateTimeTexts(b, snap, now)
    }

    private fun applyConfirmedAppearance(
        b: CarOverlayBinding,
        confirmed: Boolean,
        reduceMotion: Boolean,
    ) {
        if (confirmed) {
            b.viewOverlayDot.visibility = View.GONE
            b.tvOverlayTag.visibility = View.GONE
            setText(b.tvOverlayKicker, appContext.getString(R.string.car_overlay_confirmed_kicker))
            b.tvOverlayKicker.setTextColor(Color.WHITE)
            b.rowOverlayTime.visibility = View.GONE
            b.tvOverlayConfirmed.visibility = View.VISIBLE
            b.tvOverlayConfirmedSub.visibility = View.VISIBLE
            if (reduceMotion) {
                // 减少动效：静态蓝，仍保留「难道说！！！」与毫秒级文字
                cancelBlink()
                b.root.setBackgroundResource(R.drawable.bg_car_overlay_blue)
            } else {
                startBlink(b)
            }
        } else {
            cancelBlink()
            b.root.setBackgroundResource(R.drawable.bg_car_overlay_wait)
            b.viewOverlayDot.visibility = View.VISIBLE
            b.viewOverlayDot.setBackgroundResource(R.drawable.bg_car_dot_amber)
            b.tvOverlayKicker.setTextColor(ContextCompat.getColor(appContext, R.color.amber_soft))
            b.rowOverlayTime.visibility = View.VISIBLE
            b.tvOverlayConfirmed.visibility = View.GONE
            b.tvOverlayConfirmedSub.visibility = View.GONE
        }
    }

    private fun updateTimeTexts(b: CarOverlayBinding, snap: OtaStateSnapshot, now: Long) {
        val eval = evalAt(snap, now) ?: return
        if (eval.phase == WaitPhase.CONFIRMED || snap.confirmedRecord != null) return
        val total = (if (eval.phase == WaitPhase.WINDOW_OPEN) eval.elapsedSincePlanMillis else eval.remainingMillis)
            .coerceAtLeast(0L)
        val secs = total / 1000L
        val days = secs / 86400L
        val hours = (secs % 86400L) / 3600L
        val minutes = (secs % 3600L) / 60L
        val seconds = secs % 60L
        val dayText = appContext.getString(R.string.car_overlay_days, two(days))
        val hms = appContext.getString(R.string.car_overlay_hms, two(hours), two(minutes), two(seconds))
        // 仅当显示值变化时 setValue：主串每秒最多翻一次（320ms 翻页不会重叠）；毫秒每帧 snap。
        val mainText = "$dayText $hms"
        if (b.tvOverlayMain.text?.toString() != mainText) {
            b.tvOverlayMain.setRollDirection(
                if (eval.phase == WaitPhase.WINDOW_OPEN) {
                    RollingNumberView.RollDirection.UP
                } else {
                    RollingNumberView.RollDirection.DOWN
                }
            )
            b.tvOverlayMain.setValue(mainText, animate = true)
        }
        val msText = appContext.getString(R.string.car_overlay_ms, (total % 1000L).toString().padStart(3, '0'))
        if (b.tvOverlayMs.text?.toString() != msText) {
            b.tvOverlayMs.setValue(msText, animate = false)
        }
    }

    private fun evalAt(snap: OtaStateSnapshot, now: Long): OtaEvaluation? {
        val model = snap.model ?: return null
        return OtaEvaluator.evaluate(snap.confirmedRecord ?: snap.record, model, now)
    }

    private fun startBlink(b: CarOverlayBinding) {
        cancelBlink()
        val bright = ContextCompat.getColor(appContext, R.color.car_flash_bright)
        val deep = ContextCompat.getColor(appContext, R.color.car_flash_deep)
        val drawable = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(bright, deep),
        ).apply {
            cornerRadius = dp(26f).toFloat()
            setStroke(dp(1.5f).coerceAtLeast(1), 0xCCFFFFFF.toInt())
        }
        blinkDrawable = drawable
        b.root.background = drawable
        val evaluator = ArgbEvaluator()
        blinkAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val top = evaluator.evaluate(f, bright, deep) as Int
                val bottom = evaluator.evaluate(f, deep, bright) as Int
                blinkDrawable?.colors = intArrayOf(top, bottom)
            }
            start()
        }
    }

    private fun cancelBlink() {
        try {
            blinkAnimator?.cancel()
        } catch (_: Throwable) {
        }
        blinkAnimator = null
        blinkDrawable = null
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopTicker() {
        if (!tickerRunning) return
        tickerRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    // ------------------------------------------------------------ helpers

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun statusBarHeight(): Int {
        val id = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id <= 0) return 0
        return try {
            appContext.resources.getDimensionPixelSize(id)
        } catch (_: Throwable) {
            0
        }
    }

    private fun dp(value: Float): Int = (value * density + 0.5f).toInt()

    private fun two(value: Long): String = String.format(Locale.US, "%02d", value)

    private fun setText(tv: TextView, text: CharSequence) {
        if (tv.text?.toString() != text.toString()) tv.text = text
    }

    private companion object {
        const val TAG = "OverlayController"

        /** 悬浮窗主倒计时（含秒）翻页时长；毫秒恒为 0（snap）。 */
        const val ROLL_MAIN_MS = 320L
    }
}
