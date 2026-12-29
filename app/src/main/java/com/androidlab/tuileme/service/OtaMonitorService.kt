package com.androidlab.tuileme.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidlab.tuileme.BuildConfig
import com.androidlab.tuileme.R
import com.androidlab.tuileme.data.AppStore
import com.androidlab.tuileme.data.OtaEvaluation
import com.androidlab.tuileme.data.OtaEvaluator
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.data.OtaStateBus
import com.androidlab.tuileme.data.OtaStateSnapshot
import com.androidlab.tuileme.data.WaitPhase
import com.androidlab.tuileme.util.PermissionUtil
import com.androidlab.tuileme.ui.CarDashboardActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 车机后台值守服务（specialUse 前台服务）。
 *
 * 职责：
 * 1. 常驻低优先级通知，声明「车机值守中」；
 * 2. 若 autoRefresh && 已绑车：启动即查一次，此后每 store.refreshIntervalSeconds 调 repo.fetchLatest()（周期实时生效）；
 * 3. 监听 OtaStateBus（主线程）即时刷新悬浮窗；每秒对账配置/权限/下一次查询；
 * 4. 首次从「非确认 → 确认」时：立即切蓝闪悬浮窗 + 震动 + 高优先级通知「难道说！！！OTA 已推送到你的车了」；
 * 5. onDestroy 清理轮询、Bus、悬浮窗、通知与 running 标志；重复 onStartCommand 幂等（不叠 loop、不叠悬浮窗）。
 *
 * 所有异常捕获，不因网络/权限/窗口异常崩溃。
 */
class OtaMonitorService : Service() {

    private lateinit var repo: OtaRepository
    private lateinit var store: AppStore
    private lateinit var overlay: OverlayController

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loopJob: Job? = null
    private var destroyed = false

    /** 已通知/已展示过的确认 key；null 表示当前未确认（或已 reset）。避免每轮重复震动/通知。 */
    private var knownConfirmedKey: String? = null
    private var lastForegroundNotifyAt = 0L

    private val busListener: (OtaStateSnapshot) -> Unit = { snapshot ->
        dispatchSnapshot(snapshot)
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        repo = OtaRepository.get(applicationContext)
        store = repo.store
        createNotificationChannels()
        // 以服务启动瞬间的确认态为基线：已有的粘性确认不重复报警，只等待「非确认 → 确认」的跃迁。
        knownConfirmedKey = try {
            repo.snapshot().celebrationKey
        } catch (_: Throwable) {
            null
        }
        overlay = OverlayController(this)
        OtaStateBus.register(busListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BuildConfig.IS_CAR) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 必须尽快进入前台（Android 14/15 specialUse 需权限 + 类型 + property）。
        val snapshot = runCatching { repo.snapshot() }.getOrNull()
        if (!startForegroundCompat(snapshot)) {
            return START_NOT_STICKY
        }
        // 重复 onStartCommand 只确保状态同步；loop / overlay 均为幂等。
        if (snapshot != null) dispatchSnapshot(snapshot)
        ensureLoop()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // START_STICKY：用户从最近任务划掉后仍由系统按策略拉起；不在这里主动 stopSelf。
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        isRunning = false
        try {
            OtaStateBus.unregister(busListener)
        } catch (_: Throwable) {
        }
        loopJob?.cancel()
        loopJob = null
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            overlay.destroy()
        } catch (_: Throwable) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------ 轮询 loop

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = serviceScope.launch { runLoop() }
    }

    private suspend fun runLoop() {
        // 启动即查一次（lastAttemptAt=0 → 首个 tick 立即触发）
        var lastAttemptAt = 0L
        var lastNotifyAt = 0L
        while (!destroyed && serviceScope.isActive) {
            try {
                // 权限被撤销 / 配置关闭 / 解绑：下一次循环自行退出，不 crash
                if (!BuildConfig.IS_CAR || !MonitorController.isDesired(this)) {
                    stopSelf()
                    return
                }
                val now = System.currentTimeMillis()
                val auto = store.autoRefresh
                val intervalSec = store.refreshIntervalSeconds.coerceAtLeast(30)
                if (auto && now - lastAttemptAt >= intervalSec * 1000L) {
                    lastAttemptAt = now
                    try {
                        repo.fetchLatest()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "fetch failed: ${t.javaClass.simpleName}")
                    }
                    // Bus 已广播；这里再对账一次，避免极端时序下漏刷新悬浮窗/通知。
                    val latest = runCatching { repo.snapshot() }.getOrNull()
                    if (latest != null) dispatchSnapshot(latest)
                    lastNotifyAt = now
                }
                val snap = runCatching { repo.snapshot() }.getOrNull()
                if (snap != null) {
                    // 权限/开关可能不经过 Bus 就变化：每秒对账一次悬浮窗显隐
                    overlay.update(snap)
                    if (now - lastNotifyAt >= NOTIFY_TEXT_INTERVAL_MS) {
                        updateForegroundNotification(snap)
                        lastNotifyAt = now
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "loop tick failed: ${t.javaClass.simpleName}")
            }
            delay(LOOP_TICK_MS)
        }
    }

    // ------------------------------------------------------------ 快照分发 / 确认跃迁

    private fun dispatchSnapshot(snapshot: OtaStateSnapshot) {
        if (destroyed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { if (!destroyed) handleSnapshot(snapshot) }
            return
        }
        handleSnapshot(snapshot)
    }

    private fun handleSnapshot(snapshot: OtaStateSnapshot) {
        if (destroyed) return
        try {
            val key = snapshot.celebrationKey
            val prevKey = knownConfirmedKey
            val newlyConfirmed = key != null && key != prevKey
            knownConfirmedKey = key

            // 悬浮窗先行：一旦确认立即切蓝闪
            overlay.update(snapshot)
            if (newlyConfirmed) {
                vibrateConfirmed()
                notifyConfirmed(snapshot)
            }
            updateForegroundNotification(snapshot)
        } catch (t: Throwable) {
            Log.w(TAG, "handleSnapshot failed: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------ 通知 / 震动

    private fun createNotificationChannels() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val watch = NotificationChannel(
                CHANNEL_WATCH,
                getString(R.string.car_channel_watch),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.car_channel_watch_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val confirm = NotificationChannel(
                CHANNEL_CONFIRM,
                getString(R.string.car_channel_confirm),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = getString(R.string.car_channel_confirm_desc)
                enableVibration(false) // 震动由 VibrationEffect 手动控制，避免重复
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(true)
            }
            nm.createNotificationChannel(watch)
            nm.createNotificationChannel(confirm)
        } catch (t: Throwable) {
            Log.w(TAG, "create channels failed: ${t.javaClass.simpleName}")
        }
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, CarDashboardActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        return PendingIntent.getActivity(
            this,
            1001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun startForegroundCompat(snapshot: OtaStateSnapshot?): Boolean {
        try {
            val notif = buildForegroundNotification(snapshot)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID_FG,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                // API 26–33：两参 startForeground 使用 Manifest 声明的类型（旧系统忽略 specialUse 位）
                startForeground(NOTIF_ID_FG, notif)
            }
            return true
        } catch (t: Throwable) {
            // 无权限/类型不合法时不要触发「5 秒内未进入前台」崩溃：退出服务即可。
            Log.e(TAG, "startForeground failed: ${t.javaClass.simpleName}")
            stopSelf()
            return false
        }
    }

    private fun buildForegroundNotification(snapshot: OtaStateSnapshot?): Notification {
        val now = System.currentTimeMillis()
        val eval = snapshot?.let { evalAt(it, now) }
        val confirmed = snapshot?.let { it.confirmedRecord != null || eval?.phase == WaitPhase.CONFIRMED } == true
        val interval = store.refreshIntervalSeconds.coerceAtLeast(30)
        val text: String = when {
            confirmed -> getString(R.string.car_notif_watch_confirmed, versionText(snapshot))
            !store.autoRefresh -> getString(R.string.car_notif_watch_auto_off)
            eval == null -> getString(R.string.car_notif_watch_scan)
            eval.phase == WaitPhase.WINDOW_OPEN -> getString(
                R.string.car_notif_watch_window,
                compactCountdown(eval.elapsedSincePlanMillis),
                interval,
            )
            else -> getString(
                R.string.car_notif_watch_waiting,
                compactCountdown(eval.remainingMillis),
                interval,
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_WATCH)
            .setSmallIcon(R.drawable.car_ic_notification)
            .setContentTitle(getString(R.string.car_notif_watch_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateForegroundNotification(snapshot: OtaStateSnapshot) {
        if (destroyed) return
        if (!PermissionUtil.canPostNotifications(this)) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID_FG, buildForegroundNotification(snapshot))
        } catch (t: Throwable) {
            Log.w(TAG, "update fg notification failed: ${t.javaClass.simpleName}")
        }
    }

    private fun notifyConfirmed(snapshot: OtaStateSnapshot) {
        if (!PermissionUtil.canPostNotifications(this)) return
        try {
            val version = versionText(snapshot)
            val text = getString(R.string.car_notif_confirmed_text, version)
            val notif = NotificationCompat.Builder(this, CHANNEL_CONFIRM)
                .setSmallIcon(R.drawable.car_ic_notification)
                .setContentTitle(getString(R.string.car_notif_confirmed_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent())
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .build()
            NotificationManagerCompat.from(this).notify(NOTIF_ID_CONFIRM, notif)
        } catch (t: Throwable) {
            Log.w(TAG, "confirm notification failed: ${t.javaClass.simpleName}")
        }
    }

    private fun vibrateConfirmed() {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                // 「难道说！！！」式三连震：短-短-长
                val pattern = longArrayOf(0L, 220L, 90L, 220L, 90L, 420L)
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "vibrate failed: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------ 小工具（只做展示格式化，不做规则判定）

    private fun evalAt(snapshot: OtaStateSnapshot, now: Long): OtaEvaluation? {
        val model = snapshot.model ?: return null
        return OtaEvaluator.evaluate(snapshot.confirmedRecord ?: snapshot.record, model, now)
    }

    private fun versionText(snapshot: OtaStateSnapshot?): String {
        val record = snapshot?.confirmedRecord ?: snapshot?.record
        val version = record?.version?.trim().orEmpty()
        return version.ifEmpty { getString(R.string.car_new_version_fallback) }
    }

    private fun compactCountdown(totalMillis: Long): String {
        val secs = totalMillis.coerceAtLeast(0L) / 1000L
        val days = secs / 86400L
        val hours = (secs % 86400L) / 3600L
        val minutes = (secs % 3600L) / 60L
        val seconds = secs % 60L
        val dayText = getString(R.string.car_overlay_days, String.format(Locale.US, "%02d", days))
        return "$dayText " + getString(
            R.string.car_overlay_hms,
            String.format(Locale.US, "%02d", hours),
            String.format(Locale.US, "%02d", minutes),
            String.format(Locale.US, "%02d", seconds),
        )
    }

    companion object {
        private const val TAG = "OtaMonitorService"

        /** 进程内运行标志：MonitorController / Dashboard 读它避免重复轮询与重复 addView。 */
        @Volatile
        var isRunning: Boolean = false
            private set

        private const val CHANNEL_WATCH = "car_watch"
        private const val CHANNEL_CONFIRM = "car_confirm"
        private const val NOTIF_ID_FG = 4101
        private const val NOTIF_ID_CONFIRM = 4102
        private const val LOOP_TICK_MS = 1000L
        private const val NOTIFY_TEXT_INTERVAL_MS = 10_000L
    }
}
