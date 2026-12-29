package com.androidlab.tuileme.ui

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.Batch
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.UpdateCheckResult
import com.androidlab.tuileme.data.UpdateChecker
import com.androidlab.tuileme.data.VehicleCatalog
import com.androidlab.tuileme.data.VinValidator
import com.androidlab.tuileme.databinding.ActivitySettingsBinding
import com.androidlab.tuileme.service.MonitorController
import com.androidlab.tuileme.util.PermissionUtil
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 设置页（手机竖屏 / 车机横屏共用）。
 *
 * - 所有设置即时写入 AppStore 并调用 MonitorController.sync(this)。
 * - 车机专属区只在 BuildConfig.IS_CAR 时显示；悬浮窗未授权时绝不把开关持久化为开启，
 *   而是跳系统授权页，返回后在 onResume 按真实授权状态落库（拒绝则保持关闭 + Toast）。
 * - QA 区只在 BuildConfig.DEBUG 时渲染；release 下 GONE。
 * - onResume 会把控件与 store 对齐并用 suppressCallbacks 防止监听器回环触发 sync。
 */
class SettingsActivity : BaseActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var repo: OtaRepository
    private val store get() = repo.store

    /** 程序化设置控件时置 true，避免监听器把「同步 UI」误当成用户操作。 */
    private var suppressCallbacks = false

    /** 用户点了悬浮窗开关但尚未授权：等系统授权页返回后按真实权限决定是否开启。 */
    private var pendingOverlayEnable = false

    private var showFullVin = false
    private var lastRenderedVin: String? = null
    private var statusRefreshJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDialogShown = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissions()
        if (!granted) {
            Toast.makeText(
                this,
                R.string.settings_notification_denied_toast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)

        repo = OtaRepository.get(applicationContext)
        pendingOverlayEnable = savedInstanceState?.getBoolean(KEY_PENDING_OVERLAY, false) ?: false
        showFullVin = savedInstanceState?.getBoolean(KEY_SHOW_FULL_VIN, false) ?: false

        // 车机专属区：手机 flavor 下即使 XML 被误改也强制隐藏。
        binding.settingsCarSection.visibility = if (BuildConfig.IS_CAR) View.VISIBLE else View.GONE
        // QA 区只在 debug 构建渲染；release 不展示。
        binding.settingsQaCard.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE

        setupListeners()
        renderVersion()
        checkForUpdates(manual = false)
    }

    override fun onResume() {
        super.onResume()
        if (!::repo.isInitialized) return

        if (BuildConfig.IS_CAR) {
            if (pendingOverlayEnable) {
                // 从系统悬浮窗授权页回来：只有真的拿到权限才允许 store.overlayEnabled=true。
                resolvePendingOverlayPermission()
            } else if (store.overlayEnabled && !PermissionUtil.canDrawOverlays(this)) {
                // 权限在系统设置里被撤销：避免「假开启」，自动关掉并同步 service。
                store.overlayEnabled = false
                MonitorController.sync(this)
                Toast.makeText(this, R.string.settings_overlay_revoked_toast, Toast.LENGTH_SHORT).show()
            }
        }

        refreshAll()
        refreshServiceStatusSoon()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PENDING_OVERLAY, pendingOverlayEnable)
        outState.putBoolean(KEY_SHOW_FULL_VIN, showFullVin)
    }

    override fun onDestroy() {
        statusRefreshJob?.cancel()
        super.onDestroy()
    }

    // ==================== 事件绑定 ====================

    private fun setupListeners() {
        binding.settingsBack.setOnClickListener { finish() }

        binding.settingsEditVehicle.setOnClickListener {
            startActivity(
                Intent(this, OnboardingActivity::class.java)
                    .putExtra(OnboardingActivity.EXTRA_EDIT, true)
            )
        }

        binding.settingsUnbindVehicle.setOnClickListener { showUnbindDialog() }

        binding.settingsEmptyBind.setOnClickListener {
            startActivity(
                Intent(this, OnboardingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish()
        }

        binding.settingsVinToggle.setOnClickListener {
            showFullVin = !showFullVin
            renderVehicle()
        }

        binding.settingsSwitchAutoRefresh.setOnCheckedChangeListener { _, checked ->
            if (suppressCallbacks) return@setOnCheckedChangeListener
            if (store.autoRefresh == checked) return@setOnCheckedChangeListener
            store.autoRefresh = checked
            MonitorController.sync(this)
            refreshStatus()
            refreshServiceStatusSoon()
            if (checked) {
                // 开启后顺手问一次，不用等下一个周期；fetchLatest 内部切 IO，不阻塞 UI。
                lifecycleScope.launch {
                    runCatching { repo.fetchLatest() }
                }
            }
        }

        binding.settingsIntervalGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressCallbacks) return@addOnButtonCheckedListener
            val seconds = when (checkedId) {
                R.id.settingsInterval30 -> 30
                R.id.settingsInterval180 -> 180
                R.id.settingsInterval300 -> 300
                else -> 60
            }
            if (store.refreshIntervalSeconds != seconds) {
                store.refreshIntervalSeconds = seconds
                MonitorController.sync(this)
                refreshStatus()
                refreshServiceStatusSoon()
            }
            styleIntervalButtons()
        }

        binding.settingsSwitchReduceMotion.setOnCheckedChangeListener { _, checked ->
            if (suppressCallbacks) return@setOnCheckedChangeListener
            if (store.reduceMotion != checked) store.reduceMotion = checked
        }

        binding.settingsSwitchOverlay.setOnCheckedChangeListener { _, checked ->
            if (suppressCallbacks || !BuildConfig.IS_CAR) return@setOnCheckedChangeListener
            if (checked) requestEnableOverlay() else disableOverlay()
        }

        binding.settingsSwitchAutoStart.setOnCheckedChangeListener { _, checked ->
            if (suppressCallbacks || !BuildConfig.IS_CAR) return@setOnCheckedChangeListener
            if (store.autoStartEnabled == checked) return@setOnCheckedChangeListener
            store.autoStartEnabled = checked
            MonitorController.sync(this)
            if (checked) {
                maybeRequestNotificationPermission()
                Toast.makeText(this, R.string.settings_autostart_toast, Toast.LENGTH_SHORT).show()
            }
            refreshStatus()
            refreshServiceStatusSoon()
        }

        binding.settingsAutoStartSettingsRow.setOnClickListener {
            PermissionUtil.openAutoStartSettings(this)
        }

        binding.settingsAgreementRow.setOnClickListener {
            startActivity(
                Intent(this, AgreementActivity::class.java)
                    .putExtra(AgreementActivity.EXTRA_REVIEW_ONLY, true)
            )
        }
        binding.settingsUpdateRow.setOnClickListener { checkForUpdates(manual = true) }

        binding.settingsQrCard.setOnClickListener { openDonation() }
        binding.settingsDonationButton.setOnClickListener { openDonation() }
        binding.settingsQaSimulate.setOnClickListener { simulateNewOta() }
        binding.settingsQaReset.setOnClickListener { resetOtaState() }
    }

    private fun openDonation() {
        startActivity(Intent(this, DonationActivity::class.java))
    }

    // ==================== 我的座驾 ====================

    private fun renderVehicle() {
        val profile = store.getProfile()
        val model = profile?.let { VehicleCatalog.byId(it.modelId) }
        if (profile == null || model == null) {
            binding.settingsVehicleBound.visibility = View.GONE
            binding.settingsVehicleEmpty.visibility = View.VISIBLE
            lastRenderedVin = null
            return
        }
        binding.settingsVehicleBound.visibility = View.VISIBLE
        binding.settingsVehicleEmpty.visibility = View.GONE

        // 编辑车辆换了 VIN：回到默认脱敏态，避免新 VIN 一上来就裸露。
        val previousVin = lastRenderedVin
        if (previousVin != null && previousVin != profile.vin) showFullVin = false
        lastRenderedVin = profile.vin

        binding.settingsVehicleName.text = model.fullName
        binding.settingsVehicleBatch.text = getString(
            R.string.settings_vehicle_batch_format,
            model.batch.title,
            model.batch.planText
        )
        val planned = formatPlanTime(model.batch)
        binding.settingsVehiclePlan.text = if (model.batch.isEstimated) {
            getString(R.string.settings_vehicle_plan_estimated_format, planned)
        } else {
            getString(R.string.settings_vehicle_plan_format, planned)
        }

        binding.settingsVinValue.text = if (showFullVin) profile.vin else VinValidator.mask(profile.vin)
        binding.settingsVinLabel.text = getString(
            if (showFullVin) R.string.settings_vin_label_full else R.string.settings_vin_label_masked
        )
        binding.settingsVinToggle.text = getString(
            if (showFullVin) R.string.settings_vin_hide else R.string.settings_vin_show
        )

        if (profile.boundAtMillis > 0L) {
            val date = Instant.ofEpochMilli(profile.boundAtMillis)
                .atZone(SHANGHAI)
                .format(DATE_FORMAT)
            binding.settingsVehicleBoundAt.text =
                getString(R.string.settings_vehicle_bound_at_format, date)
            binding.settingsVehicleBoundAt.visibility = View.VISIBLE
        } else {
            binding.settingsVehicleBoundAt.visibility = View.GONE
        }
    }

    private fun formatPlanTime(batch: Batch): String =
        Instant.ofEpochMilli(batch.planAtMillis).atZone(SHANGHAI).format(PLAN_FORMAT)

    private fun showUnbindDialog() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_unbind_title)
            .setMessage(R.string.settings_unbind_message)
            .setNegativeButton(R.string.common_cancel, null)
            .setPositiveButton(R.string.settings_unbind_confirm) { _, _ -> performUnbind() }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.danger))
        }
        dialog.show()
    }

    private fun performUnbind() {
        pendingOverlayEnable = false
        // 契约：清 profile / OTA 缓存 / 确认态 / overlayEnabled / autoStartEnabled，协议保留。
        repo.unbindVehicle()
        runCatching { MonitorController.sync(this) }
        Toast.makeText(this, R.string.settings_unbind_done, Toast.LENGTH_SHORT).show()

        // 清空任务栈再进绑车引导，避免返回键回到「无车辆」的旧 Dashboard。
        val intent = Intent(this, OnboardingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(intent)
        finish()
    }

    // ==================== 控件状态同步 ====================

    private fun refreshAll() {
        renderVehicle()
        renderControls()
        refreshStatus()
        refreshPermissions()
    }

    private fun renderControls() {
        suppressCallbacks = true
        try {
            binding.settingsSwitchAutoRefresh.isChecked = store.autoRefresh
            binding.settingsSwitchReduceMotion.isChecked = store.reduceMotion
            if (BuildConfig.IS_CAR) {
                binding.settingsSwitchOverlay.isChecked = store.overlayEnabled
                binding.settingsSwitchAutoStart.isChecked = store.autoStartEnabled
            }
            val selectedId = when (store.refreshIntervalSeconds) {
                30 -> R.id.settingsInterval30
                180 -> R.id.settingsInterval180
                300 -> R.id.settingsInterval300
                else -> R.id.settingsInterval60
            }
            if (binding.settingsIntervalGroup.checkedButtonId != selectedId) {
                binding.settingsIntervalGroup.check(selectedId)
            }
        } finally {
            suppressCallbacks = false
        }
        styleIntervalButtons()
    }

    /** 选中的周期用琥珀底 + 深色字，未选中用抬高的深色底 + 次要文字。 */
    private fun styleIntervalButtons() {
        val selectedId = binding.settingsIntervalGroup.checkedButtonId
        val amber = ContextCompat.getColor(this, R.color.amber)
        val amberInk = ContextCompat.getColor(this, R.color.amber_ink)
        val idleBg = ContextCompat.getColor(this, R.color.surface_elevated)
        val idleText = ContextCompat.getColor(this, R.color.text_secondary)
        val buttons = listOf(
            binding.settingsInterval30,
            binding.settingsInterval60,
            binding.settingsInterval180,
            binding.settingsInterval300
        )
        buttons.forEach { button ->
            val selected = button.id == selectedId
            button.backgroundTintList = ColorStateList.valueOf(if (selected) amber else idleBg)
            button.setTextColor(if (selected) amberInk else idleText)
            button.isSelected = selected
        }
    }

    private fun refreshStatus() {
        val running = runCatching { MonitorController.isServiceRunning(this) }.getOrDefault(false)
        val auto = store.autoRefresh
        val interval = intervalLabel(store.refreshIntervalSeconds)
        val active: Boolean

        if (BuildConfig.IS_CAR) {
            active = running
            binding.settingsAutoStatus.text = when {
                running && auto ->
                    getString(R.string.settings_auto_status_running_format, interval)
                running -> getString(R.string.settings_auto_status_overlay_only)
                auto -> getString(R.string.settings_auto_status_not_running)
                else -> getString(R.string.settings_auto_status_off)
            }
            binding.settingsServiceStatus.text = when {
                running && auto ->
                    getString(R.string.settings_service_running_format, interval)
                running -> getString(R.string.settings_service_overlay_only)
                else -> getString(R.string.settings_service_not_running)
            }
            tintDot(binding.settingsServiceDot, if (running) R.color.amber else R.color.text_muted)
        } else {
            // 手机版没有后台 service：状态反映「App 打开时自动查询」的开关与周期。
            active = auto
            binding.settingsAutoStatus.text = if (auto) {
                getString(R.string.settings_auto_status_phone_on_format, interval)
            } else {
                getString(R.string.settings_auto_status_off)
            }
        }
        tintDot(binding.settingsAutoDot, if (active) R.color.amber else R.color.text_muted)
    }

    private fun tintDot(view: View, colorRes: Int) {
        view.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun intervalLabel(seconds: Int): String = when (seconds) {
        30 -> getString(R.string.settings_interval_30)
        180 -> getString(R.string.settings_interval_180)
        300 -> getString(R.string.settings_interval_300)
        else -> getString(R.string.settings_interval_60)
    }

    private fun refreshPermissions() {
        if (!BuildConfig.IS_CAR) return
        val overlay = PermissionUtil.canDrawOverlays(this)
        binding.settingsOverlayPermission.text = getString(
            if (overlay) R.string.settings_overlay_permission_granted
            else R.string.settings_overlay_permission_denied
        )
        binding.settingsOverlayPermission.setTextColor(
            ContextCompat.getColor(this, if (overlay) R.color.success else R.color.text_muted)
        )

        val notify = PermissionUtil.canPostNotifications(this)
        binding.settingsNotificationState.text = getString(
            if (notify) R.string.settings_notification_granted
            else R.string.settings_notification_denied
        )
        binding.settingsNotificationState.setTextColor(
            ContextCompat.getColor(this, if (notify) R.color.success else R.color.text_muted)
        )
    }

    /** MonitorController 的启停是异步的：稍等片刻多读几次真实 service 状态，避免显示滞后。 */
    private fun refreshServiceStatusSoon() {
        statusRefreshJob?.cancel()
        statusRefreshJob = lifecycleScope.launch {
            repeat(8) {
                delay(300)
                if (!isFinishing && !isDestroyed) refreshStatus()
            }
        }
    }

    // ==================== 车机专属：悬浮窗 / 自启动 ====================

    private fun requestEnableOverlay() {
        if (PermissionUtil.canDrawOverlays(this)) {
            store.overlayEnabled = true
            MonitorController.sync(this)
            maybeRequestNotificationPermission()
            refreshAll()
            refreshServiceStatusSoon()
            return
        }

        // 未授权：先把开关弹回关态（不落库），再跳系统悬浮窗授权页；结果在 onResume 处理。
        pendingOverlayEnable = true
        suppressCallbacks = true
        try {
            binding.settingsSwitchOverlay.isChecked = false
        } finally {
            suppressCallbacks = false
        }
        refreshPermissions()
        try {
            startActivity(PermissionUtil.overlaySettingsIntent(this))
        } catch (t: Throwable) {
            pendingOverlayEnable = false
            Toast.makeText(
                this,
                R.string.settings_overlay_settings_unavailable,
                Toast.LENGTH_SHORT
            ).show()
            PermissionUtil.openOverlaySettings(this)
        }
    }

    private fun resolvePendingOverlayPermission() {
        if (!pendingOverlayEnable) return
        pendingOverlayEnable = false
        if (PermissionUtil.canDrawOverlays(this)) {
            store.overlayEnabled = true
            MonitorController.sync(this)
            maybeRequestNotificationPermission()
            refreshAll()
            refreshServiceStatusSoon()
        } else {
            if (store.overlayEnabled) store.overlayEnabled = false
            MonitorController.sync(this)
            refreshAll()
            refreshServiceStatusSoon()
            Toast.makeText(
                this,
                R.string.settings_overlay_permission_denied_toast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun disableOverlay() {
        pendingOverlayEnable = false
        store.overlayEnabled = false
        MonitorController.sync(this)
        refreshAll()
        refreshServiceStatusSoon()
    }

    private fun maybeRequestNotificationPermission() {
        if (!BuildConfig.IS_CAR) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionUtil.canPostNotifications(this)
        ) {
            runCatching {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }.onFailure { refreshPermissions() }
        }
    }

    // ==================== 关于 / QA ====================

    private fun renderVersion() {
        binding.settingsVersion.text =
            getString(R.string.settings_version_format, displayVersion())
        binding.tvUpdateStatus.text = getString(R.string.settings_update_idle, displayVersion())
    }

    /** 去掉 debug 构建的 "-debug" 后缀，避免截图露出 debug。 */
    private fun displayVersion(): String =
        BuildConfig.VERSION_NAME.substringBefore("-").ifBlank { "1.2.0" }

    // ==================== 应用更新（GitHub Releases） ====================

    /**
     * 打开设置时静默检查；发现对应 flavor 的新版本就弹窗提示。
     * 手动点击会重复检查；网络失败不打扰，只更新状态文案。
     */
    private fun checkForUpdates(manual: Boolean) {
        if (updateCheckJob?.isActive == true) return
        binding.settingsUpdateRow.isEnabled = false
        binding.tvUpdateAction.text = getString(R.string.settings_update_action_checking)
        binding.tvUpdateStatus.text = getString(R.string.settings_update_checking)
        updateCheckJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                UpdateChecker.check(BuildConfig.VERSION_NAME, BuildConfig.IS_CAR)
            }
            if (isFinishing || isDestroyed) return@launch
            binding.settingsUpdateRow.isEnabled = true
            binding.tvUpdateAction.text = getString(R.string.settings_update_action)
            when (result) {
                is UpdateCheckResult.Newer -> {
                    binding.tvUpdateStatus.text =
                        getString(R.string.settings_update_newer, result.release.versionName)
                    if (manual || !updateDialogShown) {
                        updateDialogShown = true
                        showUpdateDialog(result.currentVersion, result.release)
                    }
                }

                is UpdateCheckResult.UpToDate -> {
                    binding.tvUpdateStatus.text =
                        getString(R.string.settings_update_latest, result.latestVersion)
                    if (manual) {
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.settings_update_latest_toast, result.latestVersion),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }

                is UpdateCheckResult.Failure -> {
                    binding.tvUpdateStatus.text = getString(R.string.settings_update_error)
                    if (manual) {
                        Toast.makeText(
                            this@SettingsActivity,
                            R.string.settings_update_failed_toast,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(currentVersion: String, release: com.androidlab.tuileme.data.AppRelease) {
        val notes = release.releaseNotes.take(700)
            .ifBlank { getString(R.string.settings_update_notes_empty) }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.settings_update_dialog_title, release.versionName))
            .setMessage(
                getString(
                    R.string.settings_update_dialog_message,
                    currentVersion,
                    release.versionName,
                    notes,
                )
            )
            .setPositiveButton(R.string.settings_update_download) { _, _ ->
                openReleaseInBrowser(release)
            }
            .setNegativeButton(R.string.settings_update_later, null)
            .show()
    }

    private fun openReleaseInBrowser(release: com.androidlab.tuileme.data.AppRelease) {
        val url = release.downloadUrl.ifBlank { release.htmlUrl }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(
                this,
                getString(R.string.settings_update_no_browser, url),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun simulateNewOta() {
        if (!BuildConfig.DEBUG) return
        val simulated = runCatching { repo.debugSimulateConfirmed() }.isSuccess
        // 车机 service 监听 OtaStateBus；这里再 sync 一次确保悬浮窗/通知尽快跟随。
        runCatching { MonitorController.sync(this) }
        val confirmed = simulated && runCatching { repo.snapshot().confirmedRecord != null }
            .getOrDefault(false)
        if (!confirmed) {
            Toast.makeText(this, R.string.settings_qa_simulate_failed, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, R.string.settings_qa_simulated_toast, Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, CelebrationActivity::class.java))
    }

    private fun resetOtaState() {
        if (!BuildConfig.DEBUG) return
        val ok = runCatching { repo.debugResetOtaState() }.isSuccess
        runCatching { MonitorController.sync(this) }
        Toast.makeText(
            this,
            if (ok) R.string.settings_qa_reset_toast else R.string.settings_qa_reset_failed,
            Toast.LENGTH_SHORT
        ).show()
    }

    private companion object {
        const val KEY_PENDING_OVERLAY = "settings_pending_overlay"
        const val KEY_SHOW_FULL_VIN = "settings_show_full_vin"
        val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
        val PLAN_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm", Locale.CHINA)
        val DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy.MM.dd", Locale.CHINA)
    }
}
