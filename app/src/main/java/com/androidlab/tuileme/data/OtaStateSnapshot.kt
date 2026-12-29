package com.androidlab.tuileme.data

/**
 * 某一时刻的 OTA 状态只读快照（由 [OtaRepository.snapshot] 按传入的 now 实时重算 evaluation）。
 *
 * @property profile 当前绑定车辆；未绑定为 null。
 * @property model 当前车型；未绑定或车型 id 不在目录中为 null。
 * @property batch 当前批次；无 model 时为 null。
 * @property evaluation 以 `confirmedRecord ?: record` 为准实时重算；无 profile/model 时为 null。
 * @property record 最近一次成功返回的记录（可能是旧版本/无更新/日期不明）。
 * @property confirmedRecord 已确认的新版本（粘性：切换车辆/解绑/debugReset 才清空）。
 * @property lastQueryAtMillis 最近一次 fetchLatest 尝试结束的时刻；从未查询为 0。
 * @property queryCount 当前车辆累计 fetchLatest 次数（成功失败都算；切换车辆/解绑归零）。
 * @property lastError 最近一次 fetchLatest 失败的错误文案；成功后清空。
 * @property celebrationKey 仅已确认时非空；由 `OtaEvaluator.confirmKey(profile, model, confirmedRecord)` 生成。
 */
data class OtaStateSnapshot(
    val profile: VehicleProfile?,
    val model: VehicleModel?,
    val batch: Batch?,
    val evaluation: OtaEvaluation?,
    val record: OtaRecord?,
    val confirmedRecord: OtaRecord?,
    val lastQueryAtMillis: Long,
    val queryCount: Int,
    val lastError: String?,
    val celebrationKey: String?,
)

/** `fetchLatest()` 的结果；两种情况都携带最新快照，UI 可直接渲染。 */
sealed class FetchResult {
    /** 官方请求成功（含 has_update=false / 旧版本 / 粘性确认后的再次成功）。 */
    data class Success(val snapshot: OtaStateSnapshot, val newlyConfirmed: Boolean) : FetchResult()

    /** 请求失败（网络/HTTP/业务错误）；已有 record 与粘性确认保持不变。 */
    data class Failure(val snapshot: OtaStateSnapshot, val message: String) : FetchResult()
}
