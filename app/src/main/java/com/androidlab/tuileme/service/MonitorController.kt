package com.androidlab.tuileme.service

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.util.PermissionUtil

/**
 * 车机后台值守的唯一开关：
 * - 手机 flavor 下全部 no-op；
 * - 协议已同意 + 已绑车，且「悬浮窗开启且已授权」或「开机自启动开启且自动查询开启」时保持 [OtaMonitorService] 运行；
 * - 条件不满足且服务在跑 → stopService；条件满足且未跑 → startForegroundService。
 *
 * Settings / Dashboard / CarSetup / BootReceiver 都调用 [sync]，重复调用是幂等的：
 * 已在运行时不会重复 startService；Service 自己的 loop/overlay 也做了幂等保护。
 */
object MonitorController {

    private const val TAG = "MonitorController"

    @JvmStatic
    fun sync(context: Context) {
        if (!BuildConfig.IS_CAR) return
        val app = context.applicationContext ?: context
        try {
            val desired = isDesired(app)
            val running = OtaMonitorService.isRunning
            val intent = Intent(app, OtaMonitorService::class.java)
            if (desired && !running) {
                ContextCompat.startForegroundService(app, intent)
            } else if (!desired && running) {
                app.stopService(intent)
            }
        } catch (t: Throwable) {
            // Android 12+ 后台启动 FGS 可能被拒；调用方均为前台/开机广播，仍兜底不崩。
            Log.w(TAG, "sync failed: ${t.javaClass.simpleName}")
        }
    }

    @JvmStatic
    fun isServiceRunning(context: Context): Boolean {
        if (!BuildConfig.IS_CAR) return false
        return OtaMonitorService.isRunning
    }

    /**
     * 当前配置/协议/权限下是否应当运行车机值守。
     * 供 Dashboard 判断「服务马上会起来」以避免自己再起一轮本地轮询（双请求）。
     */
    @JvmStatic
    fun isDesired(context: Context): Boolean {
        if (!BuildConfig.IS_CAR) return false
        val app = context.applicationContext ?: context
        return try {
            val store = OtaRepository.get(app).store
            if (!store.hasAcceptedAgreement()) return false
            if (store.getProfile() == null) return false
            val overlayWanted = store.overlayEnabled && PermissionUtil.canDrawOverlays(app)
            val autoWanted = store.autoStartEnabled && store.autoRefresh
            overlayWanted || autoWanted
        } catch (t: Throwable) {
            Log.w(TAG, "isDesired failed: ${t.javaClass.simpleName}")
            false
        }
    }
}
