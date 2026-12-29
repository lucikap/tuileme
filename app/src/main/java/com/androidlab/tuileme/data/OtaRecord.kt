package com.androidlab.tuileme.data

import org.json.JSONObject

/**
 * 一次官方 OTA 查询返回的展示记录（最近一次成功返回的内容）。
 *
 * 字段与官方 `Customer.SanFang.getOtaUpdateInfo` 的 `data` 一一对应：
 * `has_update / version / push_time / title / content / content_one / brand / vin`。
 * `pushTimeMillis` 是按 Asia/Shanghai 解析 `push_time` 的结果，无法解析时为 null。
 */
data class OtaRecord(
    val hasUpdate: Boolean,
    val version: String = "",
    val pushTimeRaw: String = "",
    val pushTimeMillis: Long? = null,
    val title: String = "",
    val content: String = "",
    val contentOne: String = "",
    val brand: String = "",
    val vin: String = "",
)

/**
 * OtaRecord 的 JSON 编解码（SharedPreferences 持久化用）。
 * 内部使用 org.json（Android 框架自带；JVM 单测由 org.json 测试依赖提供）。
 */
internal object OtaRecordCodec {

    fun encode(record: OtaRecord): String {
        val json = JSONObject()
        json.put("hasUpdate", record.hasUpdate)
        json.put("version", record.version)
        json.put("pushTimeRaw", record.pushTimeRaw)
        json.put("pushTimeMillis", record.pushTimeMillis ?: JSONObject.NULL)
        json.put("title", record.title)
        json.put("content", record.content)
        json.put("contentOne", record.contentOne)
        json.put("brand", record.brand)
        json.put("vin", record.vin)
        return json.toString()
    }

    /** 解析失败/为空时返回 null（损坏的缓存按「没有记录」处理，不让应用崩溃）。 */
    fun decode(raw: String?): OtaRecord? {
        if (raw.isNullOrBlank()) return null
        return try {
            val json = JSONObject(raw)
            OtaRecord(
                hasUpdate = json.optBoolean("hasUpdate", false),
                version = json.optString("version", ""),
                pushTimeRaw = json.optString("pushTimeRaw", ""),
                pushTimeMillis = if (json.isNull("pushTimeMillis")) null else json.optLong("pushTimeMillis"),
                title = json.optString("title", ""),
                content = json.optString("content", ""),
                contentOne = json.optString("contentOne", ""),
                brand = json.optString("brand", ""),
                vin = json.optString("vin", ""),
            )
        } catch (_: Throwable) {
            null
        }
    }
}
