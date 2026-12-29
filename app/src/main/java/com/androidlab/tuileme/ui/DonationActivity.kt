package com.androidlab.tuileme.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.androidlab.tuileme.R
import com.androidlab.tuileme.databinding.ActivityDonationBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 赞赏码大图页。
 *
 * - 原图 `res/drawable-nodpi/ic_donation_qr.png`（1167x1167）原样展示：不裁切、不重绘、不重新编码；
 *   白色圆角卡片只做外框。
 * - 手机竖屏：二维码在上、文案在下；宽屏（车机横屏）：左文右码（ConstraintSet 动态切约束）。
 * - 长按二维码：Android 10+ 写入 MediaStore 的 Pictures/Tuileme（无需存储权限）；
 *   Android 8/9 没有声明写存储权限，提示直接截图。
 */
class DonationActivity : BaseActivity() {

    private lateinit var binding: ActivityDonationBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDonationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyRootInsets(binding.root)

        // 扫码/截图时别让屏幕熄灭。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        applyResponsiveLayout()

        binding.donateBack.setOnClickListener { finish() }
        binding.donateBackButton.setOnClickListener { finish() }
        binding.donateQrImage.setOnLongClickListener {
            saveQrToGallery()
            true
        }
        binding.donateQrCard.setOnLongClickListener {
            saveQrToGallery()
            true
        }
    }

    /** 手机竖屏：二维码尽量大（屏宽 - 48dp，220..560dp）；宽屏：固定 420dp，左文右码。 */
    private fun applyResponsiveLayout() {
        val screenWidthDp = resources.configuration.screenWidthDp
        val wide = screenWidthDp >= WIDE_LAYOUT_MIN_WIDTH_DP
        val qrWidthDp = if (wide) 420 else (screenWidthDp - 48).coerceIn(220, 560)
        val qrWidthPx = (qrWidthDp * resources.displayMetrics.density).roundToInt()

        // 二维码列固定宽度：让下方说明按码宽换行，宽屏时也给左列留出确定的空间。
        binding.donateQrColumn.updateLayoutParams { width = qrWidthPx }
        if (!wide) return

        val cs = ConstraintSet()
        cs.clone(binding.donateContent)
        // clone 后再显式声明尺寸，避免不同版本 ConstraintSet 对 0dp/wrap_content 的还原差异。
        cs.constrainWidth(R.id.donateQrColumn, qrWidthPx)
        cs.constrainHeight(R.id.donateQrColumn, ConstraintSet.WRAP_CONTENT)
        cs.constrainWidth(R.id.donateTextColumn, 0)
        cs.constrainHeight(R.id.donateTextColumn, ConstraintSet.WRAP_CONTENT)

        // 二维码列：贴右，不再横向居中。
        cs.clear(R.id.donateQrColumn, ConstraintSet.START)
        cs.connect(
            R.id.donateQrColumn, ConstraintSet.END,
            R.id.donateContent, ConstraintSet.END, 0
        )
        cs.connect(
            R.id.donateQrColumn, ConstraintSet.TOP,
            R.id.donateTopBar, ConstraintSet.BOTTOM, 0
        )
        cs.constrainWidth(R.id.donateQrColumn, qrWidthPx)

        // 文案列：贴左，位于二维码左侧，垂直方向相对二维码居中。
        cs.clear(R.id.donateTextColumn, ConstraintSet.TOP)
        cs.clear(R.id.donateTextColumn, ConstraintSet.END)
        cs.connect(
            R.id.donateTextColumn, ConstraintSet.START,
            R.id.donateContent, ConstraintSet.START, 0
        )
        cs.connect(
            R.id.donateTextColumn, ConstraintSet.END,
            R.id.donateQrColumn, ConstraintSet.START, dp(48)
        )
        cs.connect(
            R.id.donateTextColumn, ConstraintSet.TOP,
            R.id.donateQrColumn, ConstraintSet.TOP, 0
        )
        cs.connect(
            R.id.donateTextColumn, ConstraintSet.BOTTOM,
            R.id.donateQrColumn, ConstraintSet.BOTTOM, 0
        )
        cs.setMargin(R.id.donateTextColumn, ConstraintSet.TOP, 0)
        cs.setVerticalBias(R.id.donateTextColumn, 0.5f)
        cs.applyTo(binding.donateContent)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun saveQrToGallery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, R.string.donate_save_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, R.string.donate_saving, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { writeQrToMediaStore() }.getOrDefault(false)
            }
            Toast.makeText(
                this@DonationActivity,
                if (saved) R.string.donate_saved else R.string.donate_save_failed,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** 把原赞赏码 PNG 原样写入相册（API 29+ 不需要 WRITE_EXTERNAL_STORAGE）。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun writeQrToMediaStore(): Boolean {
        val bitmap: Bitmap =
            BitmapFactory.decodeResource(resources, R.drawable.ic_donation_qr) ?: return false
        val resolver = contentResolver
        var uri: Uri? = null
        return try {
            val values = ContentValues().apply {
                put(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    "tuileme_donation_qr_${System.currentTimeMillis()}.png"
                )
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/Tuileme"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false

            val written = resolver.openOutputStream(uri)?.use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            } ?: false
            if (!written) {
                runCatching { resolver.delete(uri, null, null) }
                return false
            }

            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            true
        } catch (t: Throwable) {
            runCatching { uri?.let { resolver.delete(it, null, null) } }
            false
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        /** 车机横屏 1280x720dp 走左文右码；手机竖屏（<= 480dp）走上下布局。 */
        const val WIDE_LAYOUT_MIN_WIDTH_DP = 760
    }
}
