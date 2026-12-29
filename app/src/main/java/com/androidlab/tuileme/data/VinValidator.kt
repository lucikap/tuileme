package com.androidlab.tuileme.data

import java.util.Locale

/**
 * VIN 规范化、校验与脱敏。
 *
 * VIN 只在本地与官方查询接口之间使用；日志/UI 默认展示 [mask] 之后的脱敏串。
 */
object VinValidator {

    /** 合法 VIN：17 位大写字母或数字（不含 I/O/Q 的额外限制不在此处收紧，官方接口自会校验）。 */
    private val VIN_REGEX = Regex("^[A-Z0-9]{17}$")

    /** 去掉首尾空白并转大写（Locale.ROOT，避免土耳其语 i 问题）。 */
    fun normalize(raw: String): String = raw.trim().uppercase(Locale.ROOT)

    /** 规范化后是否恰好 17 位 A-Z / 0-9。 */
    fun isValid(raw: String): Boolean = VIN_REGEX.matches(normalize(raw))

    /**
     * 脱敏：前 5 位 + 中间圆点 + 后 4 位。
     * 例：合成示例 `LC0TEST0000000001` → `LC0TE••••••••0001`（5 + 8 个 `•` + 4 = 17）。
     * 对长度不足 17 的输入也做保守遮盖，绝不原样返回整串。
     */
    fun mask(vin: String): String {
        val n = normalize(vin)
        return when {
            n.isEmpty() -> ""
            n.length <= 4 -> "•".repeat(n.length)
            n.length < 9 -> n.take(2) + "•".repeat(n.length - 4) + n.takeLast(2)
            else -> n.take(5) + "•".repeat(n.length - 9) + n.takeLast(4)
        }
    }
}
