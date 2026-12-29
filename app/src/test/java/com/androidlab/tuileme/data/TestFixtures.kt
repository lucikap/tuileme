package com.androidlab.tuileme.data

import java.time.LocalDateTime
import java.time.ZoneId

/** 单测共享夹具（真实测试 VIN 的官方返回样例，2026-12-29 实测）。 */
internal object TestFixtures {

    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 契约里的测试 VIN（官方当前返回旧版本 V1.4.0 @ 2026-10-19）。 */
    const val TEST_VIN = "LC0TEST0000000001"

    /** 真实的「无更新」VIN（00000000000000000 / LC0TEST0000000002 均返回 has_update=false）。 */
    const val NO_UPDATE_VIN = "LC0TEST0000000002"

    fun shanghai(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
        second: Int = 0,
    ): Long = LocalDateTime.of(year, month, day, hour, minute, second).atZone(ZONE).toInstant().toEpochMilli()

    val NOW: Long = shanghai(2026, 12, 29, 12, 0, 0)

    // 三批各取一款代表车型。
    val MODEL_BATCH1: VehicleModel = VehicleCatalog.byId("dynasty_han")!!
    val MODEL_BATCH2: VehicleModel = VehicleCatalog.byId("ocean_seal06_dm")!!
    val MODEL_BATCH3: VehicleModel = VehicleCatalog.byId("denza_d9")!!

    const val ENCRYPT_OK_JSON =
        """{"ret":200,"data":{"code":0,"msg":"success","data":{"encryptData":"header.payload.sig"}},"msg":"","request_id":"req-token"}"""

    /** 2026-12-29 实测：测试 VIN 返回旧版本 V1.4.0 @ 2026-10-19。 */
    const val OLD_VERSION_JSON =
        """{"ret":200,"data":{"brand":"byd","vin":"LC0TEST0000000001","has_update":true,"title":"您的车辆可升级OTA","content":"本次车辆升级版本：V1.4.0","content_one":"预估推送时间：2026年10月19日,开始分批推送","version":"V1.4.0","push_time":"2026-10-19 00:00:00"},"msg":"","request_id":"req-old"}"""

    /** 2026-12-29 实测：无更新返回。 */
    const val NO_UPDATE_JSON =
        """{"ret":200,"data":{"has_update":false,"title":"车辆不在本次升级范围","content":"系统数据同步存在延迟，可持续关注官方OTA升级通知","version":"","push_time":""},"msg":"","request_id":"req-none"}"""

    fun oldVersionRecord(): OtaRecord = OtaRecord(
        hasUpdate = true,
        version = "V1.4.0",
        pushTimeRaw = "2026-10-19 00:00:00",
        pushTimeMillis = shanghai(2026, 10, 19),
        title = "您的车辆可升级OTA",
        content = "本次车辆升级版本：V1.4.0",
        contentOne = "预估推送时间：2026年10月19日,开始分批推送",
        brand = "byd",
        vin = TEST_VIN,
    )

    fun noUpdateRecord(): OtaRecord = OtaRecord(
        hasUpdate = false,
        title = "车辆不在本次升级范围",
        content = "系统数据同步存在延迟，可持续关注官方OTA升级通知",
    )

    fun recordWithPush(
        pushTimeRaw: String,
        version: String = "V1.5.0",
        hasUpdate: Boolean = true,
    ): OtaRecord = OtaRecord(
        hasUpdate = hasUpdate,
        version = version,
        pushTimeRaw = pushTimeRaw,
        pushTimeMillis = OtaEvaluator.parsePushTime(pushTimeRaw),
        title = "您的车辆可升级OTA",
        content = "本次车辆升级版本：$version",
        contentOne = "预估推送时间：$pushTimeRaw,开始分批推送",
        brand = "byd",
        vin = TEST_VIN,
    )

    /**
     * 精确到毫秒的推送记录（用于验证 10 天窗口的毫秒边界，如 planAt - 10 天 + 1ms）。
     * `pushTimeRaw` 只做展示（秒精度），确认判定优先使用 `pushTimeMillis`。
     */
    fun recordAt(
        pushAtMillis: Long,
        version: String = "V1.5.0",
        hasUpdate: Boolean = true,
    ): OtaRecord = OtaRecord(
        hasUpdate = hasUpdate,
        version = version,
        pushTimeRaw = OtaEvaluator.formatPushTime(pushAtMillis),
        pushTimeMillis = pushAtMillis,
        title = "您的车辆可升级OTA",
        content = "本次车辆升级版本：$version",
        contentOne = "预估推送时间：${OtaEvaluator.formatPushTime(pushAtMillis)},开始分批推送",
        brand = "byd",
        vin = TEST_VIN,
    )
}
