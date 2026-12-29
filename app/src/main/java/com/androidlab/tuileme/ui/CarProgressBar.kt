package com.androidlab.tuileme.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.R
import kotlin.math.abs

/**
 * 车机主控台的玄学进度条：圆角粗条 + 渐变 + 25/50/75 刻度 + 平滑动画。
 * 目标值完全来自 core 的 OtaEvaluation.progressPercent（0..100），本 View 不参与任何判定。
 */
class CarProgressBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private var accent: Int = ContextCompat.getColor(context, R.color.amber)
    private var target: Float = 0f
    private var displayed: Float = 0f
    private var animator: ValueAnimator? = null

    private var gradient: LinearGradient? = null
    private var gradientAccent: Int = 0
    private var gradientWidth: Float = -1f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1FFFFFFF }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40FFFFFF
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9FFFFFF.toInt() }

    /**
     * 平滑到目标百分比。
     * @param animate false（减少动效/首次离屏）时立即吸附；已完成的同值调用是 no-op。
     */
    fun setProgressSmooth(progress: Float, animate: Boolean) {
        val clamped = progress.coerceIn(0f, 100f)
        if (abs(clamped - target) < 0.001f) {
            // 从「允许动画」切到「减少动效」时，也要立即把正在跑的动画吸附到目标。
            if (!animate && (animator != null || abs(displayed - clamped) > 0.01f)) {
                animator?.cancel()
                animator = null
                displayed = clamped
                invalidate()
            }
            return
        }
        target = clamped
        animator?.cancel()
        animator = null
        if (!animate || !isAttachedToWindow) {
            displayed = clamped
            invalidate()
            return
        }
        val from = displayed
        animator = ValueAnimator.ofFloat(from, clamped).apply {
            duration = 520L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                displayed = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            gradient = null
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (abs(displayed - target) > 0.01f) {
            displayed = target
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = h / 2f
        canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint)

        val fillW = w * (displayed.coerceIn(0f, 100f) / 100f)
        if (fillW > 0.6f) {
            fillPaint.shader = gradientFor(w)
            val rr = minOf(r, fillW / 2f)
            canvas.drawRoundRect(0f, 0f, fillW, h, rr, rr, fillPaint)
            fillPaint.shader = null
            if (fillW > h) {
                canvas.drawCircle(fillW - r, h / 2f, h * 0.20f, capPaint)
            }
        }

        // 刻度：25 / 50 / 75
        for (p in floatArrayOf(0.25f, 0.5f, 0.75f)) {
            val x = w * p
            canvas.drawLine(x, h * 0.30f, x, h * 0.70f, tickPaint)
        }
    }

    private fun gradientFor(w: Float): LinearGradient {
        val cached = gradient
        if (cached != null && gradientAccent == accent && gradientWidth == w) return cached
        val created = LinearGradient(
            0f, 0f, w, 0f,
            accent, lighten(accent, 0.24f),
            Shader.TileMode.CLAMP,
        )
        gradient = created
        gradientAccent = accent
        gradientWidth = w
        return created
    }

    private fun lighten(color: Int, amount: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * amount).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * amount).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * amount).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }
}
