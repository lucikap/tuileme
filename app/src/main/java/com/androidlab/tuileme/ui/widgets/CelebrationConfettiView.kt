package com.androidlab.tuileme.ui.widgets

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 确认祝贺页的自绘气氛层：蓝 / 白 / 琥珀彩带 + 中心迸发 + 扩散圆环 + 瞬时光晕。
 *
 * - 纯 Canvas + ValueAnimator，无第三方依赖；不拦截触摸、不参与无障碍焦点。
 * - `burst()`：从顶部飘落 + 中心迸发 + 两侧礼炮，持续约 6 秒后自动停并清空。
 * - `setMotionEnabled(false)`（设置里的「减少动效」）：取消动画并清空粒子，静态无粒子。
 * - onAttachedToWindow 自动启动（需要尺寸就绪）；onDetachedFromWindow 停止并释放 animator。
 * - 任何绘制/动画异常都不应影响 Activity（所有入口做了空值与边界保护）。
 */
class CelebrationConfettiView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private class Particle(
        val x0: Float,
        val y0: Float,
        val vx: Float,
        val vy: Float,
        val gravity: Float,
        val rot0: Float,
        val rotSpeed: Float,
        val size: Float,
        val aspect: Float,
        val color: Int,
        val shape: Int,
        val delayMs: Long,
        val lifeMs: Long,
        val sway: Float,
        val swayFreq: Float,
        val swayPhase: Float
    )

    private val density: Float = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val particles = ArrayList<Particle>(140)
    private val random = Random(20261229)
    private val palette: IntArray

    private var motionEnabled = true
    private var burstStarted = false
    private var animator: ValueAnimator? = null
    private var elapsedMs: Long = 0L
    private var glowShader: RadialGradient? = null
    private var glowCenterX: Float = 0f
    private var glowCenterY: Float = 0f
    private var glowRadius: Float = 0f

    init {
        palette = intArrayOf(
            ContextCompat.getColor(context, R.color.blue),
            ContextCompat.getColor(context, R.color.blue_strong),
            Color.parseColor("#B8E6FF"),
            ContextCompat.getColor(context, R.color.white),
            ContextCompat.getColor(context, R.color.amber),
            ContextCompat.getColor(context, R.color.amber_strong)
        )
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    /** 关闭/开启粒子动效；关闭时清空并按静态（无粒子）处理。 */
    fun setMotionEnabled(enabled: Boolean) {
        motionEnabled = enabled
        if (!enabled) {
            stopAnimation()
        } else if (isAttachedToWindow && width > 0 && height > 0 && !burstStarted) {
            post { maybeStartBurst() }
        }
    }

    /** 触发一次完整庆祝（约 6 秒后自动停止）。可在外部重播，也可由 onAttached 自动调用。 */
    fun burst() {
        if (!motionEnabled) return
        val w = if (width > 0) width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val h = if (height > 0) height.toFloat() else resources.displayMetrics.heightPixels.toFloat()
        if (w <= 0f || h <= 0f) return
        if (glowCenterX <= 0f || glowRadius <= 0f) {
            configureGeometry(w, h)
        }
        burstStarted = true
        elapsedMs = 0L
        particles.clear()
        spawn(w, h)
        startAnimator()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        configureGeometry(w.toFloat(), h.toFloat())
        // 布局/inset 就绪后再启动，保证粒子坐标与真实尺寸一致。
        if (isAttachedToWindow && motionEnabled && !burstStarted) {
            post { maybeStartBurst() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { maybeStartBurst() }
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun configureGeometry(w: Float, h: Float) {
        glowCenterX = w * 0.5f
        glowCenterY = h * 0.26f
        glowRadius = max(w, h) * 0.64f
        glowShader = RadialGradient(
            glowCenterX,
            glowCenterY,
            glowRadius,
            intArrayOf(
                Color.argb(255, 128, 208, 255),
                Color.argb(255, 61, 171, 255),
                Color.argb(0, 61, 171, 255)
            ),
            floatArrayOf(0f, 0.36f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun maybeStartBurst() {
        if (isAttachedToWindow && motionEnabled && !burstStarted && width > 0 && height > 0) {
            burst()
        }
    }

    private fun startAnimator() {
        // 先摘掉旧引用再 cancel：旧 animator 的 onAnimationEnd 看到 animator !== animation 就不会清掉
        // 本次刚刚 spawn 的粒子（重播 / 快速连续 burst 时保持正确）。
        val old = animator
        animator = null
        old?.cancel()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                if (animator !== a) return@addUpdateListener
                elapsedMs = (a.animatedFraction * DURATION_MS).toLong()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) {
                        animator = null
                        burstStarted = false
                        elapsedMs = 0L
                        particles.clear()
                        invalidate()
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    private fun stopAnimation() {
        val running = animator
        animator = null
        running?.cancel()
        burstStarted = false
        elapsedMs = 0L
        particles.clear()
        invalidate()
    }

    // ==================== 绘制 ====================

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!motionEnabled) return
        if (particles.isEmpty() && animator == null) return
        drawGlow(canvas)
        drawRings(canvas)
        drawParticles(canvas)
    }

    private fun drawGlow(canvas: Canvas) {
        val shader = glowShader ?: return
        val t = elapsedMs.toFloat()
        val fadeIn = (t / 220f).coerceIn(0f, 1f)
        val fadeOut = 1f - ((t - 220f) / 2200f).coerceIn(0f, 1f)
        val alpha = (0.52f * fadeIn * fadeOut * 255f).toInt().coerceIn(0, 255)
        if (alpha <= 0) return
        glowPaint.shader = shader
        glowPaint.alpha = alpha
        canvas.drawCircle(glowCenterX, glowCenterY, glowRadius, glowPaint)
    }

    private fun drawRings(canvas: Canvas) {
        val t = elapsedMs.toFloat()
        val maxRadius = max(width, height) * 0.62f
        for (i in 0..2) {
            val rt = t - i * 240f
            if (rt < 0f || rt > RING_DURATION_MS) continue
            val p = (rt / RING_DURATION_MS).coerceIn(0f, 1f)
            val eased = 1f - (1f - p) * (1f - p) * (1f - p)
            val radius = dp(36f) + eased * maxRadius
            val alpha = ((1f - p) * (1f - p) * 150f).toInt().coerceIn(0, 255)
            if (alpha <= 0) continue
            ringPaint.color = Color.argb(alpha, 106, 198, 255)
            ringPaint.strokeWidth = (dp(2.4f) * (1f - p * 0.65f)).coerceAtLeast(dp(0.8f))
            canvas.drawCircle(glowCenterX, glowCenterY, radius, ringPaint)
        }
    }

    private fun drawParticles(canvas: Canvas) {
        val now = elapsedMs.toFloat()
        val margin = dp(28f)
        for (i in 0 until particles.size) {
            val p = particles[i]
            val age = now - p.delayMs
            if (age <= 0f || age >= p.lifeMs) continue
            val t = age / 1000f
            val x = p.x0 + p.vx * t +
                p.sway * sin((p.swayFreq * t + p.swayPhase).toDouble()).toFloat()
            val y = p.y0 + p.vy * t + 0.5f * p.gravity * t * t
            if (x < -margin || x > width + margin || y > height + margin) continue

            val fadeIn = (age / 90f).coerceIn(0f, 1f)
            val remain = p.lifeMs - age
            val fadeOut = (remain / 420f).coerceIn(0f, 1f)
            val alpha = (255f * min(fadeIn, fadeOut)).toInt().coerceIn(0, 255)
            if (alpha <= 0) continue

            paint.color = p.color
            paint.alpha = alpha
            if (p.shape == SHAPE_CIRCLE) {
                canvas.drawCircle(x, y, p.size * 0.42f, paint)
            } else {
                val rotation = p.rot0 + p.rotSpeed * t
                canvas.save()
                canvas.rotate(rotation, x, y)
                val halfW = p.size * 0.5f
                val halfH = p.size * p.aspect * 0.5f
                rect.set(x - halfW, y - halfH, x + halfW, y + halfH)
                val corner = if (p.shape == SHAPE_RIBBON) dp(0.8f) else dp(1.4f)
                canvas.drawRoundRect(rect, corner, corner, paint)
                canvas.restore()
            }
        }
    }

    // ==================== 粒子生成 ====================

    private fun spawn(w: Float, h: Float) {
        // 1) 顶部飘落：左右上角 + 顶部，延迟 0..0.9s，持续洒到 4~5s。
        repeat(46) { index ->
            val fromLeft = index % 2 == 0
            val x0 = if (fromLeft) {
                (0.02f + random.nextFloat() * 0.22f) * w
            } else {
                (0.76f + random.nextFloat() * 0.22f) * w
            }
            val y0 = -dp(14f) - random.nextFloat() * dp(34f)
            val vx = (if (fromLeft) 1f else -1f) * (14f + random.nextFloat() * 68f) * density
            val vy = (48f + random.nextFloat() * 86f) * density
            particles.add(
                Particle(
                    x0 = x0,
                    y0 = y0,
                    vx = vx,
                    vy = vy,
                    gravity = (110f + random.nextFloat() * 70f) * density,
                    rot0 = random.nextFloat() * 360f,
                    rotSpeed = (random.nextFloat() * 2f - 1f) * 380f,
                    size = (5f + random.nextFloat() * 6f) * density,
                    aspect = 0.42f + random.nextFloat() * 0.95f,
                    color = pickColor(index),
                    shape = pickShape(0.62f, 0.74f),
                    delayMs = (random.nextFloat() * 900f).toLong(),
                    lifeMs = (2900f + random.nextFloat() * 1700f).toLong(),
                    sway = (10f + random.nextFloat() * 30f) * density,
                    swayFreq = 1.8f + random.nextFloat() * 2.2f,
                    swayPhase = random.nextFloat() * 6.28f
                )
            )
        }

        // 2) 中心（偏上）迸发：向上半圆炸开，120°~150° 扇形。
        val cx = w * 0.5f
        val cy = h * 0.26f
        repeat(58) { index ->
            val angle = (-164f + random.nextFloat() * 148f) * DEG_TO_RAD
            val speed = (250f + random.nextFloat() * 470f) * density
            particles.add(
                Particle(
                    x0 = cx + (random.nextFloat() - 0.5f) * dp(36f),
                    y0 = cy + (random.nextFloat() - 0.5f) * dp(18f),
                    vx = cos(angle) * speed,
                    vy = sin(angle) * speed,
                    gravity = (430f + random.nextFloat() * 180f) * density,
                    rot0 = random.nextFloat() * 360f,
                    rotSpeed = (random.nextFloat() * 2f - 1f) * 560f,
                    size = (4.5f + random.nextFloat() * 5.5f) * density,
                    aspect = 0.38f + random.nextFloat() * 1.0f,
                    color = pickColor(index + 2),
                    shape = pickShape(0.55f, 0.60f),
                    delayMs = (random.nextFloat() * 150f).toLong(),
                    lifeMs = (1800f + random.nextFloat() * 1500f).toLong(),
                    sway = (4f + random.nextFloat() * 16f) * density,
                    swayFreq = 2.0f + random.nextFloat() * 2.4f,
                    swayPhase = random.nextFloat() * 6.28f
                )
            )
        }

        // 3) 两侧礼炮：从左右中下部向上斜喷。
        repeat(28) { index ->
            val fromLeft = index % 2 == 0
            val x0 = if (fromLeft) dp(4f) else w - dp(4f)
            val y0 = h * (0.62f + random.nextFloat() * 0.16f)
            val baseAngle = if (fromLeft) -72f else -108f
            val angle = (baseAngle + (random.nextFloat() - 0.5f) * 26f) * DEG_TO_RAD
            val speed = (360f + random.nextFloat() * 360f) * density
            particles.add(
                Particle(
                    x0 = x0,
                    y0 = y0,
                    vx = cos(angle) * speed,
                    vy = sin(angle) * speed,
                    gravity = (500f + random.nextFloat() * 200f) * density,
                    rot0 = random.nextFloat() * 360f,
                    rotSpeed = (random.nextFloat() * 2f - 1f) * 600f,
                    size = (5f + random.nextFloat() * 5f) * density,
                    aspect = 0.40f + random.nextFloat() * 0.9f,
                    color = pickColor(index + 4),
                    shape = pickShape(0.60f, 0.72f),
                    delayMs = (random.nextFloat() * 260f).toLong(),
                    lifeMs = (1800f + random.nextFloat() * 1300f).toLong(),
                    sway = (6f + random.nextFloat() * 18f) * density,
                    swayFreq = 2.0f + random.nextFloat() * 2.0f,
                    swayPhase = random.nextFloat() * 6.28f
                )
            )
        }
    }

    private fun pickColor(index: Int): Int = when {
        // 蓝白为主，约 2/7 琥珀点缀，避免祝贺页变成纯蓝色烟花。
        index % 7 == 3 -> palette[4]
        index % 7 == 5 -> palette[5]
        else -> palette[index % 4]
    }

    private fun pickShape(rectThreshold: Float, ribbonThreshold: Float): Int {
        val v = random.nextFloat()
        return when {
            v < rectThreshold -> SHAPE_RECT
            v < ribbonThreshold -> SHAPE_RIBBON
            else -> SHAPE_CIRCLE
        }
    }

    private fun dp(value: Float): Float = value * density

    private companion object {
        const val DURATION_MS = 6000L
        const val RING_DURATION_MS = 1900f
        const val SHAPE_RECT = 0
        const val SHAPE_RIBBON = 1
        const val SHAPE_CIRCLE = 2
        const val DEG_TO_RAD = (PI / 180.0).toFloat()
    }
}
