package com.androidlab.tuileme.ui

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.androidlab.tuileme.BuildConfig

/**
 * 双形态共用基类：
 * - 手机 flavor 一律竖屏；车机 flavor 一律横屏（sensorLandscape，可正反横屏）。
 * - 统一 edge-to-edge 深色系统栏；页面调用 applyRootInsets(binding.root) 叠加安全区与输入法高度。
 */
abstract class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = if (BuildConfig.IS_CAR) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
    }

    /**
     * 叠加而非覆盖根布局原有 padding，背景仍然铺到系统栏下面。
     * 根布局背景请直接设在 root 上（铺满），不要给 root 设置横向 margin。
     */
    protected fun applyRootInsets(root: View) {
        val initialLeft = root.paddingLeft
        val initialTop = root.paddingTop
        val initialRight = root.paddingRight
        val initialBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.updatePadding(
                left = initialLeft + bars.left,
                top = initialTop + bars.top,
                right = initialRight + bars.right,
                bottom = initialBottom + bars.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }
}
