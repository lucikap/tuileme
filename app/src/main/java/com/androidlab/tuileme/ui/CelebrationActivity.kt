package com.androidlab.tuileme.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.OtaRecord
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.OtaStateSnapshot
import com.androidlab.tuileme.data.VinValidator
import com.androidlab.tuileme.databinding.ActivityCelebrationBinding
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 确认推送祝贺页（手机竖屏 / 车机横屏共用）。
 *
 * - 数据只读 `OtaRepository.snapshot()`；`confirmedRecord == null` 时直接 finish，绝不展示空页。
 * - onCreate 写入 `store.lastCelebratedKey = celebrationKey`，Dashboard 以此避免同一次确认反复弹窗；
 *   从「再听一遍恭喜」进入也照常写入。
 * - 「减少动效」开启时：不启动粒子、不做入场动画、不震动（页面内容与信息完整保留）。
 * - 震动/动画/彩带全部包裹异常保护，任何一项失败都不能影响页面展示与返回。
 */
class CelebrationActivity : BaseActivity() {

    private lateinit var binding: ActivityCelebrationBinding
    private var kickerPulse: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCelebrationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)

        val repo = OtaRepository.get(applicationContext)
        val snapshot = repo.snapshot()
        val confirmed = snapshot.confirmedRecord
        if (confirmed == null) {
            // 异常直达（没有已确认记录）：不展示空页/假祝贺，直接返回。
            finish()
            return
        }

        // 庆祝去重 key：Dashboard 的 onResume 据此避免反复弹祝贺。
        // 从「再听一遍恭喜」进入时也照常写入，保证状态一致。
        val key = snapshot.celebrationKey
        if (!key.isNullOrBlank()) repo.store.lastCelebratedKey = key

        val reduceMotion = repo.store.reduceMotion
        bindSnapshot(snapshot, confirmed)
        bindActions()
        playEntrance(reduceMotion)
        if (!reduceMotion) {
            // 触感只是加分项：模拟器/无马达车机/被系统禁用，都不能影响祝贺页。
            runCatching { celebrateHaptics() }
        }
    }

    override fun onDestroy() {
        kickerPulse?.cancel()
        kickerPulse = null
        super.onDestroy()
    }

    // ==================== 数据绑定 ====================

    private fun bindSnapshot(snapshot: OtaStateSnapshot, confirmed: OtaRecord) {
        val version = confirmed.version
            .ifBlank { snapshot.record?.version.orEmpty() }
            .trim()
        binding.celValueVersion.text =
            version.ifBlank { getString(R.string.cel_unknown) }

        val pushRaw = confirmed.pushTimeRaw
            .ifBlank { snapshot.record?.pushTimeRaw.orEmpty() }
            .trim()
        val pushText = pushRaw.ifBlank { formatPushTime(confirmed.pushTimeMillis) }
        binding.celValuePushTime.text =
            pushText.ifBlank { getString(R.string.cel_unknown) }

        val profile = snapshot.profile
        val model = snapshot.model
        if (profile != null && model != null) {
            binding.celVehicleRow.visibility = View.VISIBLE
            binding.celValueVehicle.text = getString(
                R.string.cel_vehicle_format,
                model.fullName,
                VinValidator.mask(profile.vin)
            )
        } else {
            binding.celVehicleRow.visibility = View.GONE
        }
    }

    private fun formatPushTime(millis: Long?): String {
        if (millis == null || millis <= 0L) return ""
        return runCatching {
            Instant.ofEpochMilli(millis).atZone(SHANGHAI).format(PUSH_TIME_FORMAT)
        }.getOrDefault("")
    }

    private fun bindActions() {
        val finishWithTap = View.OnClickListener { view ->
            runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
            finish()
        }
        binding.celBtnAccept.setOnClickListener(finishWithTap)
        binding.celBtnRadar.setOnClickListener(finishWithTap)
    }

    // ==================== 入场动画 / 彩带 / 触感 ====================

    private fun playEntrance(reduceMotion: Boolean) {
        // 彩带层：减少动效时静态无粒子；否则等 onAttached / 尺寸就绪后自动 burst（约 6 秒）。
        binding.celebrationConfetti.setMotionEnabled(!reduceMotion)

        val animated = listOf(
            binding.celEmblem to 0L,
            binding.celebrationTitle to 60L,
            binding.celSubtitle to 130L,
            binding.celDivider to 170L,
            binding.celInfoCard to 210L,
            binding.celButtonRow to 280L,
            binding.celFootnote to 320L
        )

        if (reduceMotion) {
            // 不做任何位移/闪烁/粒子/震动；内容直接完整呈现。
            animated.forEach { (view, _) ->
                view.alpha = 1f
                view.translationY = 0f
            }
            binding.celKickerPill.alpha = 1f
            binding.celKickerPill.scaleX = 1f
            binding.celKickerPill.scaleY = 1f
            binding.celKicker.alpha = 1f
            return
        }

        // 顶部「难道说！！！」先弹入。
        binding.celKickerPill.alpha = 0f
        binding.celKickerPill.scaleX = 0.82f
        binding.celKickerPill.scaleY = 0.82f
        binding.celKickerPill.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(70L)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .start()

        // 主标题 / 副文案 / 信息条 / 按钮依次淡入上移（400-600ms）。
        val offsetPx = dp(16).toFloat()
        animated.forEach { (view, delay) ->
            view.alpha = 0f
            view.translationY = offsetPx
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(delay + 60L)
                .setDuration(520L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }

        // 小字轻轻闪三下：alpha 1 -> 0.38 -> 1，重复 2 次后停在 1。
        kickerPulse?.cancel()
        kickerPulse = ValueAnimator.ofFloat(1f, 0.38f, 1f).apply {
            duration = 1300L
            startDelay = 780L
            repeatCount = 2
            addUpdateListener { anim ->
                binding.celKicker.alpha = (anim.animatedValue as? Float) ?: 1f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    binding.celKicker.alpha = 1f
                }
            })
            start()
        }
    }

    /** 一次完整的祝贺触感：短促「哒-哒—」，不是持续长震。失败静默忽略。 */
    private fun celebrateHaptics() {
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = longArrayOf(0L, 36L, 64L, 52L, 56L, 130L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
        val PUSH_TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    }
}
