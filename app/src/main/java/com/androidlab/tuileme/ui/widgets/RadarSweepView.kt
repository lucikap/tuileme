package com.androidlab.tuileme.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 「推了么」雷达扫掠组件：同心环、刻度、扇扫拖尾、中心点与脉冲高光。
 *
 * 不绘制任何文字（标题/倒计时由布局负责），不依赖第三方库、不引用资源，
 * 颜色为与 res/values/colors.xml 一致的 ARGB。默认 160dp 正方形，
 * 任意宽高下都按短边居中自适应。
 *
 * 语义：
 *  - [Tone.AMBER] 等待态（默认）；[Tone.BLUE] 已推送 / 确认态。
 *  - [setScanning] `true` 时扫掠更快更亮；`false` 为慢速待机（默认）。
 *  - [setMotionEnabled] `false` 时停在当前静态帧并停止调度；
 *    此时 [pulse] 不会播放扩散动画（尊重「减少动效」）。
 *  - [pulse] 播放一次由中心向外扩散的脉冲；在 attached 且可见时有效。
 *
 * 动效由 Choreographer 驱动（约 60fps 上限，时间量化），只在
 * attached + 可见 + motionEnabled 时运行，detached / 不可见时移除回调。
 */
class RadarSweepView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 语义色：AMBER = 还在等（默认）；BLUE = 推了 / 确认。 */
    enum class Tone { AMBER, BLUE }

    private var tone: Tone = Tone.AMBER
    private var scanning: Boolean = false
    private var motionEnabled: Boolean = true

    private val density: Float = resources.displayMetrics.density

    // ---- 画笔（初始化时创建，onDraw 中零分配） ----
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val plateRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = tint(WHITE, 28)
    }
    private val coreBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickMajorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickMinorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val leadGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val leadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val coreHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coreHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = tint(WHITE, 210)
    }

    private var sweepShader: SweepGradient? = null
    private val sweepMatrix = Matrix()

    // ---- 几何（仅在尺寸 / padding / tone 变化时重建） ----
    private var geometryReady = false
    private var geomW = -1
    private var geomH = -1
    private var geomPadL = -1
    private var geomPadT = -1
    private var geomPadR = -1
    private var geomPadB = -1
    private var centerX = 0f
    private var centerY = 0f
    private var radius = 0f
    private val ringRect = RectF()
    private val ringRadii = FloatArray(3)
    private var tickMinor: FloatArray = FloatArray(0)
    private var tickMajor: FloatArray = FloatArray(0)

    // ---- 动效状态 ----
    private var rotationDeg = START_ROTATION_DEG
    private var scanLevel = 0f
    private var animTimeSec = 0f
    private var pulseActive = false
    private var pulseStartSec = 0f

    private val choreographer: Choreographer by lazy(LazyThreadSafetyMode.NONE) {
        Choreographer.getInstance()
    }
    private var frameScheduled = false
    private var lastFrameNanos = 0L
    private var frameAccumulatorNanos = 0L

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
            // 时间量化：约 60fps 上限；高刷屏上也不会超过这个重绘频率。
            if (frameAccumulatorNanos >= FRAME_INTERVAL_NANOS) {
                val dt = frameAccumulatorNanos / 1_000_000_000f
                frameAccumulatorNanos = 0L
                advance(dt)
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
        plateRimPaint.strokeWidth = 1f * density
    }

    // ------------------------------------------------------------------ 公开 API

    /** 切换语义色：AMBER（等待，默认）/ BLUE（确认）。 */
    fun setTone(tone: Tone) {
        if (this.tone == tone) return
        this.tone = tone
        if (width > 0 && height > 0) rebuildGeometry()
        invalidate()
    }

    /**
     * true：扫掠更快更亮（正在刷新 / 扫描）；false：慢速待机（默认）。
     * 在动效开启时会平滑过渡到新速度与亮度。
     */
    fun setScanning(scanning: Boolean) {
        if (this.scanning == scanning) return
        this.scanning = scanning
        if (!canAnimate()) {
            scanLevel = if (scanning) 1f else 0f
            invalidate()
        } else {
            ensureAnimating()
        }
    }

    /**
     * 减少动效开关。false 时停止 Choreographer 调度并停在当前静态帧，
     * 同时取消正在播放的脉冲；true 时（且 attached + 可见）恢复扫掠。默认 true。
     */
    fun setMotionEnabled(enabled: Boolean) {
        if (motionEnabled == enabled) return
        motionEnabled = enabled
        if (enabled) {
            ensureAnimating()
        } else {
            stopAnimating()
            pulseActive = false
            scanLevel = if (scanning) 1f else 0f
        }
        invalidate()
    }

    /**
     * 播放一次由中心向外扩散的脉冲（约 0.95s）。
     *
     * - 在 attached 且可见、且 motionEnabled=true 时生效；
     * - 当「减少动效」开启（motionEnabled=false）或视图不可见时静默忽略，不抛异常；
     * - 连续调用会从当前时刻重新开始一次脉冲。
     */
    fun pulse() {
        if (!motionEnabled || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            return
        }
        pulseActive = true
        pulseStartSec = animTimeSec
        ensureAnimating()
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
        pulseActive = false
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
        rebuildGeometry()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 默认 160dp 正方形；EXACTLY 跟随约束，AT_MOST 收缩，UNSPECIFIED 用默认值。
        val defaultSize = (DEFAULT_SIZE_DP * density).roundToInt()
        val desiredW = defaultSize + paddingLeft + paddingRight
        val desiredH = defaultSize + paddingTop + paddingBottom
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

    private fun advance(dt: Float) {
        animTimeSec += dt

        val target = if (scanning) 1f else 0f
        if (scanLevel != target) {
            val k = 1f - exp(-dt * 6.5f)
            scanLevel += (target - scanLevel) * k
            if (abs(target - scanLevel) < 0.002f) scanLevel = target
        }

        val speed = STANDBY_SPEED_DEG + (SCAN_SPEED_DEG - STANDBY_SPEED_DEG) * scanLevel
        rotationDeg += speed * dt
        if (rotationDeg >= 360f) rotationDeg -= 360f
        if (rotationDeg < 0f) rotationDeg += 360f

        if (pulseActive && animTimeSec - pulseStartSec >= PULSE_DURATION_SEC) {
            pulseActive = false
        }
    }

    // ------------------------------------------------------------------ 几何/着色器

    private fun geometryIsCurrent(): Boolean =
        geometryReady && geomW == width && geomH == height &&
            geomPadL == paddingLeft && geomPadT == paddingTop &&
            geomPadR == paddingRight && geomPadB == paddingBottom

    private fun rebuildGeometry() {
        val w = width
        val h = height
        val padL = paddingLeft
        val padT = paddingTop
        val padR = paddingRight
        val padB = paddingBottom
        geomW = w
        geomH = h
        geomPadL = padL
        geomPadT = padT
        geomPadR = padR
        geomPadB = padB

        val availW = w - padL - padR
        val availH = h - padT - padB
        if (availW <= 0 || availH <= 0) {
            geometryReady = false
            radius = 0f
            ringRect.setEmpty()
            tickMinor = FloatArray(0)
            tickMajor = FloatArray(0)
            return
        }

        centerX = padL + availW / 2f
        centerY = padT + availH / 2f
        val half = min(availW, availH) / 2f
        radius = half * RADAR_FILL
        ringRect.set(-radius, -radius, radius, radius)

        // 线宽随半径缩放并设上下限，小尺寸不至于糊成一片、大尺寸不至于太细。
        val thick = (radius * 0.024f).coerceIn(1.2f * density, 2.2f * density)
        val thin = (radius * 0.018f).coerceIn(1.0f * density, 1.5f * density)

        ringRadii[0] = radius * 0.74f
        ringRadii[1] = radius * 0.48f
        ringRadii[2] = radius * 0.24f

        outerRingPaint.strokeWidth = thick
        ringPaint.strokeWidth = thin
        tickMajorPaint.strokeWidth = thin * 1.15f
        tickMinorPaint.strokeWidth = thin * 0.85f
        leadGlowPaint.strokeWidth = thick * 3.4f
        leadPaint.strokeWidth = thick * 0.95f
        plateRimPaint.strokeWidth = 1f * density

        buildTicks()
        buildShaders()
        geometryReady = true
    }

    private fun buildTicks() {
        // 60 根刻度（每 6°），每 5 根加长加亮；位于外环与盘缘之间。
        val minor = ArrayList<Float>(48 * 4)
        val major = ArrayList<Float>(12 * 4)
        val tickOut = radius * 1.095f
        val minorIn = radius * 1.025f
        val majorIn = radius * 0.965f
        for (k in 0 until 60) {
            val a = Math.toRadians(k * 6.0)
            val cs = cos(a).toFloat()
            val sn = sin(a).toFloat()
            val isMajor = k % 5 == 0
            val rIn = if (isMajor) majorIn else minorIn
            val target = if (isMajor) major else minor
            target.add(rIn * cs)
            target.add(rIn * sn)
            target.add(tickOut * cs)
            target.add(tickOut * sn)
        }
        tickMinor = minor.toFloatArray()
        tickMajor = major.toFloatArray()
    }

    private fun buildShaders() {
        val accent = accentColor()
        val strong = strongColor()

        // 外圈柔光（盘缘之外的一圈低对比光晕）
        haloPaint.shader = RadialGradient(
            0f, 0f, radius * 1.29f,
            intArrayOf(tint(accent, 0), tint(accent, 0), tint(accent, 68), tint(accent, 0)),
            floatArrayOf(0f, 0.82f, 0.90f, 1f),
            Shader.TileMode.CLAMP
        )
        // 雷达表盘：深墨圆盘，中心略亮，保证在卡片/背景上都立得住。
        platePaint.shader = RadialGradient(
            0f, 0f, radius * 1.12f,
            intArrayOf(0xFF141D2A.toInt(), 0xFF0D121B.toInt(), 0xFF080B11.toInt()),
            floatArrayOf(0f, 0.60f, 1f),
            Shader.TileMode.CLAMP
        )
        // 中心区域的强调色微光
        coreBloomPaint.shader = RadialGradient(
            0f, 0f, radius * 0.46f,
            intArrayOf(tint(accent, 46), tint(accent, 14), tint(accent, 0)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        outerRingPaint.color = accent
        ringPaint.color = accent
        tickMajorPaint.color = accent
        tickMinorPaint.color = accent
        leadPaint.color = strong
        leadGlowPaint.color = strong
        tipPaint.color = strong
        corePaint.color = strong
        coreHaloPaint.color = tint(strong, 70)

        // 扇扫拖尾：从透明 → 强调色 → 高光色；1.0 对应扫掠前沿。
        // 绘制扇区固定为 [rotation - TRAIL_DEG, rotation]，对应渐变位置 1-TRAIL/360 .. 1。
        val trailStart = 1f - TRAIL_DEG / 360f
        val shader = SweepGradient(
            0f, 0f,
            intArrayOf(
                tint(accent, 0),
                tint(accent, 0),
                tint(accent, 24),
                tint(accent, 70),
                tint(strong, 128),
                tint(strong, 198)
            ),
            floatArrayOf(0f, trailStart, trailStart + 0.06f, trailStart + 0.12f, trailStart + 0.165f, 1f)
        )
        sweepShader = shader
        sweepPaint.shader = shader
    }

    // ------------------------------------------------------------------ 绘制

    override fun onDraw(canvas: Canvas) {
        if (!geometryIsCurrent()) rebuildGeometry()
        if (!geometryReady || radius <= 0f) return

        val level = scanLevel.coerceIn(0f, 1f)
        val brightness = 0.58f + 0.42f * level
        val strong = strongColor()

        canvas.save()
        canvas.translate(centerX, centerY)

        // 1) 外圈柔光
        haloPaint.alpha = (120f + 135f * level).toInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, radius * 1.29f, haloPaint)

        // 2) 表盘与盘缘
        canvas.drawCircle(0f, 0f, radius * 1.12f, platePaint)
        canvas.drawCircle(0f, 0f, radius * 1.12f, plateRimPaint)

        // 3) 中心微光
        canvas.drawCircle(0f, 0f, radius * 0.46f, coreBloomPaint)

        // 4) 同心环
        ringPaint.alpha = (56f + 32f * level).toInt().coerceIn(0, 255)
        for (r in ringRadii) canvas.drawCircle(0f, 0f, r, ringPaint)
        outerRingPaint.alpha = (132f + 68f * level).toInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, radius, outerRingPaint)

        // 5) 刻度
        if (tickMinor.isNotEmpty()) {
            tickMinorPaint.alpha = (72f + 42f * level).toInt().coerceIn(0, 255)
            canvas.drawLines(tickMinor, tickMinorPaint)
        }
        if (tickMajor.isNotEmpty()) {
            tickMajorPaint.alpha = (112f + 64f * level).toInt().coerceIn(0, 255)
            canvas.drawLines(tickMajor, tickMajorPaint)
        }

        // 6) 扇扫拖尾（SweepGradient 对齐到扫掠前沿）
        sweepPaint.alpha = (255f * brightness).toInt().coerceIn(0, 255)
        sweepMatrix.setRotate(rotationDeg, 0f, 0f)
        sweepShader?.setLocalMatrix(sweepMatrix)
        canvas.drawArc(ringRect, rotationDeg - TRAIL_DEG, TRAIL_DEG, true, sweepPaint)

        // 7) 扫掠前沿射线 + 外环端点亮斑
        val rad = Math.toRadians(rotationDeg.toDouble())
        val cs = cos(rad).toFloat()
        val sn = sin(rad).toFloat()
        val rayEnd = radius * 0.985f
        leadGlowPaint.alpha = ((68f + 48f * level) * brightness).toInt().coerceIn(0, 255)
        canvas.drawLine(0f, 0f, rayEnd * cs, rayEnd * sn, leadGlowPaint)
        leadPaint.alpha = ((150f + 88f * level) * brightness).toInt().coerceIn(0, 255)
        canvas.drawLine(0f, 0f, rayEnd * cs, rayEnd * sn, leadPaint)
        tipGlowPaint.color = tint(strong, (62f + 46f * level).toInt())
        canvas.drawCircle(radius * cs, radius * sn, max(4f * density, radius * 0.085f), tipGlowPaint)
        tipPaint.alpha = 255
        canvas.drawCircle(radius * cs, radius * sn, max(2.0f * density, radius * 0.036f), tipPaint)

        // 8) 脉冲扩散环
        if (pulseActive) drawPulse(canvas, strong)

        // 9) 中心点（光晕 + 实心核 + 高光点）
        val coreR = max(2.6f * density, radius * 0.052f)
        coreHaloPaint.color = tint(strong, (58f + 44f * level).toInt())
        canvas.drawCircle(0f, 0f, coreR * 3.0f, coreHaloPaint)
        corePaint.color = strong
        canvas.drawCircle(0f, 0f, coreR, corePaint)
        coreHighlightPaint.color = tint(WHITE, 210)
        canvas.drawCircle(0f, 0f, coreR * 0.42f, coreHighlightPaint)

        canvas.restore()
    }

    private fun drawPulse(canvas: Canvas, strong: Int) {
        val elapsed = animTimeSec - pulseStartSec
        val p = (elapsed / PULSE_DURATION_SEC).coerceIn(0f, 1f)
        if (p >= 1f) {
            pulseActive = false
            return
        }
        // 两圈错开 16% 的扩散环，ease-out 向外扩展并淡出。
        for (layer in 0 until 2) {
            val local = (p - layer * 0.16f) / (1f - layer * 0.16f)
            if (local <= 0f) continue
            val inv = 1f - local
            val eased = 1f - inv * inv * inv
            val r = radius * (0.06f + 0.92f * eased)
            val alpha = (inv * inv * (if (layer == 0) 190f else 112f)).toInt().coerceIn(0, 255)
            pulsePaint.color = tint(strong, alpha)
            pulsePaint.strokeWidth = max(1.0f * density, 2.6f * density * (1f - local * 0.75f))
            canvas.drawCircle(0f, 0f, r, pulsePaint)
        }
    }

    // ------------------------------------------------------------------ 工具

    private fun accentColor(): Int = if (tone == Tone.AMBER) AMBER else BLUE

    private fun strongColor(): Int = if (tone == Tone.AMBER) AMBER_STRONG else BLUE_STRONG

    private fun tint(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private companion object {
        const val DEFAULT_SIZE_DP = 160f
        const val FRAME_INTERVAL_NANOS = 16_000_000L // ≈60fps 上限
        const val MAX_FRAME_DELTA_NANOS = 120_000_000L
        const val START_ROTATION_DEG = -38f
        const val TRAIL_DEG = 72f
        const val STANDBY_SPEED_DEG = 24f
        const val SCAN_SPEED_DEG = 150f
        const val PULSE_DURATION_SEC = 0.95f
        const val RADAR_FILL = 0.77f // 外环半径 = 短边一半 * 0.77，为光晕与刻度留边

        // 与 res/values/colors.xml 的 token 保持一致。
        val WHITE = 0xFFFFFFFF.toInt()
        val AMBER = 0xFFF6C453.toInt()
        val AMBER_STRONG = 0xFFFFD36A.toInt()
        val BLUE = 0xFF3DABFF.toInt()
        val BLUE_STRONG = 0xFF6AC6FF.toInt()
    }
}
