package com.androidlab.tuileme.data

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * OTA 状态变更总线：Repository 每次状态变化后广播最新快照。
 *
 * 保证 listener 在主线程被回调：
 * - 已在主线程：直接回调；
 * - 后台线程（如 fetchLatest 的 IO）：post 到主线程 Handler；
 * - 无 Looper 的环境（纯 JVM 单测）：同步回调；单个 listener 抛异常不影响其他 listener。
 *
 * 注意：register 不会立即补发当前快照，UI 注册后请自行 `repo.snapshot()` 初始化。
 */
object OtaStateBus {

    private const val TAG = "OtaStateBus"

    private val listeners = CopyOnWriteArrayList<(OtaStateSnapshot) -> Unit>()

    /** 注册监听（重复注册同一 listener 引用不会重复回调）。 */
    fun register(listener: (OtaStateSnapshot) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    /** 注销监听。 */
    fun unregister(listener: (OtaStateSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * 广播快照（core 内部使用；也可供需要主动触发刷新的模块调用）。
     * 线程安全：监听列表是 CopyOnWriteArrayList，派发时遍历快照副本。
     */
    fun publish(snapshot: OtaStateSnapshot) {
        if (listeners.isEmpty()) return
        val mainLooper: Looper? = try {
            Looper.getMainLooper()
        } catch (_: Throwable) {
            // 纯 JVM 单测（android.jar stub）环境：没有 Looper
            null
        }
        if (mainLooper == null) {
            dispatch(listeners.toList(), snapshot)
            return
        }
        if (Looper.myLooper() === mainLooper) {
            dispatch(listeners.toList(), snapshot)
        } else {
            Handler(mainLooper).post { dispatch(listeners.toList(), snapshot) }
        }
    }

    private fun dispatch(targets: List<(OtaStateSnapshot) -> Unit>, snapshot: OtaStateSnapshot) {
        for (listener in targets) {
            try {
                listener(snapshot)
            } catch (t: Throwable) {
                try {
                    Log.e(TAG, "OtaStateBus listener failed", t)
                } catch (_: Throwable) {
                    // JVM 单测环境没有 android.util.Log，忽略日志失败
                }
            }
        }
    }
}
