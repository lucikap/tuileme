package com.androidlab.tuileme.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 车机主控台自绘推送雷达（不依赖手机端的 RadarSweepView）。
 *
 * - 等待态琥珀、确认态电光蓝；同心环 + 刻度 + 扫掠渐变 + 呼吸 blip。
 * - 扫掠由 Choreographer 逐帧驱动；reduceMotion / onPause 时停止，画面保留静态扫描位。
 * - 只负责装饰与氛围，不承载业务状态；状态判定完全来自 core 的 OtaStateSnapshot。
 */
class CarRadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private var accentColor: Int = ContextCompat.getColor(context, R.color.amber)
    private var confirmed: Boolean = false
    private var wantAnimate: Boolean = false
    private var ticking: Boolean = false
    private var startNanos: Long = 0L

    private var sweepShader: SweepGradient? = null
    private var shaderCx: Float = Float.NaN
    private var shaderCy: Float = Float.NaN
    private var shaderR: Float = Float.NaN
    private var shaderColor: Int = 0

    private val blipAngles = floatArrayOf(24f, 118f, 204f, 292f)
    private val blipRadii = floatArrayOf(0.74f, 0.46f, 0.82f, 0.58f)
    private val blipPhases = floatArrayOf(0.2f, 1.7f, 3.1f, 4.4f)

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val blipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!ticking) return
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** 等待态传 amber，确认态传 blue。 */
    fun setAccentColor(color: Int) {
        if (accentColor != color) {
            accentColor = color
            shaderColor = 0
            invalidate()
        }
    }

    fun setConfirmed(value: Boolean) {
        if (confirmed != value) {
            confirmed = value
            invalidate()
        }
    }

    /** 是否运行扫掠动画；减少动效或页面 pause 时传 false（数字仍由 Activity 更新）。 */
    fun setAnimating(enabled: Boolean) {
        if (wantAnimate == enabled) return
        wantAnimate = enabled
        syncTicker()
    }

    private fun syncTicker() {
        if (wantAnimate && isAttachedToWindow) {
            if (!ticking) {
                ticking = true
                startNanos = System.nanoTime()
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        } else {
            if (ticking) {
                ticking = false
                Choreographer.getInstance().removeFrameCallback(frameCallback)
            }
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncTicker()
    }

    override fun onDetachedFromWindow() {
        if (ticking) {
            ticking = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = min(h * 0.40f, w * 0.40f)
        if (maxR <= 1f) return

        val accent = accentColor
        val timeSec = if (ticking) (System.nanoTime() - startNanos) / 1_000_000_000.0 else 0.0
        val sweepDeg = if (ticking) ((timeSec * 68.0) % 360.0).toFloat() else 318f

        // 1) 柔光
        glowPaint.shader = RadialGradient(
            cx, cy, maxR * 1.22f,
            intArrayOf(withAlpha(accent, if (confirmed) 40 else 26), withAlpha(accent, 0)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, maxR * 1.22f, glowPaint)
        glowPaint.shader = null

        // 2) 同心环
        ringPaint.strokeWidth = 1f * density
        ringPaint.color = withAlpha(accent, 36)
        canvas.drawCircle(cx, cy, maxR * 0.34f, ringPaint)
        canvas.drawCircle(cx, cy, maxR * 0.66f, ringPaint)
        ringPaint.strokeWidth = 1.2f * density
        ringPaint.color = withAlpha(accent, 74)
        canvas.drawCircle(cx, cy, maxR, ringPaint)

        // 3) 十字准星
        linePaint.strokeWidth = 1f * density
        linePaint.color = withAlpha(accent, 24)
        canvas.drawLine(cx - maxR, cy, cx + maxR, cy, linePaint)
        canvas.drawLine(cx, cy - maxR, cx, cy + maxR, linePaint)

        // 4) 外圈刻度（48 格，每 6 格加长）
        val tickR = maxR * 1.12f
        tickPaint.strokeWidth = 1.2f * density
        tickPaint.color = withAlpha(accent, 86)
        for (i in 0 until 48) {
            val rad = Math.toRadians(i * 7.5)
            val major = i % 6 == 0
            val len = (if (major) 6.5f else 3f) * density
            val cosV = cos(rad).toFloat()
            val sinV = sin(rad).toFloat()
            canvas.drawLine(
                cx + cosV * (tickR - len), cy + sinV * (tickR - len),
                cx + cosV * tickR, cy + sinV * tickR,
                tickPaint,
            )
        }

        // 5) 扫掠扇形
        val shader = ensureSweepShader(cx, cy, maxR, accent)
        shader.setLocalMatrix(Matrix().apply { setRotate(sweepDeg, cx, cy) })
        sweepPaint.shader = shader
        canvas.drawCircle(cx, cy, maxR, sweepPaint)
        sweepPaint.shader = null

        // 扫掠前沿线
        val leadRad = Math.toRadians(sweepDeg.toDouble())
        linePaint.strokeWidth = 1.5f * density
        linePaint.color = withAlpha(accent, 200)
        canvas.drawLine(
            cx, cy,
            cx + cos(leadRad).toFloat() * maxR, cy + sin(leadRad).toFloat() * maxR,
            linePaint,
        )

        // 6) 信号 blip
        for (i in blipAngles.indices) {
            val rad = Math.toRadians(blipAngles[i].toDouble())
            val radius = maxR * blipRadii[i]
            val px = cx + cos(rad).toFloat() * radius
            val py = cy + sin(rad).toFloat() * radius
            val pulse = if (ticking) {
                0.45f + 0.55f * (0.5f + 0.5f * sin(timeSec * 2.2 + blipPhases[i]).toFloat())
            } else {
                0.85f
            }
            blipGlowPaint.color = withAlpha(accent, (72 * pulse).toInt())
            canvas.drawCircle(px, py, 9f * density, blipGlowPaint)
            ringPaint.strokeWidth = 1f * density
            ringPaint.color = withAlpha(accent, (112 * pulse).toInt())
            canvas.drawCircle(px, py, 5.5f * density, ringPaint)
            blipPaint.color = withAlpha(accent, (235 * pulse).toInt())
            canvas.drawCircle(px, py, 2.6f * density, blipPaint)
        }

        // 7) 圆心
        centerPaint.color = withAlpha(accent, 240)
        canvas.drawCircle(cx, cy, 3.4f * density, centerPaint)
        ringPaint.strokeWidth = 1.4f * density
        ringPaint.color = withAlpha(accent, 120)
        canvas.drawCircle(cx, cy, 8f * density, ringPaint)
    }

    private fun ensureSweepShader(cx: Float, cy: Float, r: Float, accent: Int): SweepGradient {
        val cached = sweepShader
        if (cached != null && shaderCx == cx && shaderCy == cy && shaderR == r && shaderColor == accent) {
            return cached
        }
        val created = SweepGradient(
            cx, cy,
            intArrayOf(
                withAlpha(accent, 150),
                withAlpha(accent, 96),
                withAlpha(accent, 30),
                withAlpha(accent, 0),
                withAlpha(accent, 0),
            ),
            floatArrayOf(0f, 0.05f, 0.16f, 0.19f, 1f),
        )
        sweepShader = created
        shaderCx = cx
        shaderCy = cy
        shaderR = r
        shaderColor = accent
        return created
    }

    private fun withAlpha(color: Int, alpha: Int): Int = Color.argb(
        alpha.coerceIn(0, 255),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )
}
