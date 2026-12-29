package com.androidlab.tuileme.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.ColorRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.databinding.ActivityAgreementBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * 首启协议门 / 协议回顾。
 *
 * - 首次启动（[EXTRA_REVIEW_ONLY] = false）：强制阅读完整协议，勾选后才能同意；不同意需确认后退出。
 *   同意后先进入 B/C 眼别彩蛋 [EyePickActivity]，再由彩蛋页进入绑车引导。
 * - 从设置回顾（[EXTRA_REVIEW_ONLY] = true）：隐藏勾选框与退出按钮，只保留「读完了，返回」，不重复写入同意记录。
 *
 * 协议正文来自 `res/raw/agreement.txt`（与 docs/LEGAL.md 同源），解析后按「编号 → 标题 → 段落 / 要点 / 提示」
 * 动态构建，保证长文在手机与车机横屏上都有清晰的标题层次与可读行宽。
 */
class AgreementActivity : BaseActivity() {

    companion object {
        /** true = 协议回顾模式：不要求勾选、不写入同意记录，读完后直接返回。 */
        const val EXTRA_REVIEW_ONLY = "extra_review_only"

        private const val SECTION_HEADING_REGEX = "^(\\d{1,2})\\s+(.+)$"
    }

    private lateinit var binding: ActivityAgreementBinding

    private val repo: OtaRepository by lazy { OtaRepository.get(applicationContext) }
    private var reviewOnly: Boolean = false
    private var exitDialog: AlertDialog? = null
    private var agreementSubmitted: Boolean = false

    private sealed interface Block {
        data class Paragraph(val text: String) : Block
        data class Bullet(val text: String) : Block
        data class Callout(val text: String) : Block
    }

    private data class LegalSection(
        val number: String,
        val title: String,
        val blocks: MutableList<Block> = mutableListOf(),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reviewOnly = intent.getBooleanExtra(EXTRA_REVIEW_ONLY, false)

        binding = ActivityAgreementBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)

        binding.readingColumn.maxContentWidth = resources.getDimensionPixelSize(R.dimen.agree_read_max)

        applyModeCopy()
        renderAgreement()
        setupBottomDock()
        setupBackHandling()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // 勾选框状态由 View 自动恢复；恢复后同步主按钮的可用态与视觉弱化。
        updateAgreeButtonState()
    }

    override fun onDestroy() {
        exitDialog?.takeIf { it.isShowing }?.dismiss()
        exitDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 模式与顶栏

    private fun applyModeCopy() {
        binding.tvTopLabel.setText(
            if (reviewOnly) R.string.agree_top_label_review else R.string.agree_top_label_gate
        )
        binding.tvHeroKicker.setText(
            if (reviewOnly) R.string.agree_review_kicker else R.string.agree_kicker
        )
        binding.btnBack.isVisible = reviewOnly
        binding.tvReviewNote.isVisible = reviewOnly
        binding.tvScrollHint.setText(
            if (reviewOnly) R.string.agree_scroll_hint_review else R.string.agree_scroll_hint
        )
        if (BuildConfig.IS_CAR) {
            // 车机横屏高度有限：标题用单行，给正文多留一点首屏空间。
            binding.tvHeroTitle.text = getString(R.string.agree_title).replace("\n", " ")
        }
    }

    // ------------------------------------------------------------------ 协议正文渲染

    private fun renderAgreement() {
        val raw = runCatching {
            resources.openRawResource(R.raw.agreement)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }.getOrNull()

        val sections = raw?.takeIf { it.isNotBlank() }?.let { parseSections(it) }.orEmpty()

        binding.llSections.removeAllViews()

        if (sections.isEmpty()) {
            binding.tvSectionsMeta.text = ""
            val error = TextView(this).apply {
                text = getString(R.string.agree_load_error)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(color(R.color.danger))
                setLineSpacing(dp(5).toFloat(), 1.05f)
                setPadding(0, dp(20), 0, dp(8))
            }
            binding.llSections.addView(
                error,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            return
        }

        binding.tvSectionsMeta.text = getString(R.string.agree_sections_meta, sections.size)
        sections.forEachIndexed { index, section ->
            binding.llSections.addView(buildSectionView(section, isFirst = index == 0))
        }
        binding.llSections.addView(buildFooter())
    }

    private fun parseSections(raw: String): List<LegalSection> {
        val sections = mutableListOf<LegalSection>()
        var current: LegalSection? = null
        val headingRegex = Regex(SECTION_HEADING_REGEX)

        raw.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("# ") -> {
                    val heading = line.removePrefix("# ").trim()
                    val match = headingRegex.matchEntire(heading)
                    val number = match?.groupValues?.get(1)?.padStart(2, '0')
                        ?: String.format(Locale.ROOT, "%02d", sections.size + 1)
                    val title = match?.groupValues?.get(2) ?: heading
                    val section = LegalSection(number = number, title = title)
                    sections += section
                    current = section
                }
                line.startsWith("> ") -> current?.blocks?.add(Block.Callout(line.removePrefix("> ").trim()))
                line.startsWith("- ") -> current?.blocks?.add(Block.Bullet(line.removePrefix("- ").trim()))
                else -> current?.blocks?.add(Block.Paragraph(line))
            }
        }
        return sections
    }

    private fun buildSectionView(section: LegalSection, isFirst: Boolean): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(if (isFirst) 18 else 26)
            }
        }

        // 编号（Barlow Condensed ExtraBold）+ 标题。
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val tvNumber = TextView(this).apply {
            text = section.number
            typeface = ResourcesCompat.getFont(this@AgreementActivity, R.font.barlow_condensed_extrabold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(color(R.color.amber))
            includeFontPadding = false
            letterSpacing = 0.02f
            minWidth = dp(46)
        }
        header.addView(
            tvNumber,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(1) },
        )
        val tvTitle = TextView(this).apply {
            text = section.title
            typeface = Typeface.create("sans-serif-bold", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTextColor(color(R.color.text_primary))
            setLineSpacing(dp(4).toFloat(), 1.0f)
            includeFontPadding = true
        }
        header.addView(
            tvTitle,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            },
        )
        column.addView(header)

        val divider = View(this).apply { setBackgroundColor(color(R.color.stroke)) }
        column.addView(
            divider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(10)
            },
        )

        section.blocks.forEach { block ->
            when (block) {
                is Block.Paragraph -> {
                    val tv = TextView(this).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        setLineSpacing(dp(6).toFloat(), 1.04f)
                        setTextColor(color(R.color.text_secondary))
                        text = richText(
                            raw = block.text,
                            boldColor = color(R.color.text_primary),
                        )
                    }
                    column.addView(
                        tv,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(10) },
                    )
                }

                is Block.Bullet -> {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                    }
                    val dot = View(this).apply {
                        background = ContextCompat.getDrawable(this@AgreementActivity, R.drawable.agree_bullet)
                    }
                    row.addView(
                        dot,
                        LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                            topMargin = dp(8)
                            marginEnd = dp(10)
                        },
                    )
                    val tv = TextView(this).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        setLineSpacing(dp(5).toFloat(), 1.04f)
                        setTextColor(color(R.color.text_secondary))
                        text = richText(
                            raw = block.text,
                            boldColor = color(R.color.text_primary),
                        )
                    }
                    row.addView(
                        tv,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    column.addView(
                        row,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(8) },
                    )
                }

                is Block.Callout -> {
                    val tv = TextView(this).apply {
                        background = ContextCompat.getDrawable(this@AgreementActivity, R.drawable.agree_callout)
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setLineSpacing(dp(5).toFloat(), 1.04f)
                        setTextColor(color(R.color.amber_soft))
                        text = richText(
                            raw = block.text,
                            boldColor = color(R.color.amber_strong),
                        )
                    }
                    column.addView(
                        tv,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(12) },
                    )
                }
            }
        }

        return column
    }

    private fun buildFooter(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(28) }
        }
        val divider = View(this).apply { setBackgroundColor(color(R.color.stroke)) }
        column.addView(
            divider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)),
        )
        val tv = TextView(this).apply {
            text = getString(R.string.agree_footer)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_muted))
            setLineSpacing(dp(4).toFloat(), 1.0f)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        column.addView(
            tv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) },
        )
        return column
    }

    /** 把 `**加粗**` 标记转换为加粗 + 高亮色的 Spanned；没有标记时原样返回。 */
    private fun richText(raw: String, boldColor: Int): CharSequence {
        if (!raw.contains("**")) return raw
        val builder = SpannableStringBuilder()
        raw.split("**").forEachIndexed { index, part ->
            val start = builder.length
            builder.append(part)
            if (index % 2 == 1 && builder.length > start) {
                builder.setSpan(
                    ForegroundColorSpan(boldColor),
                    start,
                    builder.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                builder.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start,
                    builder.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return builder
    }

    // ------------------------------------------------------------------ 底栏：勾选 / 同意 / 不同意

    private fun setupBottomDock() {
        if (reviewOnly) {
            binding.cbAgree.isVisible = false
            binding.btnDecline.isVisible = false
            binding.btnAgreeGuard.isVisible = false
            binding.btnAgree.setText(R.string.agree_primary_review)
            binding.btnAgree.icon = null
            binding.btnAgree.isEnabled = true
            binding.btnAgree.alpha = 1f
        } else {
            binding.cbAgree.isVisible = true
            binding.btnDecline.isVisible = true
            binding.btnAgree.setText(R.string.agree_primary)
            binding.cbAgree.setOnCheckedChangeListener { _, _ -> updateAgreeButtonState() }
            updateAgreeButtonState()
        }

        binding.btnAgree.setOnClickListener {
            if (reviewOnly) {
                finish()
                return@setOnClickListener
            }
            if (!binding.cbAgree.isChecked) {
                // 按钮在未勾选时是 disabled 的，正常不会走到这里；保留兜底反馈。
                toast(getString(R.string.agree_unchecked_toast))
                return@setOnClickListener
            }
            if (agreementSubmitted) return@setOnClickListener
            agreementSubmitted = true
            // 契约顺序：先写入同意记录，再进入 B/C 眼别彩蛋（之后由彩蛋页进入绑车引导），最后关闭协议页。
            repo.store.acceptAgreement()
            startActivity(Intent(this, EyePickActivity::class.java))
            finish()
        }

        binding.btnDecline.setOnClickListener { showExitDialog() }

        // 未勾选时主按钮是 disabled 的；由透明承接层给出明确提示，避免用户以为点坏了。
        binding.btnAgreeGuard.setOnClickListener {
            if (reviewOnly || binding.cbAgree.isChecked) return@setOnClickListener
            binding.cbAgree.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            toast(getString(R.string.agree_unchecked_toast))
        }
    }

    private fun updateAgreeButtonState() {
        if (reviewOnly || !::binding.isInitialized) return
        val checked = binding.cbAgree.isChecked
        binding.btnAgree.isEnabled = checked
        binding.btnAgree.alpha = if (checked) 1f else 0.42f
        binding.btnAgreeGuard.isVisible = !checked
    }

    private fun showExitDialog() {
        if (isFinishing || isDestroyed) return
        if (exitDialog?.isShowing == true) return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.agree_exit_title)
            .setMessage(R.string.agree_exit_message)
            .setPositiveButton(R.string.agree_exit_positive) { _, _ -> finishAffinity() }
            .setNegativeButton(R.string.agree_exit_negative, null)
            .create()
        dialog.setOnDismissListener { exitDialog = null }
        exitDialog = dialog
        dialog.show()
    }

    // ------------------------------------------------------------------ 返回

    private fun setupBackHandling() {
        binding.btnBack.setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (reviewOnly) finish() else showExitDialog()
                }
            },
        )
    }

    // ------------------------------------------------------------------ 小工具

    private fun color(@ColorRes res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}

/**
 * 居中限宽的阅读列：子 View 的宽度最多为 [maxContentWidth]，不足时占满可用宽度。
 * 协议正文在车机横屏 900dp 的内容列里仍保持约 680dp 的舒适行宽；手机竖屏则自动占满。
 */
class MaxWidthFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var maxContentWidth: Int = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val horizontalPadding = paddingLeft + paddingRight
        val available = when (widthMode) {
            MeasureSpec.UNSPECIFIED -> maxContentWidth
            else -> (widthSize - horizontalPadding).coerceAtLeast(0)
        }
        val contentWidth = minOf(available, maxContentWidth).coerceAtLeast(0)
        val childWidthSpec = MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY)

        var contentHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChildWithMargins(child, childWidthSpec, 0, heightMeasureSpec, 0)
            val lp = child.layoutParams as? MarginLayoutParams
            val extraVertical = (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            contentHeight = maxOf(contentHeight, child.measuredHeight + extraVertical)
        }

        val desiredWidth = contentWidth + horizontalPadding
        val measuredWidth = when (widthMode) {
            MeasureSpec.EXACTLY -> widthSize
            MeasureSpec.AT_MOST -> minOf(desiredWidth, widthSize)
            else -> desiredWidth
        }
        val measuredHeight = resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val available = (right - left - paddingLeft - paddingRight).coerceAtLeast(0)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as? MarginLayoutParams
            val leftMargin = lp?.leftMargin ?: 0
            val rightMargin = lp?.rightMargin ?: 0
            val extra = (available - leftMargin - rightMargin - child.measuredWidth).coerceAtLeast(0) / 2
            val childLeft = paddingLeft + leftMargin + extra
            val childTop = paddingTop + (lp?.topMargin ?: 0)
            child.layout(
                childLeft,
                childTop,
                childLeft + child.measuredWidth,
                childTop + child.measuredHeight,
            )
        }
    }

    override fun generateDefaultLayoutParams(): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: AttributeSet?): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(context, attrs)

    override fun generateLayoutParams(lp: android.view.ViewGroup.LayoutParams): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(lp)

    override fun checkLayoutParams(p: android.view.ViewGroup.LayoutParams?): Boolean =
        p is FrameLayout.LayoutParams
}
