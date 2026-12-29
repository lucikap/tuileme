package com.androidlab.tuileme.ui.widgets

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.R
import kotlin.math.abs

/**
 * 一条会呼吸的等待进度条：圆角轨道 + 琥珀/蓝色渐变填充 + 跟随光点 + 轻微流光。
 * 只在绘制时轻量运行，不依赖任何第三方库；减少动效时保留静态进度。
 */
class GlowProgressBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val trackRect = RectF()

    private var targetProgress = 0f
    private var shownProgress = 0f
    private var blue = false
    private var motionEnabled = true

    private var progressAnimator: ValueAnimator? = null
    private var shimmerAnimator: ValueAnimator? = null
    private var shimmerPhase = 0f

    private val amberStart = ContextCompat.getColor(context, R.color.amber_deep)
    private val amberEnd = ContextCompat.getColor(context, R.color.amber_strong)
    private val blueStart = ContextCompat.getColor(context, R.color.blue_deep)
    private val blueEnd = ContextCompat.getColor(context, R.color.blue_strong)
    private val trackColor = Color.parseColor("#22FFFFFF")

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setProgress(progress: Float, animate: Boolean = true) {
        val safe = progress.coerceIn(0f, 100f)
        targetProgress = safe
        progressAnimator?.cancel()
        if (!animate || !motionEnabled || !isAttachedToWindow) {
            shownProgress = safe
            invalidate()
            return
        }
        progressAnimator = ValueAnimator.ofFloat(shownProgress, safe).apply {
            duration = 420L
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener {
                shownProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 立即设置并跳过动画（首次渲染时用，避免从 0 冲上去的假动效）。 */
    fun setProgressImmediate(progress: Float) {
        setProgress(progress, animate = false)
    }

    fun setTone(blue: Boolean) {
        if (this.blue == blue) return
        this.blue = blue
        invalidate()
    }

    fun setMotionEnabled(enabled: Boolean) {
        motionEnabled = enabled
        if (!enabled) {
            progressAnimator?.cancel()
            shownProgress = targetProgress
            stopShimmer()
        } else if (isAttachedToWindow && targetProgress > 0f) {
            startShimmer()
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        shownProgress = targetProgress
        if (motionEnabled && targetProgress > 0f) startShimmer()
    }

    override fun onDetachedFromWindow() {
        progressAnimator?.cancel()
        stopShimmer()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && motionEnabled && targetProgress > 0f) startShimmer() else stopShimmer()
    }

    private fun startShimmer() {
        if (shimmerAnimator?.isRunning == true || !motionEnabled) return
        shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                shimmerPhase = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) = Unit
            })
            start()
        }
    }

    private fun stopShimmer() {
        shimmerAnimator?.cancel()
        shimmerAnimator = null
        shimmerPhase = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val barH = h.coerceAtMost(10f * density)
        val top = (h - barH) / 2f
        val radius = barH / 2f

        // 轨道
        trackRect.set(0f, top, w, top + barH)
        paint.shader = null
        paint.color = trackColor
        canvas.drawRoundRect(trackRect, radius, radius, paint)

        val fillW = w * (shownProgress / 100f)
        if (fillW <= 0.01f) return
        val left = 0f
        val right = fillW.coerceAtLeast(barH)
        rect.set(left, top, right, top + barH)

        val start = if (blue) blueStart else amberStart
        val end = if (blue) blueEnd else amberEnd
        paint.shader = LinearGradient(
            left, top, right, top + barH,
            start, end, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)

        // 流光：只画在已填充区域内，避免溢出到未完成部分。
        if (motionEnabled && shimmerAnimator?.isRunning == true) {
            val saved = canvas.save()
            canvas.clipRect(rect)
            val bandW = 34f * density
            val travel = (right - left) + bandW
            val bandLeft = left - bandW + travel * shimmerPhase
            paint.shader = LinearGradient(
                bandLeft, top, bandLeft + bandW, top + barH,
                intArrayOf(Color.TRANSPARENT, Color.argb(70, 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radius, radius, paint)
            canvas.restoreToCount(saved)
        }

        // 进度头部的一点光
        paint.shader = null
        paint.color = end
        canvas.drawCircle(left + right.coerceAtMost(w), top + radius, radius, paint)

        paint.color = Color.argb(if (blue) 45 else 60, 255, 255, 255)
        canvas.drawCircle(left + right.coerceAtMost(w), top + radius, radius * 0.45f, paint)

        if (abs(shownProgress - targetProgress) < 0.01f) {
            shimmerAnimator?.takeIf { motionEnabled && targetProgress > 0f && isAttachedToWindow }?.let {
                if (!it.isRunning) startShimmer()
            }
        }
    }
}
