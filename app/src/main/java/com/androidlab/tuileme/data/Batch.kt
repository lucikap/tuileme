package com.androidlab.tuileme.data

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * OTA 推送批次及计划时刻。
 *
 * 所有计划时刻都按 Asia/Shanghai 的 00:00:00 计算。
 * 第一批为官方已开启（2026-12-27）；第二、三批按「每月 25 日」估算
 * （2027-01-25 / 2027-02-25），`isEstimated = true`。
 * 估算时刻不是官方公告，UI 必须标注「预计 / 非官方」。
 */
enum class Batch(
    val number: Int,
    val title: String,
    val planAtMillis: Long,
    val dateLabel: String,
    val planText: String,
    val isEstimated: Boolean,
) {
    FIRST(
        number = 1,
        title = "第一批",
        planAtMillis = 1_798_300_800_000L, // 2026-12-27 00:00:00 Asia/Shanghai
        dateLabel = "2026.12.27",
        planText = "已于 2026.12.27 开启",
        isEstimated = false,
    ),
    SECOND(
        number = 2,
        title = "第二批",
        planAtMillis = 1_800_806_400_000L, // 2027-01-25 00:00:00 Asia/Shanghai（按每月 25 日估算）
        dateLabel = "2027.01.25",
        planText = "预计 2027.01.25 开启",
        isEstimated = true,
    ),
    THIRD(
        number = 3,
        title = "第三批",
        planAtMillis = 1_803_484_800_000L, // 2027-02-25 00:00:00 Asia/Shanghai（按每月 25 日估算）
        dateLabel = "2027.02.25",
        planText = "预计 2027.02.25 开启",
        isEstimated = true,
    ),
    ;

    companion object {
        /** 活动开始时刻：2026-12-27 00:00:00 Asia/Shanghai（第一批计划时刻），进度条的起点。 */
        const val CAMPAIGN_START_MILLIS: Long = 1_798_300_800_000L

        private val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

        /** 按批次序号取批次；非法序号返回 null。 */
        fun fromNumber(number: Int): Batch? = entries.firstOrNull { it.number == number }

        /** 全部批次（按第一/二/三批顺序）。 */
        fun all(): List<Batch> = entries.toList()

        /** 计算 Asia/Shanghai 本地时刻对应的 epoch millis（供单测/校验使用）。 */
        internal fun millisOf(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long =
            LocalDateTime.of(year, month, day, hour, minute, second).atZone(ZONE).toInstant().toEpochMilli()
    }
}
