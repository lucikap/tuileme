package com.androidlab.tuileme.data

/**
 * 车辆品牌（用于车型目录分组与官方 OTA 接口域名选择）。
 *
 * 域名映射不放在枚举构造参数里，保持契约签名 `enum class Brand(val label: String)` 不变；
 * 映射见 `OtaApi.kt` 的 `endpointFor(brand)`。
 */
enum class Brand(val label: String) {
    DYNASTY("王朝网"),
    OCEAN("海洋网"),
    DENZA("腾势"),
    FANGCHENGBAO("方程豹"),
}
