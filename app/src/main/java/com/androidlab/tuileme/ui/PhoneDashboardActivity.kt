package com.androidlab.tuileme.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.androidlab.tuileme.MainActivity
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.AppStore
import com.androidlab.tuileme.data.FetchResult
import com.androidlab.tuileme.data.OtaEvaluation
import com.androidlab.tuileme.data.OtaEvaluator
import com.androidlab.tuileme.data.OtaRecord
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.OtaStateBus
import com.androidlab.tuileme.data.OtaStateSnapshot
import com.androidlab.tuileme.data.VinValidator
import com.androidlab.tuileme.data.WaitPhase
import com.androidlab.tuileme.databinding.ActivityPhoneDashboardBinding
import com.androidlab.tuileme.ui.widgets.AmbientBackdropView
import com.androidlab.tuileme.ui.widgets.RadarSweepView
import com.androidlab.tuileme.ui.widgets.RollingNumberView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import kotlin.math.abs

/**
 * 手机主界面：一张「OTA 候车票」。
 *
 * 规则全部来自 OtaEvaluator：
 * - 计划时刻前：从「天」一路倒数到「毫秒」；毫秒独立成条，字号最大最粗。
 * - 到点仍未确认：切为「已到窗口 · 已排队」，从计划时刻起向上计时，仍然精确到毫秒。
 * - 查到旧版本：只展示中性的旧版本提示，绝不切蓝色、不弹祝贺。
 * - 只有拿到不早于计划时刻的新版本，才粘性确认、变蓝并弹祝贺。
 */
class PhoneDashboardActivity : BaseActivity() {

    private lateinit var binding: ActivityPhoneDashboardBinding
    private lateinit var repo: OtaRepository
    private lateinit var store: AppStore

    private var snapshot: OtaStateSnapshot? = null
    private var isLoading = false
    private var tickerRunning = false
    private var pollJob: Job? = null
    private var nextAutoRefreshAt = 0L
    private var lastPhase: WaitPhase? = null
    private var lastProgressShown = -1f
    private var lastA11ySecond = -1L
    private var currentQuip = "“等待时长已精确到毫秒，但官方推送不按毫秒走。”"
    private var lastCelebrationAttemptAt = 0L

    private val random = Random()
    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
    private val choreographer = Choreographer.getInstance()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!tickerRunning) return
            tick()
            if (tickerRunning) choreographer.postFrameCallback(this)
        }
    }

    private val busListener: (OtaStateSnapshot) -> Unit = { snap ->
        snapshot = snap
        if (!isFinishing && !isDestroyed) render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhoneDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repo = OtaRepository.get(applicationContext)
        store = repo.store
        applyRootInsets(binding.contentRoot)

        // 天/时/分/秒按秒级变化，做上下翻页；毫秒每帧刷新，保持即时清晰。
        binding.tvDays.setRollDuration(520L)
        binding.tvHours.setRollDuration(460L)
        binding.tvMinutes.setRollDuration(420L)
        binding.tvSeconds.setRollDuration(380L)
        binding.tvMillis.setRollDuration(0L)

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnRefresh.setOnClickListener { onPrimaryAction() }
    }

    override fun onStart() {
        super.onStart()
        OtaStateBus.register(busListener)
    }

    override fun onResume() {
        super.onResume()
        if (!ensureBound()) return
        snapshot = repo.snapshot()
        applyMotionPreference()
        render()
        startTicker()
        // 生命周期状态可能要到 onResume 分发完成后才变为 RESUMED；post 一帧再判断祝贺。
        binding.root.post { maybeCelebrate(snapshot) }
        startAutoLoop()
    }

    override fun onPause() {
        stopTicker()
        pollJob?.cancel()
        pollJob = null
        nextAutoRefreshAt = 0L
        super.onPause()
    }

    override fun onStop() {
        OtaStateBus.unregister(busListener)
        super.onStop()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- routing / motion

    private fun ensureBound(): Boolean {
        if (repo.store.getProfile() != null) return true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
        return false
    }

    private fun effectsEnabled(): Boolean {
        if (store.reduceMotion) return false
        val scale = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return scale > 0f
    }

    private fun applyMotionPreference() {
        val enabled = effectsEnabled()
        binding.backdrop.setMotionEnabled(enabled)
        binding.radar.setMotionEnabled(enabled)
        binding.progressBar.setMotionEnabled(enabled)
        for (view in listOf(binding.tvDays, binding.tvHours, binding.tvMinutes, binding.tvSeconds, binding.tvMillis)) {
            view.setAnimationsEnabled(enabled)
        }
    }

    // ---------------------------------------------------------------- actions

    private fun onPrimaryAction() {
        if (isLoading) return
        val snap = snapshot ?: return
        if (snap.confirmedRecord != null) {
            startActivity(Intent(this, CelebrationActivity::class.java))
            return
        }
        binding.btnRefresh.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        lifecycleScope.launch { performRefresh(manual = true) }
    }

    private suspend fun performRefresh(manual: Boolean) {
        if (isLoading) return
        isLoading = true
        binding.radar.setScanning(effectsEnabled())
        render()

        val result: FetchResult? = try {
            repo.fetchLatest()
        } catch (ce: CancellationException) {
            isLoading = false
            binding.radar.setScanning(false)
            nextAutoRefreshAt = 0L
            if (!isFinishing && !isDestroyed) render()
            throw ce
        } catch (_: Throwable) {
            null
        }

        isLoading = false
        binding.radar.setScanning(false)
        val snap: OtaStateSnapshot = when (result) {
            is FetchResult.Success -> result.snapshot
            is FetchResult.Failure -> result.snapshot
            null -> repo.snapshot()
        }
        snapshot = snap
        nextAutoRefreshAt = System.currentTimeMillis() + store.refreshIntervalSeconds * 1000L
        currentQuip = chooseQuip(snap, result)
        if (!isFinishing && !isDestroyed) render()
        maybeCelebrate(snap)
    }

    private fun maybeCelebrate(snap: OtaStateSnapshot?) {
        if (snap == null) return
        val key = snap.celebrationKey ?: return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (store.lastCelebratedKey == key) return
        val now = System.currentTimeMillis()
        if (now - lastCelebrationAttemptAt < 900L) return
        lastCelebrationAttemptAt = now
        store.lastCelebratedKey = key
        startActivity(Intent(this, CelebrationActivity::class.java))
    }

    // ---------------------------------------------------------------- auto polling

    private fun startAutoLoop() {
        pollJob?.cancel()
        pollJob = null
        val snap = snapshot ?: return
        if (snap.confirmedRecord != null || !store.autoRefresh) {
            nextAutoRefreshAt = 0L
            updateAutoStatus(System.currentTimeMillis())
            return
        }
        val intervalMs = store.refreshIntervalSeconds * 1000L
        val now = System.currentTimeMillis()
        val last = snap.lastQueryAtMillis
        nextAutoRefreshAt = if (last <= 0L || now - last >= intervalMs) now else last + intervalMs
        pollJob = lifecycleScope.launch {
            while (isActive) {
                if (!store.autoRefresh || snapshot?.confirmedRecord != null) break
                val nowMs = System.currentTimeMillis()
                if (nextAutoRefreshAt <= 0L) {
                    nextAutoRefreshAt = nowMs + store.refreshIntervalSeconds * 1000L
                }
                val waitMs = nextAutoRefreshAt - nowMs
                if (waitMs <= 0L) {
                    if (isLoading) {
                        delay(150L)
                        continue
                    }
                    performRefresh(manual = false)
                    if (snapshot?.confirmedRecord != null) break
                    nextAutoRefreshAt = System.currentTimeMillis() + store.refreshIntervalSeconds * 1000L
                } else {
                    delay(minOf(waitMs, 400L))
                }
            }
        }
    }

    // ---------------------------------------------------------------- ticker

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun stopTicker() {
        tickerRunning = false
        choreographer.removeFrameCallback(frameCallback)
    }

    private fun tick() {
        if (!tickerRunning) return
        val snap = snapshot ?: return
        val model = snap.model ?: return
        val now = System.currentTimeMillis()
        val record = snap.confirmedRecord ?: snap.record
        val eval = OtaEvaluator.evaluate(record, model, now)
        if (eval.phase != lastPhase) {
            render()
            return
        }
        if (eval.phase == WaitPhase.CONFIRMED) {
            updateAutoStatus(now)
            return
        }
        updateCountdown(eval)
        updateProgress(eval)
        updateAutoStatus(now)
    }

    // ---------------------------------------------------------------- render

    private fun render() {
        val snap = snapshot ?: repo.snapshot()
        snapshot = snap
        val profile = snap.profile ?: return
        val model = snap.model ?: return
        val batch = snap.batch ?: return
        val now = System.currentTimeMillis()
        val record = snap.confirmedRecord ?: snap.record
        val eval = OtaEvaluator.evaluate(record, model, now)
        lastPhase = eval.phase
        val confirmed = eval.phase == WaitPhase.CONFIRMED
        // 倒数（等待开闸）时数字向下翻；窗口已开后的已等待时长向上翻。
        val rollDirection =
            if (eval.phase == WaitPhase.WINDOW_OPEN) RollingNumberView.RollDirection.UP
            else RollingNumberView.RollDirection.DOWN
        binding.tvDays.setRollDirection(rollDirection)
        binding.tvHours.setRollDirection(rollDirection)
        binding.tvMinutes.setRollDirection(rollDirection)
        binding.tvSeconds.setRollDirection(rollDirection)
        if (confirmed) {
            currentQuip = "“成了！今天你比闹钟先到。”"
        } else if (currentQuip == "“成了！今天你比闹钟先到。”") {
            currentQuip = "“等待时长已精确到毫秒，但官方推送不按毫秒走。”"
        }

        applyMotionPreference()
        binding.backdrop.setMood(
            if (confirmed) AmbientBackdropView.Mood.BLUE else AmbientBackdropView.Mood.AMBER
        )
        binding.radar.setTone(
            if (confirmed) RadarSweepView.Tone.BLUE else RadarSweepView.Tone.AMBER
        )
        binding.radar.setScanning(isLoading && effectsEnabled())
        binding.progressBar.setTone(confirmed)
        binding.cardHero.setBackgroundResource(
            if (confirmed) R.drawable.bg_t_card_blue else R.drawable.bg_t_card_amber
        )

        binding.tvModelName.text = model.name
        binding.tvModelEyebrow.text = "天神之眼 C · 城市领航（视觉版）"
        binding.tvModelMeta.text = "${model.brand.label} · VIN ${VinValidator.mask(profile.vin)}"

        binding.groupConfirmed.visibility = if (confirmed) View.VISIBLE else View.GONE
        binding.layoutCountdown.visibility = if (confirmed) View.GONE else View.VISIBLE
        binding.tvPhaseChip.visibility = if (confirmed) View.GONE else View.VISIBLE
        val blueStrong = ContextCompat.getColor(this, R.color.blue_strong)
        val amberSoft = ContextCompat.getColor(this, R.color.amber_soft)
        val amberStrong = ContextCompat.getColor(this, R.color.amber_strong)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val textMuted = ContextCompat.getColor(this, R.color.text_muted)

        if (confirmed) {
            val cr = snap.confirmedRecord ?: record
            binding.tvCountdownLabel.text = "官方已确认推送"
            binding.tvCountdownLabel.setTextColor(blueStrong)
            binding.tvConfirmedKicker.visibility = View.GONE
            binding.tvProgressLabel.text = "等待进度 · 已圆满"
            binding.tvProgressLabel.setTextColor(textSecondary)
            binding.tvProgressPercent.setTextColor(blueStrong)
            binding.tvProgressCaption.text = "官方确认已收到，本次等待正式毕业。"
            binding.tvConfirmedVersion.text = formatVersion(cr?.version)
            binding.tvConfirmedTime.text = "官方推送时间 ${cr?.pushTimeRaw?.takeIf { it.isNotBlank() } ?: "刚刚"}"
            binding.tvConfirmedLine.text = "城市领航（视觉版）\n已就绪，尊贵的你请上车。"
            binding.tvConfirmedLine.setTextColor(textPrimary)
        } else {
            binding.tvCountdownLabel.text =
                if (eval.phase == WaitPhase.WINDOW_OPEN) "预计窗口已到 · 已排队" else "距离预计开闸还有"
            binding.tvCountdownLabel.setTextColor(amberSoft)
            binding.tvConfirmedKicker.visibility = View.VISIBLE
            binding.tvPhaseChip.text =
                if (eval.phase == WaitPhase.WINDOW_OPEN) "第 ${batch.number} 批 · 窗口已开"
                else "第 ${batch.number} 批 · 倒计时中"
            binding.tvMsSub.text =
                if (eval.phase == WaitPhase.WINDOW_OPEN) "MS · 已排队" else "MS · 最后冲刺"
            binding.tvProgressLabel.text = "等待进度 · 玄学版"
            binding.tvProgressLabel.setTextColor(textSecondary)
            binding.tvProgressPercent.setTextColor(amberStrong)
            val estimate = if (batch.isEstimated) "按每月 25 日估算" else "官方已开启"
            binding.tvProgressCaption.text =
                "计划开闸 ${batch.dateLabel} 00:00（$estimate）· 99% 封顶，官方确认才给 100%。"
            binding.tvProgressCaption.setTextColor(textMuted)
        }

        renderNotice(snap, eval, confirmed, batch.dateLabel)
        binding.tvQuip.text = currentQuip
        binding.tvLastQuery.text = formatLastQuery(snap)
        binding.tvLastQuery.setTextColor(textMuted)

        updateCountdown(eval)
        updateProgress(eval, animate = true, force = true)
        updateAutoStatus(now)
        updateButton(confirmed)
    }

    private fun updateButton(confirmed: Boolean) {
        val btn = binding.btnRefresh
        val amber = ContextCompat.getColor(this, R.color.amber)
        val amberInk = ContextCompat.getColor(this, R.color.amber_ink)
        val blue = ContextCompat.getColor(this, R.color.blue)
        val blueInk = ContextCompat.getColor(this, R.color.blue_ink)
        btn.isEnabled = !isLoading
        btn.alpha = if (isLoading) 0.74f else 1f
        if (confirmed) {
            btn.text = "再听一遍恭喜"
            btn.setIconResource(R.drawable.ic_v_heart)
            btn.backgroundTintList = ColorStateList.valueOf(blue)
            btn.setTextColor(blueInk)
            btn.iconTint = ColorStateList.valueOf(blueInk)
        } else {
            btn.backgroundTintList = ColorStateList.valueOf(amber)
            btn.setTextColor(amberInk)
            btn.iconTint = ColorStateList.valueOf(amberInk)
            if (isLoading) {
                btn.text = "正在替你去官方门口张望…"
                btn.setIconResource(R.drawable.ic_v_refresh)
            } else {
                btn.text = "刷新推送状态"
                btn.setIconResource(R.drawable.ic_v_refresh)
            }
        }
    }

    private fun renderNotice(
        snap: OtaStateSnapshot,
        eval: OtaEvaluation,
        confirmed: Boolean,
        planDateLabel: String,
    ) {
        val amber = ContextCompat.getColor(this, R.color.amber)
        val blue = ContextCompat.getColor(this, R.color.blue)
        val danger = ContextCompat.getColor(this, R.color.danger)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)

        var message: String
        var iconRes: Int
        var tint: Int
        when {
            confirmed -> {
                val cr = snap.confirmedRecord ?: snap.record
                val version = cr?.version?.takeIf { it.isNotBlank() }?.let { formatVersion(it) } ?: "新版本"
                val crForEarly = snap.confirmedRecord ?: snap.record
                val pushAt = crForEarly?.pushTimeMillis
                    ?: OtaEvaluator.parsePushTime(crForEarly?.pushTimeRaw)
                val early = pushAt != null && pushAt < eval.planAtMillis
                message = if (early) {
                    "官方已确认：$version · 计划日前不足 10 天的提前推送，按新版本确认。"
                } else {
                    "官方已确认：$version · 城市领航（视觉版）已就绪。"
                }
                iconRes = R.drawable.ic_v_check
                tint = blue
            }
            snap.lastError != null -> {
                message = "官方门口有点挤：${snap.lastError} 稍后会自动重试，也可以再戳一次刷新。"
                iconRes = R.drawable.ic_v_info
                tint = danger
            }
            eval.hasOldUpdate -> {
                val version = snap.record?.version?.takeIf { it.isNotBlank() } ?: "旧版本"
                val at = snap.record?.pushTimeRaw?.takeIf { it.isNotBlank() } ?: "日期未知"
                message = "旧版本，不算数。官方查到 $version（推送时间 $at），比本批计划日 $planDateLabel 早 10 天或以上 → 继续等新版本。"
                iconRes = R.drawable.ic_v_clock
                tint = amber
            }
            eval.hasUnverifiableUpdate -> {
                message = "查到一条日期不明的升级记录。稳妥起见，按未推送处理，咱们不提前开香槟。"
                iconRes = R.drawable.ic_v_info
                tint = amber
            }
            snap.record != null -> {
                message = "官方目前：还没轮到你。系统数据有同步延迟，我们继续盯着。"
                iconRes = R.drawable.ic_v_clock
                tint = amber
            }
            isLoading -> {
                message = "正在替你去官方门口张望…"
                iconRes = R.drawable.ic_v_radar
                tint = amber
            }
            else -> {
                message = "刚搬好小板凳，还没问过官方。点下面按钮，先去敲个门。"
                iconRes = R.drawable.ic_v_radar
                tint = amber
            }
        }
        binding.tvNotice.text = message
        binding.tvNotice.setTextColor(if (confirmed) textPrimary else ContextCompat.getColor(this, R.color.text_secondary))
        binding.ivNotice.setImageResource(iconRes)
        binding.ivNotice.imageTintList = ColorStateList.valueOf(tint)
    }

    private fun updateCountdown(eval: OtaEvaluation) {
        if (eval.phase == WaitPhase.CONFIRMED) return
        val duration = when (eval.phase) {
            WaitPhase.WINDOW_OPEN -> eval.elapsedSincePlanMillis
            else -> eval.remainingMillis
        }.coerceAtLeast(0L)
        val days = duration / 86_400_000L
        val hours = (duration / 3_600_000L) % 24L
        val minutes = (duration / 60_000L) % 60L
        val seconds = (duration / 1_000L) % 60L
        val millis = (duration % 1_000L).toInt()

        val daysText = String.format(Locale.US, "%02d", days)
        val hoursText = String.format(Locale.US, "%02d", hours)
        val minutesText = String.format(Locale.US, "%02d", minutes)
        val secondsText = String.format(Locale.US, "%02d", seconds)
        val millisText = String.format(Locale.US, ".%03d", millis)
        binding.tvDays.setValue(daysText)
        binding.tvHours.setValue(hoursText)
        binding.tvMinutes.setValue(minutesText)
        binding.tvSeconds.setValue(secondsText)
        binding.tvMillis.setValue(millisText, animate = false)

        val a11ySec = duration / 1000L
        if (a11ySec != lastA11ySecond) {
            lastA11ySecond = a11ySec
            val prefix = if (eval.phase == WaitPhase.WINDOW_OPEN) "预计窗口已到，已等待" else "距离预计开闸还有"
            binding.layoutCountdown.contentDescription =
                "$prefix $days 天 $hours 小时 $minutes 分 $seconds 秒"
        }
    }

    private fun updateProgress(eval: OtaEvaluation, animate: Boolean = true, force: Boolean = false) {
        val confirmed = eval.phase == WaitPhase.CONFIRMED
        val target = if (confirmed) 100f else eval.progressPercent.coerceIn(0f, 99f)
        val percentText = if (confirmed) "100%" else String.format(Locale.US, "%.1f%%", target)
        if (binding.tvProgressPercent.text.toString() != percentText) {
            binding.tvProgressPercent.text = percentText
        }
        val shouldSet = force || lastProgressShown < 0f ||
            abs(target - lastProgressShown) >= 0.049f ||
            (confirmed && lastProgressShown < 99.95f)
        if (shouldSet) {
            binding.progressBar.setProgress(target, animate = animate)
            lastProgressShown = target
        }
    }

    private fun updateAutoStatus(now: Long) {
        val snap = snapshot ?: return
        val confirmed = snap.confirmedRecord != null
        val auto = store.autoRefresh
        val text: String = when {
            confirmed -> "已确认推送 · 自动查询收工"
            !auto -> "自动查询已关闭 · 手动问问官方"
            isLoading -> "正在替你去官方门口张望…"
            nextAutoRefreshAt > now -> {
                val secs = ((nextAutoRefreshAt - now + 999L) / 1000L).coerceAtLeast(0L)
                String.format(Locale.US, "自动查询中 · 下次 %02d:%02d 后", secs / 60L, secs % 60L)
            }
            else -> "自动查询中 · 马上再问一次"
        }
        if (binding.tvAutoStatus.text.toString() != text) binding.tvAutoStatus.text = text

        val dotColor = when {
            confirmed -> ContextCompat.getColor(this, R.color.blue)
            !auto -> ContextCompat.getColor(this, R.color.text_muted)
            else -> ContextCompat.getColor(this, R.color.amber)
        }
        binding.dotAuto.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.tvAutoStatus.setTextColor(
            if (!auto && !confirmed) ContextCompat.getColor(this, R.color.text_muted)
            else ContextCompat.getColor(this, R.color.text_secondary)
        )
    }

    // ---------------------------------------------------------------- copy / format helpers

    private fun formatLastQuery(snap: OtaStateSnapshot): String {
        val count = snap.queryCount
        return if (snap.lastQueryAtMillis <= 0L) {
            "还没问过 · 已问 $count 次"
        } else {
            val t = timeFormatter.format(Instant.ofEpochMilli(snap.lastQueryAtMillis))
            "上次 $t · 已问 $count 次"
        }
    }

    private fun formatVersion(raw: String?): String {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return "NEW"
        return if (v.startsWith("V", ignoreCase = true)) v.uppercase(Locale.US) else "V$v"
    }

    private fun chooseQuip(snap: OtaStateSnapshot, result: FetchResult?): String {
        val now = System.currentTimeMillis()
        val eval = snap.model?.let {
            OtaEvaluator.evaluate(snap.confirmedRecord ?: snap.record, it, now)
        }
        return when {
            snap.confirmedRecord != null ->
                "“成了！今天你比闹钟先到。”"
            result is FetchResult.Failure || snap.lastError != null ->
                pick(errorQuips)
            eval?.hasOldUpdate == true ->
                "“官方扔来一个旧版本。别激动，日期没对上，不算。”"
            eval?.hasUnverifiableUpdate == true ->
                "“官方回了个日期谜语。稳妥起见，咱按没推算。”"
            snap.record != null && snap.record?.hasUpdate == false ->
                pick(noUpdateQuips)
            result is FetchResult.Success ->
                pick(noUpdateQuips)
            else -> currentQuip
        }
    }

    private fun pick(options: List<String>): String {
        if (options.isEmpty()) return currentQuip
        var next = options[random.nextInt(options.size)]
        if (next == currentQuip && options.size > 1) {
            next = options[(options.indexOf(next) + 1) % options.size]
        }
        return next
    }

    private val noUpdateQuips = listOf(
        "“再刷一次，万一呢。”",
        "“官方：在装了在装了，别催。”",
        "“你负责点，我负责盯，OTA 负责迟到。”",
        "“今天的等待，是明天的城市领航。”",
        "“玄学不是迷信，是还没推到的科学。”",
        "“车已经到路口了，就差官方放行。”",
        "“刷新不是万能，但不刷新万万不能。”",
        "“稳住，别把车机刷成砖。”",
        "“已替你去官方门口张望，目前只看到很多车。”",
        "“愿你下次点开这里，是因为已经推了。”",
        "“官方说：让子弹再飞一会儿。”",
    )

    private val errorQuips = listOf(
        "“网线可能也在排队，稍后再问问。”",
        "“官方门口今天风有点大，数据没挤进来。”",
        "“不是你的问题，是网络先开小差了。”",
    )
}
