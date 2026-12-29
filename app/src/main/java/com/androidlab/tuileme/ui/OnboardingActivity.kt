package com.androidlab.tuileme.ui

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.AppStore
import com.androidlab.tuileme.data.Batch
import com.androidlab.tuileme.data.OtaEvaluator
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.VehicleCatalog
import com.androidlab.tuileme.data.VehicleModel
import com.androidlab.tuileme.data.VinValidator
import com.androidlab.tuileme.databinding.ActivityOnboardingBinding
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 绑车引导：单个 Activity 内三步切换。
 *
 * 0) 认车：17 位 VIN 校验 + 来源帮助（不内置任何真实 VIN 或测试车架号）；
 * 1) 挑车型：34 款车型按批次/品牌动态渲染，单选 chip，跨组唯一；
 * 2) 核对入列：车型、批次与计划开闸时刻、完整 VIN、新旧版本判定规则
 *    （计划日 00:00 起算，计划日前不足 10 天的提前推送也算新版本）、倒计时预告 → bindVehicle。
 *
 * 编辑模式（[EXTRA_EDIT] = true）：预填现有 VIN 与车型，提示「修改后会重新判断推送状态」，
 * 保存成功后 setResult(RESULT_OK) 并 finish，不跳主界面或车机引导。
 */
class OnboardingActivity : BaseActivity() {

    companion object {
        /** true = 从设置编辑现有车辆；完成后 setResult(RESULT_OK) 返回。 */
        const val EXTRA_EDIT = "extra_edit"

        private const val STEP_COUNT = 3
        private const val MAX_VIN_LENGTH = 17
        private const val DAY_MILLIS = 24L * 60L * 60L * 1000L
        private const val PLAN_ZONE_ID = "Asia/Shanghai"

        private const val KEY_STEP = "ob_state_step"
        private const val KEY_VIN = "ob_state_vin"
        private const val KEY_MODEL_ID = "ob_state_model_id"

        private val PLAN_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
    }

    private lateinit var binding: ActivityOnboardingBinding
    private lateinit var repo: OtaRepository
    private lateinit var store: AppStore

    private var editMode: Boolean = false
    private var step: Int = 0
    private var vin: String = ""
    private var selectedModelId: String? = null
    private var isBinding: Boolean = false
    private var suppressVinWatcher: Boolean = false
    private val chipViews = LinkedHashMap<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editMode = intent.getBooleanExtra(EXTRA_EDIT, false)
        repo = OtaRepository.get(applicationContext)
        store = repo.store

        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)

        val existingProfile = if (editMode) store.getProfile() else null

        step = (savedInstanceState?.getInt(KEY_STEP, 0) ?: 0).coerceIn(0, STEP_COUNT - 1)
        val savedVin = savedInstanceState?.getString(KEY_VIN)
        vin = when {
            savedVin != null -> sanitizeVin(savedVin)
            existingProfile != null -> sanitizeVin(existingProfile.vin)
            else -> ""
        }
        val restoredModelId = savedInstanceState?.getString(KEY_MODEL_ID) ?: existingProfile?.modelId
        selectedModelId = restoredModelId?.takeIf { VehicleCatalog.byId(it) != null }

        setupTopBarAndBanner()
        setupVinField()
        buildBatchCards()
        setupBottomDock()
        setupBackHandling()

        refreshChipSelection()
        updateVinUi()
        updateSummary()
        ensureValidStep()
        showStep(step, animate = false)
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        if (step == 2) renderStep2()
        updatePrimaryButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STEP, step)
        outState.putString(KEY_VIN, vin)
        outState.putString(KEY_MODEL_ID, selectedModelId)
    }

    // ------------------------------------------------------------------ 顶栏 / 编辑提示

    private fun setupTopBarAndBanner() {
        binding.tvTopKicker.setText(if (editMode) R.string.ob_top_kicker_edit else R.string.ob_top_kicker_new)
        binding.tvTopTitle.setText(if (editMode) R.string.ob_top_title_edit else R.string.ob_top_title_new)
        binding.editBanner.isVisible = editMode
        binding.tvCarNote.isVisible = false
    }

    // ------------------------------------------------------------------ VIN 输入

    private fun setupVinField() {
        binding.etVin.filters = arrayOf<InputFilter>(
            InputFilter.AllCaps(),
            VinCharsFilter(),
            InputFilter.LengthFilter(MAX_VIN_LENGTH),
        )

        // 先灌入初值（编辑模式为现有 VIN；新绑车为空），期间屏蔽 TextWatcher，避免递归/误清错。
        suppressVinWatcher = true
        binding.etVin.setText(vin)
        binding.etVin.setSelection(binding.etVin.text.length)
        suppressVinWatcher = false

        binding.etVin.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (suppressVinWatcher) return
                val newVin = s?.toString().orEmpty()
                if (newVin == vin) return
                vin = newVin
                // 用户一改输入，就清掉旧的错误态与错误文案（TextWatcher 清错）。
                clearVinError()
                updateVinUi()
                updatePrimaryButton()
            }
        })

        binding.etVin.setOnEditorActionListener { _, actionId, event ->
            val doneByIme = actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO
            val doneByEnter = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (doneByIme || doneByEnter) {
                if (step == 0) {
                    if (validateVin(showError = true)) {
                        hideKeyboard()
                        goToStep(1)
                    }
                }
                true
            } else {
                false
            }
        }
    }

    /** 仅保留 A–Z / 0–9，并把小写转大写；粘贴里的空格、连字符、中文会被剔掉。 */
    private class VinCharsFilter : InputFilter {
        override fun filter(
            source: CharSequence?,
            start: Int,
            end: Int,
            dest: Spanned?,
            dstart: Int,
            dend: Int,
        ): CharSequence? {
            if (source == null || start >= end) return null
            val raw = source.subSequence(start, end).toString()
            val cleaned = buildString(raw.length) {
                raw.forEach { ch ->
                    val upper = ch.uppercaseChar()
                    if (upper in 'A'..'Z' || upper in '0'..'9') append(upper)
                }
            }
            return if (cleaned.length == raw.length) null else cleaned
        }
    }

    private fun sanitizeVin(raw: String): String =
        raw.trim().uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }.take(MAX_VIN_LENGTH)

    private fun updateVinUi() {
        val current = binding.etVin.text?.toString().orEmpty()
        val length = current.length
        val valid = VinValidator.isValid(current)

        binding.tvVinCount.text = getString(R.string.ob_vin_count, length)
        binding.tvVinCount.setTextColor(color(if (valid) R.color.amber else R.color.text_muted))

        binding.tvVinHelper.text = when {
            valid -> getString(R.string.ob_vin_helper_valid)
            length == 0 -> getString(R.string.ob_vin_helper_empty)
            else -> getString(R.string.ob_vin_helper_remaining, (MAX_VIN_LENGTH - length).coerceAtLeast(0))
        }
        binding.tvVinHelper.setTextColor(color(if (valid) R.color.amber_soft else R.color.text_muted))
    }

    /**
     * 校验当前 VIN。合法返回 true；不合法时（[showError] = true）切换到错误输入框背景、
     * 展示内联错误文案、把输入框滚入视野并做轻触觉反馈。
     */
    private fun validateVin(showError: Boolean): Boolean {
        val current = binding.etVin.text?.toString().orEmpty()
        vin = current
        if (VinValidator.isValid(current)) {
            clearVinError()
            return true
        }
        if (showError) {
            val message = when {
                current.isEmpty() -> getString(R.string.ob_vin_error_empty)
                current.length < MAX_VIN_LENGTH -> getString(R.string.ob_vin_error_short, MAX_VIN_LENGTH - current.length)
                else -> getString(R.string.ob_vin_error_invalid)
            }
            showVinError(message)
        }
        return false
    }

    private fun showVinError(message: String) {
        binding.etVin.setBackgroundResource(R.drawable.bg_t_input_error)
        binding.tvVinError.text = message
        binding.tvVinError.isVisible = true
        binding.etVin.requestFocus()
        binding.etVin.post {
            if (!isFinishing) {
                binding.etVin.requestRectangleOnScreen(
                    Rect(0, 0, binding.etVin.width, binding.etVin.height),
                    true,
                )
            }
        }
        binding.etVin.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        binding.tvVinError.announceForAccessibility(message)
    }

    private fun clearVinError() {
        if (binding.tvVinError.visibility != View.VISIBLE) return
        binding.tvVinError.isVisible = false
        binding.tvVinError.text = ""
        binding.etVin.setBackgroundResource(R.drawable.ob_bg_input)
    }

    // ------------------------------------------------------------------ 第 2 步：34 款车型（批次 → 品牌 → 单选 chip）

    private fun buildBatchCards() {
        binding.llBatches.removeAllViews()
        chipViews.clear()
        Batch.all().forEach { batch ->
            binding.llBatches.addView(buildBatchCard(batch))
        }
        refreshChipSelection()
    }

    private fun buildBatchCard(batch: Batch): View {
        val models = VehicleCatalog.byBatch(batch)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(
                this@OnboardingActivity,
                if (batch.isEstimated) R.drawable.bg_t_card else R.drawable.bg_t_card_amber,
            )
            setPadding(dp(18), dp(18), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }

        // ---- 批次头部：大号批次数字 + 批次标题 + 官方/估算 pill + 款数
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val tvNumber = TextView(this).apply {
            text = String.format(Locale.ROOT, "%02d", batch.number)
            typeface = ResourcesCompat.getFont(this@OnboardingActivity, R.font.barlow_condensed_extrabold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setTextColor(color(R.color.amber))
            includeFontPadding = false
            letterSpacing = 0.02f
            minWidth = dp(44)
        }
        header.addView(
            tvNumber,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(1)
                marginEnd = dp(6)
            },
        )

        val titleColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(this).apply {
            text = batch.title
            typeface = Typeface.create("sans-serif-bold", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(color(R.color.text_primary))
            includeFontPadding = false
        }
        titleRow.addView(tvTitle)

        val tvPill = TextView(this).apply {
            text = getString(if (batch.isEstimated) R.string.ob_batch_pill_est else R.string.ob_batch_pill_on)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(color(if (batch.isEstimated) R.color.amber_soft else R.color.amber_ink))
            background = ContextCompat.getDrawable(
                this@OnboardingActivity,
                if (batch.isEstimated) R.drawable.ob_bg_pill_est else R.drawable.ob_bg_pill_on,
            )
            includeFontPadding = false
            letterSpacing = 0.02f
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }
        titleRow.addView(
            tvPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) },
        )
        titleRow.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))

        val tvCount = TextView(this).apply {
            text = getString(R.string.ob_batch_count, models.size)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_muted))
            includeFontPadding = false
        }
        titleRow.addView(tvCount)
        titleColumn.addView(titleRow)

        // 计划开闸：计划日 + 00:00。
        val planRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvPlanPrefix = TextView(this).apply {
            text = getString(R.string.ob_batch_plan_prefix)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(color(R.color.text_muted))
            includeFontPadding = false
            letterSpacing = 0.06f
        }
        planRow.addView(tvPlanPrefix)
        val tvPlanValue = TextView(this).apply {
            text = getString(R.string.ob_batch_plan_value, batch.dateLabel)
            typeface = ResourcesCompat.getFont(this@OnboardingActivity, R.font.barlow_condensed_bold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(color(R.color.amber_soft))
            includeFontPadding = false
            letterSpacing = 0.03f
        }
        planRow.addView(
            tvPlanValue,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) },
        )
        titleColumn.addView(
            planRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(5) },
        )

        header.addView(
            titleColumn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        card.addView(header)

        // ---- planText（来自 Batch.planText，例如「预计 2027.01.25 开启」，第二、三批按每月 25 日估算）
        val tvPlanText = TextView(this).apply {
            text = batch.planText
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(color(R.color.amber_soft))
            includeFontPadding = false
        }
        card.addView(
            tvPlanText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) },
        )

        // 第二、三批：明确标注按每月 25 日 00:00 估算、非官方精确时刻。
        if (batch.isEstimated) {
            val tvEstimateNote = TextView(this).apply {
                text = getString(R.string.ob_batch_estimated_note)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(color(R.color.text_muted))
                includeFontPadding = false
                setLineSpacing(dp(3).toFloat(), 1.0f)
            }
            card.addView(
                tvEstimateNote,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(3) },
            )
        }

        // ---- 品牌分组 + 单选 chip 流式布局
        var groupIndex = 0
        VehicleCatalog.groupedByBrand(batch).forEach { (brand, brandModels) ->
            val tvBrand = TextView(this).apply {
                text = getString(R.string.ob_brand_group, brand.label, brandModels.size)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(color(R.color.text_secondary))
                background = ContextCompat.getDrawable(this@OnboardingActivity, R.drawable.ob_bg_brand_pill)
                includeFontPadding = false
                letterSpacing = 0.02f
                setPadding(dp(10), dp(5), dp(10), dp(5))
            }
            card.addView(
                tvBrand,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(if (groupIndex == 0) 16 else 12) },
            )
            groupIndex++

            val flow = ChipFlowLayout(this)
            card.addView(
                flow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) },
            )
            brandModels.forEach { model ->
                flow.addView(buildChip(model))
            }
        }

        return card
    }

    private fun buildChip(model: VehicleModel): TextView {
        val chip = TextView(this).apply {
            text = model.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = dp(48)
            minHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = ContextCompat.getDrawable(this@OnboardingActivity, R.drawable.ob_bg_chip)
            setOnClickListener { onModelClicked(model) }
            tag = model.id
        }
        chipViews[model.id] = chip
        applyChipState(chip, model, model.id == selectedModelId)
        return chip
    }

    private fun applyChipState(chip: TextView, model: VehicleModel, selected: Boolean) {
        chip.isSelected = selected
        chip.setTextColor(color(if (selected) R.color.amber_ink else R.color.text_primary))
        if (selected) {
            // 选中态：琥珀填充 + 深色字 + 对勾图标 + 「已选中」无障碍描述，颜色不是唯一线索。
            chip.setCompoundDrawablesRelative(
                ContextCompat.getDrawable(this, R.drawable.ob_ic_check_dark),
                null,
                null,
                null,
            )
            chip.compoundDrawablePadding = dp(5)
            chip.contentDescription = getString(
                R.string.ob_chip_cd_selected, model.name, model.brand.label, model.batch.title,
            )
        } else {
            chip.setCompoundDrawablesRelative(null, null, null, null)
            chip.compoundDrawablePadding = 0
            chip.contentDescription = getString(
                R.string.ob_chip_cd_unselected, model.name, model.brand.label, model.batch.title,
            )
        }
    }

    private fun refreshChipSelection() {
        if (chipViews.isEmpty()) return
        for ((id, chip) in chipViews) {
            val model = VehicleCatalog.byId(id) ?: continue
            applyChipState(chip, model, id == selectedModelId)
        }
    }

    private fun onModelClicked(model: VehicleModel) {
        if (selectedModelId == model.id) return
        selectedModelId = model.id
        clearBindError()
        refreshChipSelection()
        updateSummary()
        updatePrimaryButton()
        chipViews[model.id]?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        binding.tvSummary.announceForAccessibility(getString(R.string.ob_summary_selected, model.fullName))
    }

    private fun updateSummary() {
        val model = selectedModelId?.let { VehicleCatalog.byId(it) }
        if (model == null) {
            binding.tvSummary.text = getString(R.string.ob_summary_none)
            binding.tvSummary.setTextColor(color(R.color.text_secondary))
            binding.tvSummaryDetail.isVisible = false
            binding.summaryDot.alpha = 0.35f
        } else {
            binding.tvSummary.text = getString(R.string.ob_summary_selected, model.fullName)
            binding.tvSummary.setTextColor(color(R.color.text_primary))
            val batch = model.batch
            binding.tvSummaryDetail.text = getString(
                if (batch.isEstimated) R.string.ob_summary_detail_est else R.string.ob_summary_detail,
                batch.title,
                batch.dateLabel,
            )
            binding.tvSummaryDetail.isVisible = true
            binding.summaryDot.alpha = 1f
        }
    }

    // ------------------------------------------------------------------ 第 3 步：确认卡

    private fun renderStep2() {
        val model = selectedModelId?.let { VehicleCatalog.byId(it) } ?: return
        val batch = model.batch

        binding.tvConfirmModel.text = model.fullName

        binding.tvConfirmBatch.text = getString(
            if (batch.isEstimated) R.string.ob_confirm_batch_est else R.string.ob_confirm_batch_on,
            batch.title,
        )
        val planText = formatPlanAt(batch.planAtMillis)
        binding.tvConfirmPlan.text = planText
        binding.tvConfirmPlanNote.text = if (batch.isEstimated) {
            getString(R.string.ob_confirm_plan_note_est)
        } else {
            getString(R.string.ob_confirm_plan_note_on, batch.title)
        }

        // 完整 VIN 用等宽字体展示，方便逐位核对。
        binding.tvConfirmVin.text = vin

        val now = System.currentTimeMillis()
        val remaining = runCatching {
            OtaEvaluator.evaluate(null, model, now).remainingMillis
        }.getOrNull() ?: maxOf(0L, batch.planAtMillis - now)

        if (remaining > 0L) {
            val days = (remaining + DAY_MILLIS - 1L) / DAY_MILLIS
            binding.tvCountdown.text = getString(R.string.ob_countdown_waiting, days)
            binding.tvCountdown.setTextColor(color(R.color.amber))
            binding.tvCountdownSub.text = getString(R.string.ob_countdown_sub_waiting, planText)
        } else {
            binding.tvCountdown.text = getString(R.string.ob_countdown_window_open)
            binding.tvCountdown.setTextColor(color(R.color.amber_soft))
            binding.tvCountdownSub.text = if (batch.isEstimated) {
                getString(R.string.ob_countdown_sub_open, planText)
            } else {
                getString(R.string.ob_countdown_sub_open_on, planText)
            }
        }

        binding.tvS2Title.setText(if (editMode) R.string.ob_s2_title_edit else R.string.ob_s2_title)
        binding.tvS2Subtitle.setText(if (editMode) R.string.ob_s2_subtitle_edit else R.string.ob_s2_subtitle)
        binding.tvCarNote.isVisible = BuildConfig.IS_CAR && !editMode
    }

    private fun formatPlanAt(planAtMillis: Long): String =
        Instant.ofEpochMilli(planAtMillis)
            .atZone(ZoneId.of(PLAN_ZONE_ID))
            .format(PLAN_FORMATTER)

    // ------------------------------------------------------------------ 底栏与主按钮

    private fun setupBottomDock() {
        binding.btnPrimary.setOnClickListener { onPrimaryClicked() }
        // VIN 不合法时主按钮 disabled；透明承接层让点击走到校验 + 内联错误 + 滚动，绝不放行也绝不静默。
        binding.btnPrimaryGuard.setOnClickListener {
            if (step == 0 && validateVin(showError = true)) {
                hideKeyboard()
                goToStep(1)
            }
        }
        updatePrimaryButton()
    }

    private fun isFirstCarSetup(): Boolean = BuildConfig.IS_CAR && !store.carSetupSeen

    private fun updatePrimaryButton() {
        if (isBinding) return
        val model = selectedModelId?.let { VehicleCatalog.byId(it) }

        val textRes = when {
            step == 2 && editMode -> R.string.ob_primary_edit
            step == 2 -> when {
                !BuildConfig.IS_CAR -> R.string.ob_primary_phone
                isFirstCarSetup() -> R.string.ob_primary_car
                else -> R.string.ob_primary_car_dashboard
            }
            step == 1 -> R.string.ob_next_confirm
            else -> R.string.ob_next_pick_model
        }
        binding.btnPrimary.setText(textRes)

        val enabled = when (step) {
            0 -> VinValidator.isValid(vin)
            1 -> model != null
            else -> VinValidator.isValid(vin) && model != null
        }
        binding.btnPrimary.isEnabled = enabled
        binding.btnPrimary.alpha = if (enabled) 1f else 0.42f
        // 仅第 1 步 VIN 不合法时承接点击并给出错误；其余步骤保持常规 disabled 行为。
        binding.btnPrimaryGuard.isVisible = step == 0 && !VinValidator.isValid(vin)
    }

    private fun showBindError(message: String) {
        binding.tvBindError.text = message
        binding.tvBindError.isVisible = true
        binding.tvBindError.announceForAccessibility(message)
    }

    private fun clearBindError() {
        if (binding.tvBindError.visibility != View.VISIBLE) return
        binding.tvBindError.isVisible = false
        binding.tvBindError.text = ""
    }

    // ------------------------------------------------------------------ 步骤切换

    private fun scrollFor(stepIndex: Int): View = when (stepIndex) {
        1 -> binding.scrollStep1
        2 -> binding.scrollStep2
        else -> binding.scrollStep0
    }

    private fun ensureValidStep() {
        if (selectedModelId != null && VehicleCatalog.byId(selectedModelId!!) == null) {
            selectedModelId = null
        }
        if (step == 2 && (selectedModelId == null || !VinValidator.isValid(vin))) {
            step = if (VinValidator.isValid(vin)) 1 else 0
        } else if (step == 1 && !VinValidator.isValid(vin)) {
            step = 0
        }
    }

    private fun showStep(newStep: Int, animate: Boolean) {
        step = newStep.coerceIn(0, STEP_COUNT - 1)

        val scrolls = listOf(binding.scrollStep0, binding.scrollStep1, binding.scrollStep2)
        scrolls.forEach { scroll ->
            scroll.animate().cancel()
            scroll.alpha = 1f
            scroll.translationY = 0f
            scroll.isVisible = scroll === scrollFor(step)
        }

        val target = scrollFor(step)
        target.scrollTo(0, 0)
        if (animate && !store.reduceMotion) {
            target.alpha = 0f
            target.translationY = dp(10).toFloat()
            target.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .start()
        }
        target.post {
            if (step == newStep) target.scrollTo(0, 0)
        }

        binding.tvStepNow.text = String.format(Locale.ROOT, "%02d", step + 1)
        val bars = listOf(binding.stepBar0, binding.stepBar1, binding.stepBar2)
        bars.forEachIndexed { index, bar ->
            bar.setBackgroundResource(
                if (index <= step) R.drawable.ob_bg_step_active else R.drawable.ob_bg_step_idle,
            )
        }
        binding.stepProgress.contentDescription = getString(R.string.ob_step_progress_cd, step + 1)

        binding.summaryBox.isVisible = step == 1
        binding.tvCarNote.isVisible = step == 2 && BuildConfig.IS_CAR && !editMode

        when (step) {
            1 -> {
                updateSummary()
                refreshChipSelection()
            }
            2 -> renderStep2()
            else -> Unit
        }

        clearBindError()
        updatePrimaryButton()
    }

    private fun goToStep(newStep: Int) {
        val target = newStep.coerceIn(0, STEP_COUNT - 1)
        if (target == step) return
        clearBindError()
        showStep(target, animate = true)
    }

    private fun handleBack() {
        if (isBinding) return
        if (step > 0) {
            hideKeyboard()
            clearBindError()
            showStep(step - 1, animate = true)
        } else {
            // 第 1 步退出：编辑模式回到设置；新绑车（协议门之后进入）则离开应用。
            finish()
        }
    }

    private fun setupBackHandling() {
        binding.btnBack.setOnClickListener { handleBack() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBack()
                }
            },
        )
    }

    private fun onPrimaryClicked() {
        if (isBinding) return
        when (step) {
            0 -> {
                // 按钮在 VIN 不合法时是 disabled 的；此处仍做一次显式校验，绝不静默不放行。
                if (validateVin(showError = true)) {
                    hideKeyboard()
                    goToStep(1)
                }
            }
            1 -> {
                if (selectedModelId?.let { VehicleCatalog.byId(it) } == null) {
                    showBindError(getString(R.string.ob_error_pick_model))
                    binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                } else {
                    hideKeyboard()
                    goToStep(2)
                }
            }
            else -> attemptBind()
        }
    }

    // ------------------------------------------------------------------ 绑定

    private fun attemptBind() {
        if (isBinding) return
        val model = selectedModelId?.let { VehicleCatalog.byId(it) }
        if (!VinValidator.isValid(vin)) {
            showBindError(getString(R.string.ob_bind_error_no_vin))
            binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            return
        }
        if (model == null) {
            showBindError(getString(R.string.ob_bind_error_no_model))
            binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            return
        }

        isBinding = true
        clearBindError()
        binding.btnPrimary.isEnabled = false
        binding.btnPrimary.alpha = 0.6f
        binding.btnPrimary.text = getString(R.string.ob_binding)

        val bound = try {
            repo.bindVehicle(vin, model.id)
        } catch (t: Throwable) {
            isBinding = false
            updatePrimaryButton()
            showBindError(getString(R.string.ob_bind_error_exception))
            binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            return
        }

        if (!bound) {
            isBinding = false
            updatePrimaryButton()
            showBindError(getString(R.string.ob_bind_error))
            binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            return
        }

        isBinding = false
        binding.btnPrimary.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)

        if (editMode) {
            setResult(RESULT_OK)
            finish()
            return
        }

        val next: Class<*> = when {
            BuildConfig.IS_CAR && !store.carSetupSeen -> CarSetupActivity::class.java
            BuildConfig.IS_CAR -> CarDashboardActivity::class.java
            else -> PhoneDashboardActivity::class.java
        }
        startActivity(Intent(this, next))
        finish()
    }

    // ------------------------------------------------------------------ 小工具

    private fun hideKeyboard() {
        binding.etVin.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etVin.windowToken, 0)
    }

    private fun color(@ColorRes res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}

/**
 * 自适应流式布局：按可用宽度把 chip 换行排列，水平/垂直间距各 8dp。
 * 仅用于第 2 步的 34 个车型 chip（数量小、无复用），比 RecyclerView 更直接、滚动更顺。
 */
class ChipFlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    private val horizontalGap: Int = dp(8)
    private val verticalGap: Int = dp(8)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val availableWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        }

        var rowWidth = 0
        var rowHeight = 0
        var totalHeight = 0
        var maxUsedWidth = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val lp = child.layoutParams as? MarginLayoutParams
            val childWidth = child.measuredWidth + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
            val childHeight = child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)

            if (rowWidth > 0 && rowWidth + horizontalGap + childWidth > availableWidth) {
                totalHeight += rowHeight + verticalGap
                maxUsedWidth = maxOf(maxUsedWidth, rowWidth)
                rowWidth = childWidth
                rowHeight = childHeight
            } else {
                rowWidth = if (rowWidth == 0) childWidth else rowWidth + horizontalGap + childWidth
                rowHeight = maxOf(rowHeight, childHeight)
            }
        }
        if (rowWidth > 0) {
            totalHeight += rowHeight
            maxUsedWidth = maxOf(maxUsedWidth, rowWidth)
        }

        val desiredWidth = maxUsedWidth + paddingLeft + paddingRight
        val desiredHeight = totalHeight + paddingTop + paddingBottom
        val measuredWidth = when (widthMode) {
            MeasureSpec.EXACTLY -> widthSize
            MeasureSpec.AT_MOST -> minOf(desiredWidth, widthSize)
            else -> desiredWidth
        }
        setMeasuredDimension(measuredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availableWidth = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        val startX = paddingLeft
        val rowLimit = startX + availableWidth
        var x = startX
        var y = paddingTop
        var rowHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as? MarginLayoutParams
            val leftMargin = lp?.leftMargin ?: 0
            val topMargin = lp?.topMargin ?: 0
            val rightMargin = lp?.rightMargin ?: 0
            val bottomMargin = lp?.bottomMargin ?: 0
            val childWidth = child.measuredWidth + leftMargin + rightMargin
            val childHeight = child.measuredHeight + topMargin + bottomMargin

            if (x > startX && x + horizontalGap + childWidth > rowLimit) {
                x = startX
                y += rowHeight + verticalGap
                rowHeight = 0
            }
            if (x > startX) x += horizontalGap
            val childLeft = x + leftMargin
            val childTop = y + topMargin
            child.layout(childLeft, childTop, childLeft + child.measuredWidth, childTop + child.measuredHeight)
            x += childWidth
            rowHeight = maxOf(rowHeight, childHeight)
        }
    }

    override fun generateDefaultLayoutParams(): MarginLayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: AttributeSet?): MarginLayoutParams =
        MarginLayoutParams(context, attrs)

    override fun generateLayoutParams(p: ViewGroup.LayoutParams): MarginLayoutParams =
        MarginLayoutParams(p)

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is MarginLayoutParams

    override fun shouldDelayChildPressedState(): Boolean = false
}
