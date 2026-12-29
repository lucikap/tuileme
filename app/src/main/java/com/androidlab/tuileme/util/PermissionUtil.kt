package com.androidlab.tuileme.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/** 车机权限相关的小工具；不修改系统设置，只跳转系统授权页。 */
object PermissionUtil {

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun overlaySettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openOverlaySettings(context: Context) {
        runCatching { context.startActivity(overlaySettingsIntent(context)) }
            .onFailure { openAppDetails(context) }
    }

    fun appDetailsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openAppDetails(context: Context) {
        runCatching { context.startActivity(appDetailsIntent(context)) }
    }

    /**
     * 很多车机没有标准「自启动权限」API，自启动由开机广播 + 系统管家白名单决定。
     * 先尝试打开本应用详情（部分车机可在「自启动」里放行），失败则静默。
     */
    fun openAutoStartSettings(activity: Activity) {
        openAppDetails(activity)
    }
}
