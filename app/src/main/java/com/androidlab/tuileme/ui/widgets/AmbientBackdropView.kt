package com.androidlab.tuileme.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 「推了么」深夜车库氛围背景。
 *
 * 铺满自身 bounds：深墨蓝黑渐变 + 琥珀（等待）/ 电光蓝（确认）柔光球 + 极淡点阵
 * + 缓慢上浮的微粒。全部用 Canvas 渐变、圆与点绘制，不使用 BlurMaskFilter，
 * 不申请任何权限，也不读取外部资源，可任意尺寸使用。
 *
 * 用法（XML）：
 * ```
 * <com.androidlab.tuileme.ui.widgets.AmbientBackdropView
 *     android:layout_width="match_parent"
 *     android:layout_height="match_parent" />
 * ```
 * 代码里按语义切换：
 * ```
 * backdrop.setMood(AmbientBackdropView.Mood.AMBER)   // 还在等
 * backdrop.setMood(AmbientBackdropView.Mood.BLUE)    // 推了 / 确认
 * backdrop.setMotionEnabled(false)                   // 设置里的「减少动效」
 * ```
 *
 * 动效只在 attached + 可见 + motionEnabled 时由 Choreographer 驱动，约 30fps 量化降帧；
 * 不可见或 detached 时自动停止回调，无泄漏。motionEnabled=false 时停留在当前静态帧。
 */
class AmbientBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 语义色：AMBER = 还在等（默认）；BLUE = 推了 / 确认。 */
    enum class Mood { AMBER, BLUE }

    private var mood: Mood = Mood.AMBER
    private var motionEnabled: Boolean = true

    private val density: Float = resources.displayMetrics.density

    // ---- 画笔（全部在初始化时创建，onDraw 中零分配） ----
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coolGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val emberGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accentGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val moteHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // ---- 几何（尺寸变化时重建；绘制只读） ----
    private var geometryReady = false
    private var orbCenterX = 0f
    private var orbCenterY = 0f
    private var orbRadius = 0f
    private var emberCenterX = 0f
    private var emberCenterY = 0f
    private var emberRadius = 0f
    private var coolCenterX = 0f
    private var coolCenterY = 0f
    private var coolRadius = 0f
    private var dotsBase: FloatArray = FloatArray(0)
    private var dotsAccent: FloatArray = FloatArray(0)

    // ---- 微粒（归一化参数，启动时固定种子生成） ----
    private val moteX = FloatArray(MOTE_COUNT)
    private val moteY = FloatArray(MOTE_COUNT)
    private val moteSpeed = FloatArray(MOTE_COUNT)
    private val moteSway = FloatArray(MOTE_COUNT)
    private val moteSwaySpeed = FloatArray(MOTE_COUNT)
    private val motePhase = FloatArray(MOTE_COUNT)
    private val moteRadius = FloatArray(MOTE_COUNT)
    private val moteAlpha = FloatArray(MOTE_COUNT)
    private val moteAccent = BooleanArray(MOTE_COUNT)

    // ---- 动效时钟 ----
    private val choreographer: Choreographer by lazy(LazyThreadSafetyMode.NONE) {
        Choreographer.getInstance()
    }
    private var frameScheduled = false
    private var lastFrameNanos = 0L
    private var frameAccumulatorNanos = 0L
    private var timeSec = 0f

    private val frameCallback: Choreographer.FrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        frameScheduled = false
        if (!canAnimate()) return@FrameCallback

        if (lastFrameNanos == 0L) {
            lastFrameNanos = frameTimeNanos
        } else {
            var delta = frameTimeNanos - lastFrameNanos
            lastFrameNanos = frameTimeNanos
            if (delta < 0L) delta = 0L
            if (delta > MAX_FRAME_DELTA_NANOS) delta = MAX_FRAME_DELTA_NANOS
            frameAccumulatorNanos += delta
            // 时间量化降帧：约 30fps；两次真正重绘之间只做少量算术。
            if (frameAccumulatorNanos >= FRAME_INTERVAL_NANOS) {
                timeSec += frameAccumulatorNanos / 1_000_000_000f
                frameAccumulatorNanos = 0L
                invalidate()
            }
        }
        if (canAnimate()) {
            frameScheduled = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        dotPaint.strokeWidth = 1.6f * density
        dotPaint.color = tint(WARM_WHITE, 20)
        accentDotPaint.strokeWidth = 2.0f * density
        accentDotPaint.color = tint(accentStrongColor(), 54)
        seedMotes()
    }

    // ------------------------------------------------------------------ 公开 API

    /** 切换氛围色：AMBER（等待）/ BLUE（确认）。默认 AMBER。 */
    fun setMood(mood: Mood) {
        if (this.mood == mood) return
        this.mood = mood
        if (width > 0 && height > 0) {
            rebuildGeometry(width.toFloat(), height.toFloat())
        }
        invalidate()
    }

    /**
     * 减少动效开关。false 时停止 Choreographer 调度并停留在当前静态帧；
     * true 时（且 attached + 可见）恢复缓慢漂移。默认 true。
     */
    fun setMotionEnabled(enabled: Boolean) {
        if (motionEnabled == enabled) return
        motionEnabled = enabled
        if (enabled) ensureAnimating() else stopAnimating()
        invalidate()
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureAnimating()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) ensureAnimating() else stopAnimating()
        invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) ensureAnimating() else stopAnimating()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry(w.toFloat(), h.toFloat())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 绝大多数用法是 match_parent；wrap_content 时给一个可用的默认画布。
        val desiredW = (DEFAULT_WIDTH_DP * density).toInt() + paddingLeft + paddingRight
        val desiredH = (DEFAULT_HEIGHT_DP * density).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    // ------------------------------------------------------------------ 动效调度

    private fun canAnimate(): Boolean =
        motionEnabled && isAttachedToWindow && visibility == VISIBLE &&
            windowVisibility == VISIBLE && isShown

    private fun ensureAnimating() {
        if (!canAnimate() || frameScheduled) return
        lastFrameNanos = 0L
        frameAccumulatorNanos = 0L
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun stopAnimating() {
        if (frameScheduled) {
            choreographer.removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        lastFrameNanos = 0L
        frameAccumulatorNanos = 0L
    }

    // ------------------------------------------------------------------ 几何与着色器

    private fun rebuildGeometry(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) {
            geometryReady = false
            return
        }
        val maxDim = max(w, h)

        // 主光球在右上（深夜仪表台顶灯），冷光在左下，余烬光在左侧中部。
        orbCenterX = w * 0.84f
        orbCenterY = h * 0.10f
        orbRadius = maxDim * 0.72f
        emberCenterX = w * 0.10f
        emberCenterY = h * 0.36f
        emberRadius = maxDim * 0.38f
        coolCenterX = w * 0.06f
        coolCenterY = h * 0.96f
        coolRadius = maxDim * 0.64f

        basePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(BASE_TOP, BASE_MID, BASE_BOTTOM),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        coolGlowPaint.shader = RadialGradient(
            0f, 0f, coolRadius,
            intArrayOf(tint(COOL_BLUE, 48), tint(COOL_BLUE, 18), tint(COOL_BLUE, 0)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        accentGlowPaint.shader = RadialGradient(
            0f, 0f, orbRadius,
            intArrayOf(tint(accentStrongColor(), 72), tint(accentColor(), 26), tint(accentColor(), 0)),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        emberGlowPaint.shader = RadialGradient(
            0f, 0f, emberRadius,
            intArrayOf(tint(accentColor(), 24), tint(accentColor(), 9), 0),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        accentDotPaint.color = tint(accentStrongColor(), 54)
        buildDots(w, h)
        geometryReady = true
    }

    /**
     * 极淡点阵：间距随画布面积自适应（约 26dp 起步，总数控制在 ~900 以内），
     * 靠近主光球的一小撮点改用强调色，形成低对比的暖/冷辉光。
     */
    private fun buildDots(w: Float, h: Float) {
        val spacing = max(26f * density, sqrt(w * h / 900f))
        val baseList = ArrayList<Float>(700)
        val accentList = ArrayList<Float>(180)
        val accentRadius = orbRadius * 0.55f
        val accentRadiusSq = accentRadius * accentRadius
        var row = 0
        var y = spacing * 0.5f
        while (y < h) {
            var x = if ((row and 1) == 0) spacing * 0.5f else spacing
            while (x < w) {
                val dx = x - orbCenterX
                val dy = y - orbCenterY
                if (dx * dx + dy * dy < accentRadiusSq) {
                    accentList.add(x)
                    accentList.add(y)
                } else {
                    baseList.add(x)
                    baseList.add(y)
                }
                x += spacing
            }
            y += spacing
            row++
        }
        dotsBase = baseList.toFloatArray()
        dotsAccent = accentList.toFloatArray()
    }

    private fun seedMotes() {
        var seed = 0x5EED1234L
        fun next(): Float {
            seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (seed ushr 8).toFloat() / 16777216f
        }
        for (i in 0 until MOTE_COUNT) {
            moteX[i] = next()
            moteY[i] = next()
            moteSpeed[i] = 0.0045f + next() * 0.0085f
            moteSway[i] = 0.006f + next() * 0.016f
            moteSwaySpeed[i] = 0.12f + next() * 0.30f
            motePhase[i] = next() * TWO_PI
            moteRadius[i] = (0.9f + next() * 1.5f) * density
            moteAlpha[i] = 0.08f + next() * 0.13f
            moteAccent[i] = next() < 0.62f
        }
    }

    // ------------------------------------------------------------------ 绘制

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!geometryReady) rebuildGeometry(w, h)
        if (!geometryReady) return

        val t = timeSec

        // 1) 深墨渐变底
        canvas.drawRect(0f, 0f, w, h, basePaint)

        // 2) 左下冷光（缓慢椭圆漂移）
        canvas.save()
        canvas.translate(
            coolCenterX + cos(t * 0.07f) * w * 0.03f,
            coolCenterY + sin(t * 0.095f + 1.3f) * h * 0.025f
        )
        canvas.drawCircle(0f, 0f, coolRadius, coolGlowPaint)
        canvas.restore()

        // 3) 左侧余烬柔光
        canvas.save()
        canvas.translate(
            emberCenterX + sin(t * 0.09f + 0.4f) * w * 0.025f,
            emberCenterY + cos(t * 0.075f + 1.1f) * h * 0.03f
        )
        canvas.drawCircle(0f, 0f, emberRadius, emberGlowPaint)
        canvas.restore()

        // 4) 右上主光球（随语义色变琥珀 / 电光蓝）
        canvas.save()
        canvas.translate(
            orbCenterX + sin(t * 0.11f) * w * 0.035f,
            orbCenterY + cos(t * 0.085f + 0.7f) * h * 0.035f
        )
        canvas.drawCircle(0f, 0f, orbRadius, accentGlowPaint)
        canvas.restore()

        // 5) 点阵
        if (dotsBase.isNotEmpty()) canvas.drawPoints(dotsBase, 0, dotsBase.size, dotPaint)
        if (dotsAccent.isNotEmpty()) {
            canvas.drawPoints(dotsAccent, 0, dotsAccent.size, accentDotPaint)
        }

        // 6) 缓慢上浮的微粒
        drawMotes(canvas, w, h, t)
    }

    private fun drawMotes(canvas: Canvas, w: Float, h: Float, t: Float) {
        val accent = accentStrongColor()
        for (i in 0 until MOTE_COUNT) {
            val y01 = moteY[i] - moteSpeed[i] * t
            val wrappedY = y01 - floor(y01)
            val x01 = moteX[i] + sin(t * moteSwaySpeed[i] + motePhase[i]) * moteSway[i]
            val x = x01 * w
            val y = wrappedY * h
            val twinkle = 0.72f + 0.28f * sin(t * 0.55f + motePhase[i] * 1.7f)
            val alpha = (moteAlpha[i] * twinkle).coerceIn(0f, 0.30f)
            val color = if (moteAccent[i]) accent else WARM_WHITE
            val r = moteRadius[i]

            moteHaloPaint.color = tint(color, (alpha * 105f).toInt())
            canvas.drawCircle(x, y, r * 2.6f, moteHaloPaint)
            motePaint.color = tint(color, (alpha * 255f).toInt())
            canvas.drawCircle(x, y, r, motePaint)
        }
    }

    // ------------------------------------------------------------------ 工具

    private fun accentColor(): Int = if (mood == Mood.AMBER) AMBER else BLUE

    private fun accentStrongColor(): Int = if (mood == Mood.AMBER) AMBER_STRONG else BLUE_STRONG

    private fun tint(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private companion object {
        const val FRAME_INTERVAL_NANOS = 33_333_333L // ≈30fps 上限
        const val MAX_FRAME_DELTA_NANOS = 120_000_000L
        const val MOTE_COUNT = 14
        const val DEFAULT_WIDTH_DP = 240f
        const val DEFAULT_HEIGHT_DP = 320f
        val TWO_PI = (Math.PI * 2.0).toFloat()

        // 与 res/values/colors.xml 的 token 保持一致，避免对资源 id 的硬依赖。
        val BASE_TOP = 0xFF0D121C.toInt()
        val BASE_MID = 0xFF0A0D14.toInt()
        val BASE_BOTTOM = 0xFF06080C.toInt()
        val COOL_BLUE = 0xFF2E7CC4.toInt()
        val WARM_WHITE = 0xFFF5F2E9.toInt()
        val AMBER = 0xFFF6C453.toInt()
        val AMBER_STRONG = 0xFFFFD36A.toInt()
        val BLUE = 0xFF3DABFF.toInt()
        val BLUE_STRONG = 0xFF6AC6FF.toInt()
    }
}
