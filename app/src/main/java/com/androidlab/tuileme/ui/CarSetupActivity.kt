package com.androidlab.tuileme.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.MainActivity
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.AppStore
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.databinding.ActivityCarSetupBinding
import com.androidlab.tuileme.service.MonitorController
import com.androidlab.tuileme.util.PermissionUtil

/**
 * 车机绑车后的可选引导：把倒计时挂到屏幕上（悬浮窗）/ 开机自启动。
 *
 * - 两项都不强制；完成、跳过、系统返回都进入 CarDashboardActivity（清任务栈，避免回到已 finish 的 Onboarding）。
 * - 悬浮窗需要 SYSTEM_ALERT_WINDOW：点开关未授权时跳系统授权页，返回后在 onResume 对账；
 *   授权成功 → store.overlayEnabled=true + sync；拒绝/收回 → 保持关闭并给 inline 提示。
 * - 开机自启动没有统一运行时权限；存 autoStartEnabled + sync，并尝试请求可选的通知权限（拒绝不阻塞）。
 * - Settings 后续可改；任何改动都调用 MonitorController.sync。
 */
class CarSetupActivity : BaseActivity() {

    private lateinit var binding: ActivityCarSetupBinding
    private lateinit var repo: OtaRepository
    private lateinit var store: AppStore

    /** 用户点了悬浮窗开关但尚未授权，等待系统授权页返回。 */
    private var pendingOverlayEnable = false
    /** 一次性提示覆盖（授权被拒/被收回/刚开启等）；0 表示走默认提示。 */
    private var overrideOverlayHint = 0
    private var syncingSwitches = false

    private val overlaySettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // 系统授权页可能不返回 result；统一在 onResume 对账。
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // 通知权限是可选加分项，拒绝不阻塞任何操作。
            if (::binding.isInitialized) refreshUi()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = OtaRepository.get(applicationContext)
        store = repo.store
        if (!store.hasAcceptedAgreement() || store.getProfile() == null) {
            routeToMain()
            return
        }
        binding = ActivityCarSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)
        applyTitleAccent()
        setupListeners()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // 与「先不用」一致：直接进入主控台，避免回到已结束的 Onboarding 造成退出。
                    goToDashboard()
                }
            }
        )
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        if (!store.hasAcceptedAgreement() || store.getProfile() == null) {
            routeToMain()
            return
        }
        val canOverlay = PermissionUtil.canDrawOverlays(this)

        // 进入/返回时若发现悬浮窗开关开着但权限已被收回 → 自动回落为关闭并提示
        if (store.overlayEnabled && !canOverlay) {
            store.overlayEnabled = false
            overrideOverlayHint = R.string.car_setup_overlay_hint_revoked
        }

        // 从系统悬浮窗授权页返回：授权成功才开启；拒绝则保持 off 并提示
        if (pendingOverlayEnable) {
            pendingOverlayEnable = false
            if (canOverlay) {
                store.overlayEnabled = true
                overrideOverlayHint = R.string.car_setup_overlay_hint_on
                maybeRequestNotificationPermission()
            } else {
                overrideOverlayHint = R.string.car_setup_overlay_hint_denied
            }
        }

        refreshUi()
        MonitorController.sync(this)
    }

    private fun applyTitleAccent() {
        val title = getString(R.string.car_setup_title)
        val start = title.indexOf("倒计时")
        if (start >= 0) {
            val ss = SpannableString(title)
            ss.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(this, R.color.amber_strong)),
                start,
                start + 3,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            binding.tvSetupTitle.text = ss
        }
    }

    private fun setupListeners() {
        binding.switchOverlay.setOnCheckedChangeListener { _, checked ->
            if (!syncingSwitches) onOverlaySwitchChanged(checked)
        }
        binding.switchAutoStart.setOnCheckedChangeListener { _, checked ->
            if (!syncingSwitches) onAutoStartSwitchChanged(checked)
        }
        binding.tvAppDetails.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            PermissionUtil.openAutoStartSettings(this)
        }
        binding.btnSetupSkip.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            goToDashboard()
        }
        binding.btnSetupComplete.setOnClickListener { view ->
            val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
            view.performHapticFeedback(constant)
            goToDashboard()
        }
    }

    private fun onOverlaySwitchChanged(checked: Boolean) {
        binding.switchOverlay.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        overrideOverlayHint = 0
        if (checked) {
            if (PermissionUtil.canDrawOverlays(this)) {
                store.overlayEnabled = true
                pendingOverlayEnable = false
                refreshUi()
                MonitorController.sync(this)
                maybeRequestNotificationPermission()
            } else {
                // 先回退开关的可视状态；去系统页授权，返回后 onResume 再决定是否开启。
                pendingOverlayEnable = true
                syncingSwitches = true
                binding.switchOverlay.isChecked = false
                syncingSwitches = false
                overrideOverlayHint = R.string.car_setup_overlay_hint_pending
                refreshUi()
                launchOverlaySettings()
            }
        } else {
            pendingOverlayEnable = false
            store.overlayEnabled = false
            refreshUi()
            MonitorController.sync(this)
        }
    }

    private fun onAutoStartSwitchChanged(checked: Boolean) {
        binding.switchAutoStart.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        store.autoStartEnabled = checked
        if (checked) maybeRequestNotificationPermission()
        refreshUi()
        MonitorController.sync(this)
    }

    private fun launchOverlaySettings() {
        try {
            val intent = PermissionUtil.overlaySettingsIntent(this)
            // 去掉 NEW_TASK，让系统页作为本 Activity 的结果页返回；onResume 仍会兜底对账。
            intent.flags = intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
            overlaySettingsLauncher.launch(intent)
        } catch (t: Throwable) {
            pendingOverlayEnable = false
            overrideOverlayHint = R.string.car_setup_overlay_hint_no_dialog
            refreshUi()
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (PermissionUtil.canPostNotifications(this)) return
        try {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Throwable) {
            // 部分车机没有通知权限弹窗；忽略即可，不阻塞。
        }
    }

    private fun refreshUi() {
        if (!::binding.isInitialized) return
        val canOverlay = PermissionUtil.canDrawOverlays(this)
        val overlayOn = store.overlayEnabled && canOverlay

        syncingSwitches = true
        binding.switchOverlay.isChecked = overlayOn
        binding.switchAutoStart.isChecked = store.autoStartEnabled
        syncingSwitches = false

        val overlayHintRes = when {
            overrideOverlayHint != 0 -> overrideOverlayHint
            overlayOn -> R.string.car_setup_overlay_hint_on
            canOverlay -> R.string.car_setup_overlay_hint_granted
            else -> R.string.car_setup_overlay_hint_off
        }
        binding.tvOverlayHint.text = getString(overlayHintRes)
        binding.tvOverlayHint.setTextColor(
            ContextCompat.getColor(
                this,
                if (overlayOn || overrideOverlayHint != 0) R.color.amber_soft else R.color.text_muted,
            )
        )

        val autoHintRes = when {
            store.autoStartEnabled && !store.autoRefresh -> R.string.car_setup_autostart_note
            store.autoStartEnabled -> R.string.car_setup_autostart_hint_on
            else -> R.string.car_setup_autostart_hint_off
        }
        binding.tvAutoStartHint.text = getString(autoHintRes)
        binding.tvAutoStartHint.setTextColor(
            ContextCompat.getColor(
                this,
                if (store.autoStartEnabled) R.color.amber_soft else R.color.text_muted,
            )
        )

        binding.tvSetupNotifHint.visibility =
            if (!PermissionUtil.canPostNotifications(this)) View.VISIBLE else View.GONE
    }

    private fun goToDashboard() {
        if (!::binding.isInitialized) {
            routeToMain()
            return
        }
        try {
            // 「完成」与「先不用 / 返回」都视为已看过引导；不强制开启任何权限。
            store.carSetupSeen = true
            MonitorController.sync(this)
            startActivity(
                Intent(this, CarDashboardActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            )
            finish()
        } catch (t: Throwable) {
            routeToMain()
        }
    }

    private fun routeToMain() {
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
}
