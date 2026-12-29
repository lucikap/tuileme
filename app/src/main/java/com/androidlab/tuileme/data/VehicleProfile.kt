package com.androidlab.tuileme.data

/**
 * 本地绑定的车辆档案（持久化在 SharedPreferences）。
 *
 * @property vin 已规范化的大写 17 位 VIN（[VinValidator.normalize]）。
 * @property modelId [VehicleCatalog] 中的稳定车型 id。
 * @property boundAtMillis 绑定时刻（首次绑定/切换车辆时写入；同一车辆重复绑定不变）。
 */
data class VehicleProfile(
    val vin: String,
    val modelId: String,
    val boundAtMillis: Long,
)
