package com.androidlab.tuileme.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import androidx.appcompat.widget.AppCompatTextView
import kotlin.math.ceil
import kotlin.math.max

/**
 * 上下翻页式数字计数器。
 *
 * 继承 AppCompatTextView，因此可以直接沿用现有布局里的字体、字号、颜色、字距、对齐等属性；
 * 但绘制改由本类接管：每次 [setValue] 时，发生变化的数字会像翻页/鼓轮一样——
 * 旧数字向上翻出视野，新数字从下方翻入并带一点回弹，未变化的数字保持不动。
 *
 * 设计取舍：
 * - 天/时/分/秒的变化频率不高于 1 次/秒，适合 300–550ms 的翻页动画；
 * - 毫秒每帧都在变，调用方应传 `animate = false`（或 `setRollDuration(0)`），保持逐毫秒清晰可读；
 * - `setAnimationsEnabled(false)` 或系统「动画时长缩放 = 0」时自动降级为即时切换；
 * - 数字使用等宽槽位（以最宽数字为准），翻页过程中不会横向抖动；TextView 的 text 仍同步更新，
 *   因此原有测量、无障碍朗读与测试仍能拿到真实值。
 */
class RollingNumberView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    enum class RollDirection { UP, DOWN }

    private data class Roll(
        val oldValue: String,
        val newValue: String,
        val startedAt: Long,
        val durationMs: Long,
        val direction: RollDirection,
    )

    private var currentValue: String = ""
    private var roll: Roll? = null
    private var rollDurationMs: Long = 420L
    private var animationsEnabled: Boolean = true
    private var direction: RollDirection = RollDirection.UP

    private val settle = OvershootInterpolator(0.62f)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var digitAdvance = -1f
    private var advanceTextSize = -1f

    init {
        isClickable = false
        isFocusable = false
        includeFontPadding = false
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        currentValue = text?.toString().orEmpty()
        roll = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (currentValue.isEmpty()) {
            currentValue = text?.toString().orEmpty()
        }
    }

    override fun onDetachedFromWindow() {
        roll = null
        super.onDetachedFromWindow()
    }

    /** 设置新的显示值；只有数字真正变化且允许动画时才翻页。 */
    fun setValue(value: String, animate: Boolean = true) {
        if (value == currentValue) return
        val previous = roll?.newValue ?: currentValue
        roll = null
        currentValue = value
        super.setText(value)

        val mayAnimate = animate &&
            animationsEnabled &&
            rollDurationMs > 0L &&
            ValueAnimator.areAnimatorsEnabled() &&
            previous.isNotEmpty() &&
            previous.length == value.length &&
            previous != value &&
            previous.indices.all { i -> previous[i].isDigit() == value[i].isDigit() } &&
            previous.indices.any { i -> value[i].isDigit() && previous[i] != value[i] }

        if (mayAnimate) {
            roll = Roll(
                oldValue = previous,
                newValue = value,
                startedAt = SystemClock.uptimeMillis(),
                durationMs = rollDurationMs,
                direction = direction,
            )
            postInvalidateOnAnimation()
        } else {
            invalidate()
        }
    }

    /** 翻页时长；毫秒级刷新可传 0 或调用 setValue(..., animate = false)。 */
    fun setRollDuration(durationMs: Long) {
        rollDurationMs = durationMs.coerceAtLeast(0L)
    }

    fun setRollDirection(direction: RollDirection) {
        this.direction = direction
    }

    fun setAnimationsEnabled(enabled: Boolean) {
        animationsEnabled = enabled
        if (!enabled) {
            roll = null
            invalidate()
        }
    }

    private fun digitCellWidth(): Float {
        val size = paint.textSize
        if (advanceTextSize != size || digitAdvance <= 0f) {
            advanceTextSize = size
            var widest = 0f
            for (d in '0'..'9') {
                widest = max(widest, paint.measureText(d.toString()))
            }
            digitAdvance = widest
        }
        return digitAdvance
    }

    private fun advanceOf(ch: Char): Float =
        if (ch.isDigit()) digitCellWidth() else paint.measureText(ch.toString())

    private fun totalAdvance(value: String): Float {
        var total = 0f
        for (ch in value) total += advanceOf(ch)
        return total
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // 数字按等宽槽位绘制；确保 TextView 的实测宽度足以容纳槽位总宽，避免翻页/最宽数字被裁切。
        val needed = ceil(totalAdvance(currentValue)).toInt() +
            compoundPaddingLeft + compoundPaddingRight
        val resolved = resolveSize(needed, widthMeasureSpec)
        val finalWidth = max(measuredWidth, resolved)
        if (finalWidth != measuredWidth) {
            setMeasuredDimension(finalWidth, measuredHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val value = currentValue
        if (value.isEmpty()) return

        val p = paint
        p.color = currentTextColor
        p.alpha = 255
        p.textAlign = Paint.Align.LEFT
        p.isAntiAlias = true

        val fm = p.fontMetrics
        val contentTop = paddingTop.toFloat()
        val contentHeight = (height - paddingTop - paddingBottom).toFloat().coerceAtLeast(1f)
        val baseline = contentTop + contentHeight / 2f - (fm.ascent + fm.descent) / 2f
        val total = totalAdvance(value)
        val available = (width - compoundPaddingLeft - compoundPaddingRight).toFloat()
        val hGravity = Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
        val startX = when (hGravity) {
            Gravity.CENTER_HORIZONTAL -> compoundPaddingLeft + (available - total) / 2f
            Gravity.END, Gravity.RIGHT -> compoundPaddingLeft + (available - total)
            else -> compoundPaddingLeft.toFloat()
        }

        var active = roll
        var raw = 1f
        var eased = 1f
        if (active != null) {
            val elapsed = SystemClock.uptimeMillis() - active.startedAt
            if (elapsed >= active.durationMs) {
                roll = null
                active = null
            } else {
                raw = (elapsed.toFloat() / active.durationMs.toFloat()).coerceIn(0f, 1f)
                eased = settle.getInterpolation(raw)
            }
        }

        val saved = canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        if (active == null) {
            var x = startX
            for (ch in value) {
                val adv = advanceOf(ch)
                val chW = p.measureText(ch.toString())
                canvas.drawText(ch.toString(), x + (adv - chW) / 2f, baseline, p)
                x += adv
            }
        } else {
            val up = active.direction == RollDirection.UP
            val oldOffset = if (up) -eased * contentHeight else eased * contentHeight
            val newOffset = if (up) (1f - eased) * contentHeight else -(1f - eased) * contentHeight
            var x = startX
            for (i in value.indices) {
                val newCh = value[i]
                val oldCh = active.oldValue.getOrNull(i) ?: newCh
                val adv = advanceOf(newCh)
                if (newCh.isDigit() && oldCh != newCh) {
                    val oldW = p.measureText(oldCh.toString())
                    val newW = p.measureText(newCh.toString())
                    canvas.drawText(
                        oldCh.toString(),
                        x + (adv - oldW) / 2f,
                        baseline + oldOffset,
                        p,
                    )
                    canvas.drawText(
                        newCh.toString(),
                        x + (adv - newW) / 2f,
                        baseline + newOffset,
                        p,
                    )
                } else {
                    val chW = p.measureText(newCh.toString())
                    canvas.drawText(newCh.toString(), x + (adv - chW) / 2f, baseline, p)
                }
                x += adv
            }

            // 翻页时只在上下边缘压一点暗影，像鼓轮/纸页的卷曲边；静止时不画，避免影响原设计。
            val edge = contentHeight * 0.2f
            shadePaint.shader = LinearGradient(
                0f, contentTop, 0f, contentTop + contentHeight,
                intArrayOf(0x66000000.toInt(), 0x00000000, 0x00000000, 0x66000000.toInt()),
                floatArrayOf(0f, edge / contentHeight, 1f - edge / contentHeight, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(
                compoundPaddingLeft.toFloat(), contentTop,
                width - compoundPaddingRight.toFloat(), contentTop + contentHeight,
                shadePaint,
            )
        }

        canvas.restoreToCount(saved)
        if (active != null) postInvalidateOnAnimation()
    }
}
