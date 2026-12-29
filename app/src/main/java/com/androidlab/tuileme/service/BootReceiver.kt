package com.androidlab.tuileme.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.MainActivity
import com.androidlab.tuileme.data.OtaRepository

/**
 * 车机开机 / 覆盖安装后的自启入口。
 *
 * - 无论状态如何先 [MonitorController.sync]（悬浮窗已授权/开启时，开机也会恢复悬浮窗值守）；
 * - 仅当「协议已同意 + 已绑车 + autoStartEnabled + autoRefresh」时，额外尝试拉起 MainActivity；
 * - Android 10+ 后台启动 Activity 可能被系统拒绝 → try/catch，绝不影响已启动的值守服务；
 * - 不做耗时操作，不读取/打印 VIN。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (!BuildConfig.IS_CAR) return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            val app = context.applicationContext ?: context
            // 先同步服务：desired 时拉起前台值守；其他状态 sync 为 no-op / stop。
            MonitorController.sync(app)

            val store = OtaRepository.get(app).store
            val shouldOpenUi = store.hasAcceptedAgreement() &&
                store.getProfile() != null &&
                store.autoStartEnabled &&
                store.autoRefresh
            if (!shouldOpenUi) return

            try {
                app.startActivity(
                    Intent(app, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                )
            } catch (t: Throwable) {
                // 车机系统/管家可能拦截后台拉起；服务已由 sync 启动，不影响值守。
                Log.w(TAG, "auto open blocked: ${t.javaClass.simpleName}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "boot handling failed: ${t.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}
