package com.androidlab.tuileme.data

import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * 等待阶段。
 *
 * 说明：按 CORE_CONTRACT §3 的 phase 规则，[OtaEvaluator.evaluate] 在 `record == null`
 * （尚未查询/重置后）时按时间返回 [WAITING] 或 [WINDOW_OPEN]，不会返回 [NO_QUERY]；
 * [NO_QUERY] 保留给 UI 在 `snapshot.evaluation == null`（尚未绑定车辆/车型）时使用。
 */
enum class WaitPhase { NO_QUERY, WAITING, WINDOW_OPEN, CONFIRMED }

/**
 * 某一时刻对 OTA 状态的判定结果。全部字段由「record + 车型 + now」纯函数推导，不持久化。
 *
 * @property remainingMillis `max(0, planAt - now)`：距计划开闸还剩多久。
 * @property elapsedSincePlanMillis `max(0, now - planAt)`：开闸后已过多久。
 * @property progressPercent 0..100；未确认最多 99.0，确认后 100.0。
 * @property hasOldUpdate `has_update=true` 且 `push_time <= planAt - 10 天`：旧版本，不算推送。
 * @property hasUnverifiableUpdate `has_update=true` 但 `push_time` 缺失/无法解析：保守算没推。
 * @property confirmed 本条 record 是否满足确认规则
 *   （`has_update && pushTime != null && pushTime > planAt - 10 天`）。
 */
data class OtaEvaluation(
    val phase: WaitPhase,
    val planAtMillis: Long,
    val nowMillis: Long,
    val remainingMillis: Long,
    val elapsedSincePlanMillis: Long,
    val progressPercent: Float,
    val hasOldUpdate: Boolean,
    val hasUnverifiableUpdate: Boolean,
    val version: String,
    val pushTimeRaw: String,
    val confirmed: Boolean,
)

/**
 * OTA 判定/进度/庆祝 key 的唯一规则实现（纯 JVM，不依赖 Android）。
 *
 * 关键规则（第二轮）：
 * - 新版本确认：`record.hasUpdate && pushTime != null && pushTime > planAtMillis - 10 天`。
 *   即计划日前不足 10 天（含提前 9 天 23:59:59.999）的提前推送、计划日当天 00:00:00
 *   （Asia/Shanghai）及以后，均视为刚推送的新版本；提前恰好 10 天或更早的记录仍为旧版本，
 *   不确认、不庆祝。
 * - 进度：确认 100；未确认但已到窗口 99；窗口前按活动起点到计划时刻线性映射到 0..99。
 *   仅 planAt 改变导致第二/三批进度变化，公式本身不变。
 * - 第一批 planAt == CAMPAIGN_START，开闸前 0，开闸后未确认 99。
 */
object OtaEvaluator {

    private val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 提前确认窗口：计划时刻前不足 10 天的提前推送也算新版本。 */
    const val EARLY_WINDOW_DAYS: Int = 10

    /** 提前确认窗口的毫秒数：10 天 = 10 * 24 * 3600 * 1000 = 864,000,000ms。 */
    const val EARLY_WINDOW_MILLIS: Long = 10L * 24L * 3600L * 1000L

    private val DATE_TIME_FORMATTERS: List<DateTimeFormatter> = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"),
    )

    private val DATE_FORMATTERS: List<DateTimeFormatter> = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd"),
        DateTimeFormatter.ofPattern("yyyy年M月d日"),
    )

    private val DEBUG_PUSH_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * 解析官方 `push_time`。支持：
     * `yyyy-MM-dd HH:mm:ss`、`yyyy-MM-dd HH:mm`、`yyyy-MM-dd`、
     * `yyyy年M月d日 HH:mm`、`yyyy年M月d日`、`yyyy/MM/dd HH:mm`；
     * 全部按 Asia/Shanghai 解释。空串/null/乱码 → null。
     */
    fun parsePushTime(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        for (formatter in DATE_TIME_FORMATTERS) {
            try {
                val local = LocalDateTime.parse(text, formatter)
                return local.atZone(ZONE).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                // 尝试下一种格式
            }
        }
        for (formatter in DATE_FORMATTERS) {
            try {
                val localDate = LocalDate.parse(text, formatter)
                return localDate.atStartOfDay(ZONE).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                // 尝试下一种格式
            }
        }
        return null
    }

    /** 把毫秒时间戳格式化为 Asia/Shanghai 的 `yyyy-MM-dd HH:mm:ss`（debug 模拟/展示用）。 */
    internal fun formatPushTime(millis: Long): String =
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), ZONE).format(DEBUG_PUSH_TIME_FORMATTER)

    /**
     * 纯判定：只看 record 自身是否满足确认规则，不感知 sticky confirmedRecord。
     *
     * Repository/UI 传入 `confirmedRecord ?: record` 即可得到展示所需判定：
     * - 无 record（未查询/已重置）：按时间返回 WAITING 或 WINDOW_OPEN（不是 NO_QUERY）。
     * - `has_update=true` 且 `pushTime > planAt - 10 天` → confirmed=true（含提前不足 10 天的推送）。
     * - `has_update=true` 且 `pushTime <= planAt - 10 天` → hasOldUpdate=true、confirmed=false，绝不 CONFIRMED。
     * - `has_update=true` 但 pushTime 缺失/无法解析 → hasUnverifiableUpdate=true、confirmed=false。
     * - `has_update=false` → 永不确认。
     */
    fun evaluate(record: OtaRecord?, model: VehicleModel, nowMillis: Long): OtaEvaluation {
        val planAt = model.batch.planAtMillis
        val hasUpdate = record?.hasUpdate == true
        val pushAt = effectivePushTime(record)
        // 严格大于：提前恰好 10 天（planAt - 10 天整）及更早仍为旧版本；+1ms 起确认。
        val confirmed = hasUpdate && pushAt != null && pushAt > planAt - EARLY_WINDOW_MILLIS
        val hasOldUpdate = hasUpdate && pushAt != null && !confirmed
        val hasUnverifiableUpdate = hasUpdate && pushAt == null
        val phase = when {
            confirmed -> WaitPhase.CONFIRMED
            nowMillis < planAt -> WaitPhase.WAITING
            else -> WaitPhase.WINDOW_OPEN
        }
        return OtaEvaluation(
            phase = phase,
            planAtMillis = planAt,
            nowMillis = nowMillis,
            remainingMillis = (planAt - nowMillis).coerceAtLeast(0L),
            elapsedSincePlanMillis = (nowMillis - planAt).coerceAtLeast(0L),
            progressPercent = progressPercent(planAt, nowMillis, confirmed),
            hasOldUpdate = hasOldUpdate,
            hasUnverifiableUpdate = hasUnverifiableUpdate,
            version = record?.version.orEmpty(),
            pushTimeRaw = record?.pushTimeRaw.orEmpty(),
            confirmed = confirmed,
        )
    }

    /**
     * 进度条百分比：
     * - 已确认 → 100f；
     * - 未确认且 `now >= planAt` → 99f（99% 封顶，剩下 1% 留给官方确认）；
     * - 否则 `(now - CAMPAIGN_START) / (planAt - CAMPAIGN_START)` 限制到 0..1 后 ×99f；
     *   第一批 `planAt == CAMPAIGN_START`，开闸前按 0。
     */
    fun progressPercent(planAtMillis: Long, nowMillis: Long, confirmed: Boolean): Float {
        if (confirmed) return 100f
        if (nowMillis >= planAtMillis) return 99f
        val start = Batch.CAMPAIGN_START_MILLIS
        val span = planAtMillis - start
        if (span <= 0L) return 0f
        val fraction = ((nowMillis - start).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
        return (fraction * 99.0).toFloat().coerceIn(0f, 99f)
    }

    /**
     * 庆祝 key：由 VIN + 车型 + 批次 + 版本 + 推送时间稳定哈希得到。
     *
     * 传入的应是 `confirmedRecord`：仅当 record 非空且满足确认规则
     * （`has_update && pushTime != null && pushTime > planAt - 10 天`）时返回非空 key；
     * 旧版本（提前恰好 10 天或更早）/日期不明/无更新一律 null。
     * 返回格式 `"ota-" + sha256(...).take(32)`，不含明文 VIN。
     */
    fun confirmKey(profile: VehicleProfile, model: VehicleModel, record: OtaRecord?): String? {
        if (record == null || !record.hasUpdate) return null
        val pushAt = effectivePushTime(record) ?: return null
        if (pushAt <= model.batch.planAtMillis - EARLY_WINDOW_MILLIS) return null
        val material = buildString {
            append("tuileme-ota-confirm-v1|")
            append(profile.vin).append('|')
            append(model.id).append('|')
            append(model.batch.number).append('|')
            append(record.version).append('|')
            append(record.pushTimeRaw).append('|')
            append(record.pushTimeMillis ?: "")
        }
        return "ota-" + sha256Hex(material).take(32)
    }

    /** 有效推送时刻：优先已解析的 pushTimeMillis；否则从 pushTimeRaw 解析。 */
    private fun effectivePushTime(record: OtaRecord?): Long? {
        if (record == null) return null
        return record.pushTimeMillis ?: parsePushTime(record.pushTimeRaw)
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            out.append(HEX[(b.toInt() ushr 4) and 0x0F])
            out.append(HEX[b.toInt() and 0x0F])
        }
        return out.toString()
    }

    private const val HEX = "0123456789abcdef"
}
