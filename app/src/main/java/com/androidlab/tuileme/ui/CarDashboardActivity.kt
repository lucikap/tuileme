package com.androidlab.tuileme.ui

import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.androidlab.tuileme.MainActivity
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.AppStore
import com.androidlab.tuileme.data.OtaEvaluation
import com.androidlab.tuileme.data.OtaEvaluator
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.OtaStateBus
import com.androidlab.tuileme.data.OtaStateSnapshot
import com.androidlab.tuileme.data.VinValidator
import com.androidlab.tuileme.data.WaitPhase
import com.androidlab.tuileme.databinding.ActivityCarDashboardBinding
import com.androidlab.tuileme.service.MonitorController
import com.androidlab.tuileme.ui.widgets.RollingNumberView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 车机端「推送雷达主控台」（横屏 1280×720dp 基准，超宽屏内容最大 1480dp；根可滚动兜底）。
 *
 * 状态全部来自 core 的 OtaStateSnapshot + OtaEvaluator：
 * - 阶段：WAITING 剩余倒计时 / WINDOW_OPEN 自计划时刻起的已等时长 / CONFIRMED 已推信息（蓝态）；
 * - 旧版本（has_update=true 但比本批计划日早 10 天或以上，由 core 判定）常驻琥珀警示，绝不计入确认、绝不蓝闪、绝不庆祝；
 * - has_update=false 为中性提示；无记录/加载中/网络失败/日期不明/确认均独立成块；
 * - 倒计时与进度由 Choreographer 逐帧重算（毫秒为主角，进度精确 1 位小数），onResume 启动 / onPause 停止；
 * - 自动查询协调：onResume 调 MonitorController.sync；Service 运行时只监听 OtaStateBus + 本地时钟；
 *   Service 未运行且 autoRefresh 时由 Activity 自己按周期 fetchLatest（进入即查：距上次 >10s 或无记录）。
 *
 * 线程模型：所有 UI / 状态 / 定时器都在主线程；fetchLatest 在 lifecycleScope 中挂起等待（core 内部切 IO），
 * OtaStateBus 保证主线程回调；因此 snapshot / isRefreshing / ticker 无需额外锁。
 */
class CarDashboardActivity : BaseActivity() {

    private lateinit var binding: ActivityCarDashboardBinding
    private lateinit var repo: OtaRepository
    private lateinit var store: AppStore

    private var snapshot: OtaStateSnapshot? = null
    private var isRefreshing = false
    private var fetchJob: Job? = null
    private var fetchStartedAt = 0L
    private var isResumed = false
    private var destroyed = false
    private var busRegistered = false

    // 逐帧渲染
    private var tickerRunning = false
    private var lastTickSecond = -1L
    private var lastFramePhase: WaitPhase? = null
    private var lastFrameConfirmed = false
    private var lastUiBlue: Boolean? = null
    private var lastStatusDotRes = 0
    private var lastRollEnabled: Boolean? = null

    // 服务 / 本地轮询协调
    private var serviceExpected = false
    private var serviceWaitUntil = 0L
    private var localScheduleInitialized = false
    private var localNextFetchAt = 0L

    // 自动祝贺去重（持久化 key 由 store.lastCelebratedKey 持有）
    private var lastCelebrationLaunchAt = 0L

    private val busListener: (OtaStateSnapshot) -> Unit = { snap ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handleSnapshot(snap)
        } else {
            runOnUiThread { handleSnapshot(snap) }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!tickerRunning || !isResumed || destroyed) return
            try {
                val now = System.currentTimeMillis()
                renderFrame(now)
                val second = now / 1000L
                if (second != lastTickSecond) {
                    lastTickSecond = second
                    onSecondTick(now)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "frame failed: ${t.javaClass.simpleName}")
            }
            if (tickerRunning) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // ============================================================ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = OtaRepository.get(applicationContext)
        store = repo.store
        if (!store.hasAcceptedAgreement() || store.getProfile() == null) {
            routeOut()
            return
        }
        binding = ActivityCarDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)
        configureRollingNumbers()
        snapshot = repo.snapshot()
        setupClicks()
        renderStatic(System.currentTimeMillis())
    }

    override fun onStart() {
        super.onStart()
        if (!::binding.isInitialized || destroyed) return
        if (!busRegistered) {
            OtaStateBus.register(busListener)
            busRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized || destroyed) return
        if (!guardReady()) return
        isResumed = true
        snapshot = repo.snapshot()
        if (fetchJob?.isActive != true) isRefreshing = false
        localScheduleInitialized = false

        // 让 Service 根据最新设置/权限启停；随后判断是否要等它起来，避免与 Activity 双轮询。
        MonitorController.sync(this)
        val now = System.currentTimeMillis()
        if (!MonitorController.isServiceRunning(this) && MonitorController.isDesired(this)) {
            serviceWaitUntil = now + SERVICE_START_WAIT_MS
        }
        serviceExpected = false
        reconcileServiceMode(now, force = true)
        renderStatic(now)
        renderFrame(now)
        updateModeTexts(now)
        startTicker()
        snapshot?.let { maybeAutoCelebrate(it) }
    }

    override fun onPause() {
        isResumed = false
        stopTicker()
        super.onPause()
    }

    override fun onStop() {
        if (busRegistered) {
            OtaStateBus.unregister(busListener)
            busRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        stopTicker()
        super.onDestroy()
    }

    private fun setupClicks() {
        binding.btnSettings.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            try {
                startActivity(Intent(this, SettingsActivity::class.java))
            } catch (t: Throwable) {
                Log.w(TAG, "open settings failed: ${t.javaClass.simpleName}")
            }
        }
        binding.btnRefresh.setOnClickListener { view -> onManualRefresh(view) }
        binding.tvAutoStatus.setOnClickListener { view -> onManualRefresh(view) }
        binding.btnCelebrate.setOnClickListener { onCelebrateAgain() }
    }

    private fun onManualRefresh(source: View) {
        if (isRefreshing) return
        if (!guardReady()) return
        hapticConfirm(source)
        startFetch(auto = false, now = System.currentTimeMillis())
    }

    private fun onCelebrateAgain() {
        if (!::binding.isInitialized) return
        hapticConfirm(binding.btnCelebrate)
        val key = snapshot?.celebrationKey
        if (key != null) store.lastCelebratedKey = key
        lastCelebrationLaunchAt = System.currentTimeMillis()
        launchCelebration()
    }

    /** 关键点击的确认触感：API 30+ 用 CONFIRM（系统定义为「确认」），旧系统回退 KEYBOARD_TAP。 */
    private fun hapticConfirm(view: View) {
        val constant = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(constant)
    }

    // ============================================================ 守卫 / 路由

    private fun guardReady(): Boolean {
        if (!::binding.isInitialized) return false
        if (!store.hasAcceptedAgreement() || store.getProfile() == null) {
            routeOut()
            return false
        }
        return true
    }

    /** 被解绑 / 协议失效：回路由器重新分流，避免空档案访问崩溃。 */
    private fun routeOut() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            )
        } catch (_: Throwable) {
        }
        finish()
    }

    // ============================================================ 快照 / 祝贺

    private fun handleSnapshot(snap: OtaStateSnapshot) {
        if (destroyed || !::binding.isInitialized) return
        snapshot = snap
        if (snap.profile == null || !store.hasAcceptedAgreement()) {
            if (isResumed) routeOut()
            return
        }
        if (!isResumed) return
        val now = System.currentTimeMillis()
        renderStatic(now)
        renderFrame(now)
        updateModeTexts(now)
        maybeAutoCelebrate(snap)
    }

    /**
     * 自动弹祝贺：仅在 RESUMED、snapshot.celebrationKey 非空且 store.lastCelebratedKey != key 时，
     * 先写 lastCelebratedKey=key 再启动 CelebrationActivity。从祝贺页返回后 key 相等 → 不再弹。
     */
    private fun maybeAutoCelebrate(snap: OtaStateSnapshot) {
        if (!isResumed || isFinishing || isDestroyed) return
        val key = snap.celebrationKey ?: return
        if (store.lastCelebratedKey == key) return
        val now = System.currentTimeMillis()
        if (now - lastCelebrationLaunchAt < CELEBRATE_DEBOUNCE_MS) return
        lastCelebrationLaunchAt = now
        store.lastCelebratedKey = key
        launchCelebration()
    }

    private fun launchCelebration() {
        try {
            startActivity(Intent(this, CelebrationActivity::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "launch celebration failed: ${t.javaClass.simpleName}")
        }
    }

    // ============================================================ 取数（手动 / 本地自动）

    private fun startFetch(auto: Boolean, now: Long) {
        if (isRefreshing) return
        if (!::binding.isInitialized || destroyed) return
        if (!guardReady()) return
        isRefreshing = true
        fetchStartedAt = now
        if (auto && !serviceExpected) {
            // 乐观推进，避免请求在途时被同一秒重复触发
            localNextFetchAt = now + intervalMs()
        }
        renderStatic(now)
        fetchJob = lifecycleScope.launch {
            try {
                repo.fetchLatest()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "fetch failed: ${t.javaClass.simpleName}")
            } finally {
                if (!destroyed) {
                    isRefreshing = false
                    if (isResumed && ::binding.isInitialized) {
                        val finishedAt = System.currentTimeMillis()
                        val latest = runCatching { repo.snapshot() }.getOrNull()
                        if (latest != null) {
                            snapshot = latest
                            if (!serviceExpected && store.autoRefresh && localScheduleInitialized) {
                                // 失败也按周期重试；以 core 的 lastQueryAtMillis 为准，不狂刷
                                val lastAt = latest.lastQueryAtMillis
                                localNextFetchAt = maxOf(lastAt, fetchStartedAt, finishedAt - 1L) + intervalMs()
                            }
                        }
                        renderStatic(finishedAt)
                        renderFrame(finishedAt)
                        updateModeTexts(finishedAt)
                        if (latest != null) maybeAutoCelebrate(latest)
                    }
                }
            }
        }
    }

    // ============================================================ 服务 / 本地轮询协调

    private fun intervalMs(): Long = store.refreshIntervalSeconds.coerceAtLeast(30) * 1000L

    private fun beginLocalSchedule(now: Long) {
        if (serviceExpected || !store.autoRefresh) {
            localScheduleInitialized = false
            return
        }
        localScheduleInitialized = true
        val lastAt = snapshot?.lastQueryAtMillis ?: 0L
        // 进入（或回到）本地模式：距上次 > 10s 或无记录 → 立即查一次；否则等上次 + 周期
        localNextFetchAt = if (lastAt <= 0L || now - lastAt > ENTER_FETCH_STALE_MS) {
            now
        } else {
            lastAt + intervalMs()
        }
    }

    /**
     * 计算「现在是否由 Service 值守」：
     * - isServiceRunning → 是；
     * - 配置要求 Service 且刚调用 sync（尚未起来）→ 短暂等待它起来，期间不自己轮询；
     * - 超时仍未起来 → 回落本地查询（autoRefresh 开）或手动模式。
     */
    private fun reconcileServiceMode(now: Long, force: Boolean = false) {
        val running = MonitorController.isServiceRunning(this)
        val desired = MonitorController.isDesired(this)
        val expecting = !running && desired && now < serviceWaitUntil
        val newExpected = running || expecting
        val changed = newExpected != serviceExpected
        serviceExpected = newExpected
        if (changed || force) {
            localScheduleInitialized = false
            if (!newExpected) beginLocalSchedule(now)
        } else if (newExpected) {
            localScheduleInitialized = false
        } else if (store.autoRefresh && !localScheduleInitialized) {
            beginLocalSchedule(now)
        }
        updateModeTexts(now)
    }

    private fun onSecondTick(now: Long) {
        // 系统动画缩放 / 减少动效可能在设置里被改动：每秒对齐一次翻页开关（widget 自身也会检测系统缩放）
        applyRollAnimationSetting()
        reconcileServiceMode(now)
        if (!serviceExpected) {
            if (store.autoRefresh) {
                if (!localScheduleInitialized) beginLocalSchedule(now)
                if (localScheduleInitialized && !isRefreshing && now >= localNextFetchAt) {
                    startFetch(auto = true, now = now)
                }
            } else {
                localScheduleInitialized = false
            }
        } else {
            localScheduleInitialized = false
        }
        updateModeTexts(now)
    }

    private fun updateModeTexts(now: Long) {
        if (!::binding.isInitialized) return
        val auto = store.autoRefresh
        val interval = store.refreshIntervalSeconds.coerceAtLeast(30)
        val watch = serviceExpected

        val statusRes: Int
        val dotRes: Int
        val statusColorRes: Int
        when {
            watch -> {
                statusRes = R.string.car_status_watch
                dotRes = R.drawable.bg_car_dot_green
                statusColorRes = R.color.text_primary
            }
            auto -> {
                statusRes = R.string.car_status_local
                dotRes = R.drawable.bg_car_dot_amber
                statusColorRes = R.color.text_secondary
            }
            else -> {
                statusRes = R.string.car_status_manual
                dotRes = R.drawable.bg_car_dot_muted
                statusColorRes = R.color.text_secondary
            }
        }
        setTextIfChanged(binding.tvServiceState, getString(statusRes))
        binding.tvServiceState.setTextColor(color(statusColorRes))
        if (lastStatusDotRes != dotRes) {
            lastStatusDotRes = dotRes
            binding.viewServiceDot.setBackgroundResource(dotRes)
        }

        val autoText: String = when {
            watch && auto -> getString(R.string.car_auto_service, interval)
            watch && !auto -> getString(R.string.car_auto_service_off)
            !auto -> getString(R.string.car_auto_off)
            isRefreshing -> getString(R.string.car_auto_local_loading, interval)
            !localScheduleInitialized -> getString(R.string.car_auto_soon, interval)
            else -> {
                val remain = (localNextFetchAt - now).coerceAtLeast(0L)
                getString(R.string.car_auto_local, formatMmSs(remain), interval)
            }
        }
        setTextIfChanged(binding.tvAutoStatus, autoText)
        binding.tvAutoStatus.contentDescription = getString(R.string.car_auto_cd, autoText)
        val autoColor = color(if (!auto) R.color.amber_soft else R.color.text_secondary)
        if (binding.tvAutoStatus.currentTextColor != autoColor) {
            binding.tvAutoStatus.setTextColor(autoColor)
        }
    }

    private fun formatMmSs(ms: Long): String {
        val totalSec = ((ms + 999L) / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    // ============================================================ 逐帧渲染

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        lastTickSecond = -1L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopTicker() {
        if (!tickerRunning) return
        tickerRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        if (::binding.isInitialized) binding.carRadar.setAnimating(false)
    }

    /**
     * 用 core 的规则实时求值：始终传 `confirmedRecord ?: record`（粘性确认优先），
     * remaining/elapsed/progress/phase 均来自 OtaEvaluator，不复制任何判定逻辑。
     */
    private fun evalAt(now: Long): OtaEvaluation? {
        val snap = snapshot ?: return null
        val model = snap.model ?: return null
        return OtaEvaluator.evaluate(snap.confirmedRecord ?: snap.record, model, now)
    }

    private fun renderFrame(now: Long) {
        if (!::binding.isInitialized) return
        val snap = snapshot ?: return
        val eval = evalAt(now) ?: return
        val confirmed = eval.phase == WaitPhase.CONFIRMED || snap.confirmedRecord != null

        // 阶段跃迁（WAITING → WINDOW_OPEN / CONFIRMED）时刷新静态标签
        if (eval.phase != lastFramePhase || confirmed != lastFrameConfirmed) {
            renderStatic(now)
        }

        if (!confirmed) {
            val total = (if (eval.phase == WaitPhase.WINDOW_OPEN) {
                eval.elapsedSincePlanMillis
            } else {
                eval.remainingMillis
            }).coerceAtLeast(0L)
            val secs = total / 1000L
            // 高层单位：仅在显示值变化时 setValue → RollingNumberView 上下翻页（时长见 configureRollingNumbers）
            setRollingValue(binding.tvDays, two(secs / 86400L))
            setRollingValue(binding.tvHours, two((secs % 86400L) / 3600L))
            setRollingValue(binding.tvMinutes, two((secs % 3600L) / 60L))
            setRollingValue(binding.tvSeconds, two(secs % 60L))
            // 毫秒：不翻页，逐毫秒精确 snap（duration 0 + animate=false），避免糊字与高频重排
            setRollingValue(binding.tvMs, "." + (total % 1000L).toString().padStart(3, '0'), animate = false)
        }

        // 进度：用 core evaluation.progressPercent（一位小数），并用动画平滑到目标宽度
        val pct = eval.progressPercent.coerceIn(0f, 100f)
        val pctText = getString(R.string.car_progress_percent, pct)
        if (binding.tvProgressPercent.text?.toString() != pctText) {
            binding.tvProgressPercent.text = pctText
            binding.progressBar.contentDescription = getString(R.string.car_progress_cd, pctText)
        }
        binding.progressBar.setProgressSmooth(pct, animate = !store.reduceMotion)
    }

    /** 静态内容（phase/确认态/加载态/结果块/配色）——只在快照变化、阶段变化、加载状态变化或 onResume 时调用。 */
    private fun renderStatic(now: Long) {
        if (!::binding.isInitialized) return
        val snap = snapshot ?: return
        val profile = snap.profile ?: return
        val model = snap.model ?: return
        val batch = snap.batch ?: model.batch
        val eval = evalAt(now) ?: return
        val confirmed = eval.phase == WaitPhase.CONFIRMED || snap.confirmedRecord != null
        val confirmedRecord = snap.confirmedRecord ?: snap.record?.takeIf { confirmed }
        val record = snap.record
        val old = !confirmed && record?.hasUpdate == true && eval.hasOldUpdate
        // has_update=true 但既非旧版本也非确认 → 只能是日期不明；保守按未推送展示
        val unverifiable = !confirmed && record?.hasUpdate == true && !eval.hasOldUpdate
        val noUpdate = !confirmed && record != null && !record.hasUpdate
        val loading = isRefreshing
        val error = snap.lastError?.trim().orEmpty()
        val reduceMotion = store.reduceMotion
        val amber = color(R.color.amber)
        val amberSoft = color(R.color.amber_soft)
        val amberStrong = color(R.color.amber_strong)
        val blue = color(R.color.blue)
        val blueStrong = color(R.color.blue_strong)
        val danger = color(R.color.danger)

        lastFramePhase = eval.phase
        lastFrameConfirmed = confirmed
        applyRollAnimationSetting()
        // 翻页方向：倒计时递减 → DOWN；窗口已到后的已等时长递增 → UP（由 core 的 phase 决定）
        val rollDir = if (eval.phase == WaitPhase.WINDOW_OPEN) {
            RollingNumberView.RollDirection.UP
        } else {
            RollingNumberView.RollDirection.DOWN
        }
        binding.tvDays.setRollDirection(rollDir)
        binding.tvHours.setRollDirection(rollDir)
        binding.tvMinutes.setRollDirection(rollDir)
        binding.tvSeconds.setRollDirection(rollDir)

        // ---------- 顶栏：批次胶囊（琥珀 ↔ 蓝） ----------
        val batchPill = when {
            now >= batch.planAtMillis ->
                getString(R.string.car_batch_pill_open, batch.number, batch.dateLabel)
            batch.isEstimated ->
                getString(R.string.car_batch_pill_plan_est, batch.number, batch.dateLabel)
            else ->
                getString(R.string.car_batch_pill_plan, batch.number, batch.dateLabel)
        }
        setTextIfChanged(binding.tvBatchPill, batchPill)
        binding.tvBatchPill.setTextColor(if (confirmed) blueStrong else amberSoft)
        binding.pillBatch.setBackgroundResource(if (confirmed) R.drawable.bg_car_pill_blue else R.drawable.bg_car_pill_amber)
        binding.viewBatchDot.setBackgroundResource(if (confirmed) R.drawable.bg_car_dot_blue else R.drawable.bg_car_dot_amber)

        // ---------- 左栏：车型 / VIN / 状态 ----------
        setTextIfChanged(binding.tvModelName, model.name)
        setTextIfChanged(binding.tvBrandBatch, getString(R.string.car_brand_batch, model.brand.label, batch.number))
        setTextIfChanged(binding.tvVin, getString(R.string.car_vin, VinValidator.mask(profile.vin)))
        val stateRes = when {
            confirmed -> R.string.car_state_confirmed
            error.isNotEmpty() -> R.string.car_state_error
            eval.phase == WaitPhase.WINDOW_OPEN -> R.string.car_state_window
            else -> R.string.car_state_waiting
        }
        setTextIfChanged(binding.tvState, getString(stateRes))
        val stateColor = when {
            confirmed -> blueStrong
            error.isNotEmpty() -> danger
            else -> amberSoft
        }
        if (binding.tvState.currentTextColor != stateColor) binding.tvState.setTextColor(stateColor)
        binding.viewStateDot.setBackgroundResource(
            when {
                confirmed -> R.drawable.bg_car_dot_blue
                error.isNotEmpty() -> R.drawable.bg_car_dot_danger
                else -> R.drawable.bg_car_dot_amber
            }
        )

        // ---------- 雷达 / 全页蓝态切换 ----------
        if (lastUiBlue != confirmed) {
            lastUiBlue = confirmed
            binding.root.setBackgroundResource(if (confirmed) R.drawable.bg_car_page_blue else R.drawable.bg_car_page)
            binding.heroCard.setBackgroundResource(if (confirmed) R.drawable.bg_car_hero_blue else R.drawable.bg_car_hero)
            binding.radarFrame.setBackgroundResource(if (confirmed) R.drawable.bg_car_radar_panel_blue else R.drawable.bg_car_radar_panel)
            binding.carRadar.setAccentColor(if (confirmed) blue else amber)
            binding.carRadar.setConfirmed(confirmed)
        }
        // 减少动效：雷达静止，但倒计时/进度数字照常逐帧更新
        binding.carRadar.setAnimating(isResumed && !reduceMotion)
        binding.tvRadarSector.setTextColor(if (confirmed) blueStrong else amberSoft)

        // ---------- Hero：等待 / 窗口已到 / 已确认 ----------
        val heroLabelRes = when {
            confirmed -> R.string.car_hero_label_confirmed
            eval.phase == WaitPhase.WINDOW_OPEN -> R.string.car_hero_label_window
            else -> R.string.car_hero_label_waiting
        }
        setTextIfChanged(binding.tvHeroLabel, getString(heroLabelRes))
        binding.tvHeroLabel.setTextColor(if (confirmed) blueStrong else amberSoft)
        setTextIfChanged(binding.tvHeroCode, getString(if (confirmed) R.string.car_hero_code_confirmed else R.string.car_hero_code_wait))
        val subText = when {
            confirmed -> getString(R.string.car_hero_sub_confirmed)
            eval.phase == WaitPhase.WINDOW_OPEN -> getString(
                if (batch.isEstimated) R.string.car_hero_sub_window_est else R.string.car_hero_sub_window_fixed,
                batch.dateLabel,
                batch.number,
            )
            else -> getString(
                if (batch.isEstimated) R.string.car_hero_sub_waiting_est else R.string.car_hero_sub_waiting_fixed,
                batch.dateLabel,
                batch.number,
            )
        }
        setTextIfChanged(binding.tvHeroSub, subText)
        binding.groupCountdown.isVisible = !confirmed
        binding.groupConfirmed.isVisible = confirmed
        if (confirmed) {
            val version = confirmedRecord?.version?.trim().orEmpty().ifEmpty { getString(R.string.car_new_version_fallback) }
            setTextIfChanged(binding.tvConfirmedVersion, version)
            val pushRaw = confirmedRecord?.pushTimeRaw?.trim().orEmpty()
            setTextIfChanged(
                binding.tvConfirmedPushTime,
                if (pushRaw.isEmpty()) getString(R.string.car_confirmed_push_time_unknown)
                else getString(R.string.car_confirmed_push_time, pushRaw),
            )
            val content = confirmedRecord?.content?.trim().orEmpty().ifEmpty { getString(R.string.car_confirmed_content_empty) }
            setTextIfChanged(binding.tvConfirmedContent, content)
            setTextIfChanged(
                binding.tvConfirmedTitle,
                colorize(getString(R.string.car_confirmed_title), "推了！！！", blueStrong),
            )
        }

        // ---------- 进度静态色（数值在 renderFrame 逐帧更新） ----------
        binding.progressBar.setAccentColor(if (confirmed) blue else amber)
        binding.tvProgressPercent.setTextColor(if (confirmed) blueStrong else amberStrong)

        // ---------- 结果区：错误 / 旧版本 / 日期不明 / 无记录·加载 / 无更新 / 确认 ----------
        // 粘性确认后错误只在蓝色确认块里以一行小字保留，不出现红色错误块
        val showError = error.isNotEmpty() && !loading && !confirmed
        binding.boxError.isVisible = showError
        if (error.isNotEmpty()) {
            setTextIfChanged(binding.tvErrorMsg, getString(R.string.car_error_msg, error))
            setTextIfChanged(
                binding.tvErrorHint,
                getString(
                    if (store.autoRefresh || serviceExpected) R.string.car_error_retry_auto
                    else R.string.car_error_retry_manual
                ),
            )
        }

        // 旧版本提示常驻可见（loading 时也保留，不抢倒计时主视觉）
        binding.boxOld.isVisible = old
        if (old && record != null) {
            val oldVersion = record.version.trim().ifEmpty { getString(R.string.car_old_version_fallback) }
            setTextIfChanged(binding.tvOldTitle, getString(R.string.car_old_title, oldVersion))
            setTextIfChanged(
                binding.tvOldBody,
                getString(R.string.car_old_body, displayPushDate(record.pushTimeRaw), batch.dateLabel),
            )
        }
        binding.boxUnverifiable.isVisible = unverifiable

        binding.boxNoUpdate.isVisible = noUpdate
        if (noUpdate && record != null) {
            val title = record.title.trim()
            val content = record.content.trim()
            val body = when {
                title.isNotEmpty() && content.isNotEmpty() -> getString(R.string.car_no_update_body_both, title, content)
                title.isNotEmpty() -> getString(R.string.car_no_update_body_title, title)
                content.isNotEmpty() -> getString(R.string.car_no_update_body_content, content)
                else -> getString(R.string.car_no_update_fallback)
            }
            setTextIfChanged(binding.tvNoUpdateBody, body)
        }

        // 无记录（初始/刚绑定）→ 中性提示；正在查询时覆盖为 loading 文案；有错误时由错误块接管
        val showNoRecord = !confirmed && record == null && (loading || error.isEmpty())
        binding.boxNoRecord.isVisible = showNoRecord
        if (showNoRecord) {
            setTextIfChanged(
                binding.tvNoRecordTitle,
                getString(if (loading) R.string.car_loading_title else R.string.car_no_record_title),
            )
            setTextIfChanged(
                binding.tvNoRecordBody,
                getString(if (loading) R.string.car_loading_body else R.string.car_no_record_body),
            )
        }

        binding.boxConfirmed.isVisible = confirmed
        if (confirmed) {
            binding.tvConfirmedError.isVisible = error.isNotEmpty() && !loading
            if (error.isNotEmpty() && !loading) {
                setTextIfChanged(binding.tvConfirmedError, getString(R.string.car_confirmed_error, error))
            }
        }

        // ---------- 刷新按钮 / 查询计数 / 自动查询状态 ----------
        applyLoadingUi(loading, confirmed)
        setTextIfChanged(binding.tvQueryCount, getString(R.string.car_query_count, snap.queryCount, snap.queryCount))
        updateModeTexts(now)
    }

    private fun applyLoadingUi(loading: Boolean, confirmed: Boolean) {
        val onColor = color(if (confirmed) R.color.blue_ink else R.color.amber_ink)
        binding.btnRefresh.setBackgroundResource(if (confirmed) R.drawable.bg_car_refresh_blue else R.drawable.bg_car_refresh_amber)
        binding.btnRefresh.isEnabled = !loading
        binding.btnRefresh.isClickable = !loading
        binding.btnRefresh.alpha = if (loading) 0.74f else 1f
        binding.pbRefresh.isVisible = loading
        binding.ivRefreshIcon.isVisible = !loading
        binding.ivRefreshIcon.imageTintList = ColorStateList.valueOf(onColor)
        binding.pbRefresh.indeterminateTintList = ColorStateList.valueOf(onColor)
        binding.tvRefreshLabel.setTextColor(onColor)
        setTextIfChanged(binding.tvRefreshLabel, getString(if (loading) R.string.car_refreshing else R.string.car_refresh))
        binding.btnRefresh.contentDescription =
            getString(if (loading) R.string.car_refresh_cd_loading else R.string.car_refresh_cd)
    }

    // ============================================================ 小工具（仅展示格式化）

    /** 接入共享 RollingNumberView：高层单位翻页（天 520 / 时 460 / 分 420 / 秒 380ms），毫秒 0 即精确 snap。 */
    private fun configureRollingNumbers() {
        binding.tvDays.setRollDuration(ROLL_DAYS_MS)
        binding.tvHours.setRollDuration(ROLL_HOURS_MS)
        binding.tvMinutes.setRollDuration(ROLL_MINUTES_MS)
        binding.tvSeconds.setRollDuration(ROLL_SECONDS_MS)
        binding.tvMs.setRollDuration(0L)
        lastRollEnabled = null
        applyRollAnimationSetting()
    }

    /**
     * reduceMotion 或系统动画缩放关闭 → 全部关闭翻页（widget 自身也检测系统缩放，双保险）。
     * 毫秒始终 snap，不参与翻页。
     */
    private fun applyRollAnimationSetting() {
        if (!::binding.isInitialized) return
        val enabled = !store.reduceMotion && ValueAnimator.areAnimatorsEnabled()
        if (lastRollEnabled == enabled) return
        lastRollEnabled = enabled
        binding.tvDays.setAnimationsEnabled(enabled)
        binding.tvHours.setAnimationsEnabled(enabled)
        binding.tvMinutes.setAnimationsEnabled(enabled)
        binding.tvSeconds.setAnimationsEnabled(enabled)
        binding.tvMs.setAnimationsEnabled(false)
    }

    private fun two(value: Long): String = String.format(Locale.US, "%02d", value)

    /**
     * 仅当显示值真正变化时才 setValue（RollingNumberView 的 text 会同步更新），
     * 避免在翻页进行中重复 setValue 打断动画或造成卡顿。毫秒传 animate=false。
     */
    private fun setRollingValue(view: RollingNumberView, text: String, animate: Boolean = true) {
        if (view.text?.toString() == text) return
        view.setValue(text, animate)
    }

    private fun setTextIfChanged(tv: TextView, text: CharSequence) {
        if (text is Spanned) {
            tv.text = text
        } else if (tv.text?.toString() != text.toString()) {
            tv.text = text
        }
    }

    private fun colorize(text: String, part: String, color: Int): CharSequence {
        val index = text.indexOf(part)
        if (index < 0) return text
        val ss = SpannableString(text)
        ss.setSpan(ForegroundColorSpan(color), index, index + part.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return ss
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    /** 旧版本提示里的推送日期：只做展示归一化（2026-10-19 / 2026.10.19 / 2026年10月19日 → 2026-10-19），判定仍由 core 负责。 */
    private fun displayPushDate(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return getString(R.string.car_old_push_time_unknown)
        return try {
            val match = Regex("""(\d{4})\D+(\d{1,2})\D+(\d{1,2})""").find(text)
            if (match != null) {
                val y = match.groupValues[1]
                val m = match.groupValues[2].padStart(2, '0')
                val d = match.groupValues[3].padStart(2, '0')
                "$y-$m-$d"
            } else {
                text.take(24)
            }
        } catch (_: Throwable) {
            text.take(24)
        }
    }

    private companion object {
        const val TAG = "CarDashboard"

        /** 调用 sync 后等待 Service onCreate 的宽限；超时未起来则回落 Activity 本地轮询。 */
        const val SERVICE_START_WAIT_MS = 1800L

        /** 进入本地模式时：距上次查询超过 10s（或无记录）立即查一次。 */
        const val ENTER_FETCH_STALE_MS = 10_000L

        /** 两次自动祝贺之间的最小间隔，避免极端时序重复拉起。 */
        const val CELEBRATE_DEBOUNCE_MS = 1200L

        /** RollingNumberView 翻页时长：天/时/分/秒逐级递减；毫秒恒为 0（snap）。 */
        const val ROLL_DAYS_MS = 520L
        const val ROLL_HOURS_MS = 460L
        const val ROLL_MINUTES_MS = 420L
        const val ROLL_SECONDS_MS = 380L
    }
}
