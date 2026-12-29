package com.androidlab.tuileme.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.MainActivity
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.databinding.ActivityEyePickBinding
import com.androidlab.tuileme.databinding.EyeDialogBBinding

/**
 * 入列前的「眼别」彩蛋：协议同意之后、绑车之前，先选阵营。
 *
 * - 天神之眼 C 车主：直接进入 [OnboardingActivity]，由绑车流程写入车辆档案；本页不写任何数据。
 * - 天神之眼 B 车主：只弹幽默彩蛋，不进入绑车、不写档案，可反复触发。
 *   「好吧，我是 C 车主」→ 关闭弹窗并转入 C 路径；「我再笑一会儿」→ 关闭弹窗留在本页。
 * - 若检测到已有车辆档案（正常流程不应出现），交还 [MainActivity] 重新分流，防绕过。
 *
 * 弹窗里的三表情图片来自用户附件 `res/drawable-nodpi/eye_b_clown.png`，原样展示，
 * 用摇摆 + 弹跳两个无限循环 ObjectAnimator 做出「动图感」；原句与底部声明逐字打出。
 * reduceMotion（或系统关闭动画）时：图片静止、文字直接完整显示，不做逐字动画。
 */
class EyePickActivity : BaseActivity() {

    companion object {
        private const val TYPE_START_DELAY_MS = 100L
        private const val MAIN_CHAR_DELAY_MS = 40L
        private const val FOOTER_START_DELAY_MS = 160L
        private const val FOOTER_CHAR_DELAY_MS = 22L

        /** 弹窗宽度上限：车机横屏不显得过度拉宽，手机自动留出呼吸边距。 */
        private const val DIALOG_MAX_WIDTH_DP = 600

        /** 主句里用作强调的原文片段（逐字仍为完整原句）。 */
        private const val MAIN_ACCENT = "建议：推沟里"
    }

    private lateinit var binding: ActivityEyePickBinding
    private val repo: OtaRepository by lazy { OtaRepository.get(applicationContext) }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var bDialog: Dialog? = null
    private var dialogBinding: EyeDialogBBinding? = null
    private var typeRunnable: Runnable? = null
    private var swayAnimator: ObjectAnimator? = null
    private var hopAnimator: ObjectAnimator? = null
    private var navigating: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 防绕过：已有车辆档案时应直接回主界面，而不是停在眼别选择。
        if (repo.store.getProfile() != null) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        binding = ActivityEyePickBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)
        applyTitleAccent()

        binding.cardC.root.setOnClickListener { view ->
            haptic(view, strong = true)
            goToOnboarding()
        }
        binding.cardB.root.setOnClickListener { view ->
            haptic(view)
            showBDialog()
        }
    }

    override fun onResume() {
        super.onResume()
        if (bDialog?.isShowing == true && motionEnabled()) {
            swayAnimator?.resume()
            hopAnimator?.resume()
        }
    }

    override fun onPause() {
        super.onPause()
        swayAnimator?.pause()
        hopAnimator?.pause()
    }

    override fun onDestroy() {
        stopTypewriter()
        stopClownMotion()
        bDialog?.setOnDismissListener(null)
        runCatching { bDialog?.dismiss() }
        bDialog = null
        dialogBinding = null
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 菜单页

    /** 标题海报感：车机横屏单行；手机保持两行；「哪一派？」用琥珀强调。 */
    private fun applyTitleAccent() {
        val title = getString(R.string.eye_title).let {
            if (BuildConfig.IS_CAR) it.replace("\n", "") else it
        }
        val accent = "哪一派？"
        val start = title.indexOf(accent)
        val styled = SpannableStringBuilder(title)
        if (start >= 0) {
            styled.setSpan(
                ForegroundColorSpan(color(R.color.amber_strong)),
                start,
                start + accent.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        binding.tvEyeTitle.text = styled
    }

    /** C 路径：进入绑车引导；本页不写 profile，绑定由 Onboarding 完成。 */
    private fun goToOnboarding() {
        if (navigating || isFinishing || isDestroyed) return
        navigating = true
        startActivity(Intent(this, OnboardingActivity::class.java))
        finish()
    }

    // ------------------------------------------------------------------ B 车主彩蛋弹窗

    private fun showBDialog() {
        if (isFinishing || isDestroyed) return
        if (bDialog?.isShowing == true) return

        val viewBinding = EyeDialogBBinding.inflate(layoutInflater)
        val dialog = Dialog(this, R.style.Theme_Tuileme_Eye_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(viewBinding.root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)

        val motion = motionEnabled()
        if (motion) {
            // 逐字：先清空，避免整段文案闪现一帧。
            viewBinding.tvDialogMain.text = ""
            viewBinding.tvDialogFooter.text = ""
        } else {
            // reduceMotion / 系统动画关闭：静态展示完整文案（含强调色）。
            viewBinding.tvDialogMain.text = buildMainText()
            viewBinding.tvDialogFooter.text = getString(R.string.eye_b_dialog_footer)
        }

        val desiredWidth = dialogWidthPx()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.76f)
            setGravity(Gravity.CENTER)
            setLayout(desiredWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        viewBinding.btnDialogGoC.setOnClickListener { view ->
            haptic(view, strong = true)
            dialog.dismiss()
            goToOnboarding()
        }
        viewBinding.btnDialogStay.setOnClickListener { view ->
            haptic(view)
            dialog.dismiss()
        }
        dialog.setOnDismissListener {
            if (bDialog === dialog) {
                stopTypewriter()
                stopClownMotion()
                bDialog = null
                dialogBinding = null
            }
        }

        bDialog = dialog
        dialogBinding = viewBinding
        dialog.show()
        // 个别 ROM 会在 show 时重新套用窗口尺寸，这里再压一次宽度，保证手机/车机都不溢出。
        dialog.window?.setLayout(dialogWidthPx(), ViewGroup.LayoutParams.WRAP_CONTENT)

        if (motion) {
            startClownMotion(viewBinding)
            startTypewriter(viewBinding, dialog)
        }
    }

    private fun dialogWidthPx(): Int {
        val screenWidth = resources.displayMetrics.widthPixels
        return minOf(screenWidth - dp(28), dp(DIALOG_MAX_WIDTH_DP))
    }

    /** 主句完整原文 + 「建议：推沟里」琥珀强调；逐字输出时按前缀裁剪，不改变原句。 */
    private fun buildMainText(): CharSequence {
        val raw = getString(R.string.eye_b_dialog_main_display)
        val styled = SpannableStringBuilder(raw)
        val start = raw.indexOf(MAIN_ACCENT)
        if (start >= 0) {
            styled.setSpan(
                ForegroundColorSpan(color(R.color.amber_strong)),
                start,
                start + MAIN_ACCENT.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return styled
    }

    // ------------------------------------------------------------------ 动效：摇摆 + 弹跳

    /** reduceMotion 或系统动画缩放关闭时不做任何动效（图片静止、文字整段显示）。 */
    private fun motionEnabled(): Boolean = !repo.store.reduceMotion && ValueAnimator.areAnimatorsEnabled()

    private fun startClownMotion(viewBinding: EyeDialogBBinding) {
        stopClownMotion()
        val stage = viewBinding.clownStage
        stage.rotation = 0f
        stage.translationY = 0f

        // 摇摆：绕中心 ±3.2° 来回摆；弹跳：向上 7dp 再落下。两个周期错开，动作更松弛。
        val sway = ObjectAnimator.ofFloat(stage, View.ROTATION, -3.2f, 3.2f).apply {
            duration = 520L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val hop = ObjectAnimator.ofFloat(stage, View.TRANSLATION_Y, 0f, -dp(7).toFloat()).apply {
            duration = 640L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        swayAnimator = sway
        hopAnimator = hop
        sway.start()
        hop.start()
    }

    private fun stopClownMotion() {
        swayAnimator?.cancel()
        hopAnimator?.cancel()
        swayAnimator = null
        hopAnimator = null
        dialogBinding?.clownStage?.let {
            it.rotation = 0f
            it.translationY = 0f
        }
    }

    // ------------------------------------------------------------------ 逐字文案

    private fun startTypewriter(viewBinding: EyeDialogBBinding, dialog: Dialog) {
        stopTypewriter()
        val mainText = buildMainText()
        val footerText = getString(R.string.eye_b_dialog_footer)
        viewBinding.tvDialogMain.text = ""
        viewBinding.tvDialogFooter.text = ""

        var mainCount = 0
        var footerCount = 0
        var inFooter = false
        val runnable = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                if (!inFooter) {
                    mainCount += 1
                    viewBinding.tvDialogMain.text =
                        mainText.subSequence(0, mainCount.coerceAtMost(mainText.length))
                    if (mainCount >= mainText.length) {
                        inFooter = true
                        uiHandler.postDelayed(this, FOOTER_START_DELAY_MS)
                    } else {
                        uiHandler.postDelayed(this, MAIN_CHAR_DELAY_MS)
                    }
                } else {
                    footerCount += 1
                    viewBinding.tvDialogFooter.text =
                        footerText.subSequence(0, footerCount.coerceAtMost(footerText.length))
                    if (footerCount < footerText.length) {
                        uiHandler.postDelayed(this, FOOTER_CHAR_DELAY_MS)
                    }
                }
            }
        }
        typeRunnable = runnable
        uiHandler.postDelayed(runnable, TYPE_START_DELAY_MS)
    }

    private fun stopTypewriter() {
        typeRunnable?.let { uiHandler.removeCallbacks(it) }
        typeRunnable = null
    }

    // ------------------------------------------------------------------ 小工具

    private fun haptic(view: View, strong: Boolean = false) {
        val constant = if (strong && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        runCatching { view.performHapticFeedback(constant) }
    }

    private fun color(@ColorRes res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
