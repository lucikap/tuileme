package com.androidlab.tuileme.data

import android.content.Context
import android.content.SharedPreferences

/** 文件内持久化命名空间（SharedPreferences 文件名）。 */
private const val STORE_PREFS_NAME = "tuileme_store"

/**
 * 极薄的键值存储抽象：生产实现是 SharedPreferences；JVM 单测可注入内存实现，
 * 从而对 `AppStore` / `OtaRepository` 的状态机做纯 JVM 单测（不依赖 Robolectric / 真机）。
 */
internal interface KeyValueStore {
    fun getString(key: String, defaultValue: String?): String?
    fun getInt(key: String, defaultValue: Int): Int
    fun getLong(key: String, defaultValue: Long): Long
    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    /** 一次写入（同一批次原子 apply；value 为 null 的 putString 等价于 remove）。 */
    fun write(block: KeyValueWriter.() -> Unit)
}

internal interface KeyValueWriter {
    fun putString(key: String, value: String?)
    fun putInt(key: String, value: Int)
    fun putLong(key: String, value: Long)
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

/** 生产实现：SharedPreferences（`tuileme_store`，MODE_PRIVATE），批量写入单次 `edit().apply()`。 */
private class SharedPrefsKeyValueStore(context: Context) : KeyValueStore {

    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(STORE_PREFS_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String, defaultValue: String?): String? = prefs.getString(key, defaultValue)

    override fun getInt(key: String, defaultValue: Int): Int = prefs.getInt(key, defaultValue)

    override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)

    override fun write(block: KeyValueWriter.() -> Unit) {
        val editor = prefs.edit()
        val writer = object : KeyValueWriter {
            override fun putString(key: String, value: String?) {
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }

            override fun putInt(key: String, value: Int) {
                editor.putInt(key, value)
            }

            override fun putLong(key: String, value: Long) {
                editor.putLong(key, value)
            }

            override fun putBoolean(key: String, value: Boolean) {
                editor.putBoolean(key, value)
            }

            override fun remove(key: String) {
                editor.remove(key)
            }
        }
        writer.block()
        editor.apply()
    }
}

/**
 * 应用本地状态（SharedPreferences + org.json；不引入额外依赖）。
 *
 * 契约字段：协议、车辆档案、自动查询/刷新周期、减少动效、车机悬浮窗/自启动、
 * 庆祝去重 key、车机引导已读。OTA 缓存/确认态/计数等内部字段也统一存在本文件里，
 * 由 [OtaRepository] 读写，UI 不要直接改（除契约明确提供的属性外）。
 *
 * 所有 setter 使用 `apply()`：内存值立即生效，磁盘异步落盘。
 */
class AppStore internal constructor(private val store: KeyValueStore) {

    /** 生产入口：SharedPreferences 实现。 */
    constructor(context: Context) : this(SharedPrefsKeyValueStore(context))

    companion object {
        /** 当前协议版本；[hasAcceptedAgreement] 要求本地记录版本 >= 本值。 */
        const val AGREEMENT_VERSION = 1

        /** 设置页允许的刷新周期（秒）；默认 60。 */
        val REFRESH_INTERVAL_OPTIONS: List<Int> = listOf(30, 60, 180, 300)

        private const val KEY_AGREEMENT_VERSION = "agreement_version"
        private const val KEY_AGREEMENT_ACCEPTED_AT = "agreement_accepted_at"

        private const val KEY_VIN = "profile_vin"
        private const val KEY_MODEL_ID = "profile_model_id"
        private const val KEY_BOUND_AT = "profile_bound_at"

        private const val KEY_AUTO_REFRESH = "auto_refresh"
        private const val KEY_REFRESH_INTERVAL_SECONDS = "refresh_interval_seconds"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_AUTO_START_ENABLED = "auto_start_enabled"
        private const val KEY_LAST_CELEBRATED_KEY = "last_celebrated_key"
        private const val KEY_CAR_SETUP_SEEN = "car_setup_seen"

        private const val KEY_RECORD_JSON = "ota_record_json"
        private const val KEY_CONFIRMED_RECORD_JSON = "ota_confirmed_record_json"
        private const val KEY_LAST_QUERY_AT = "ota_last_query_at_millis"
        private const val KEY_QUERY_COUNT = "ota_query_count"
        private const val KEY_LAST_ERROR = "ota_last_error"
    }

    // ------------------------------------------------------------ 协议

    /** 是否已同意当前版本协议。 */
    fun hasAcceptedAgreement(): Boolean = store.getInt(KEY_AGREEMENT_VERSION, 0) >= AGREEMENT_VERSION

    /** 记录同意协议（版本 + 时刻）。 */
    fun acceptAgreement(nowMillis: Long = System.currentTimeMillis()) {
        store.write {
            putInt(KEY_AGREEMENT_VERSION, AGREEMENT_VERSION)
            putLong(KEY_AGREEMENT_ACCEPTED_AT, nowMillis)
        }
    }

    /** 同意协议的时刻；未同意为 0。 */
    val agreementAcceptedAtMillis: Long
        get() = store.getLong(KEY_AGREEMENT_ACCEPTED_AT, 0L)

    // ------------------------------------------------------------ 车辆档案

    /** 当前绑定车辆；未绑定返回 null。 */
    fun getProfile(): VehicleProfile? {
        val vin = store.getString(KEY_VIN, null).orEmpty()
        val modelId = store.getString(KEY_MODEL_ID, null).orEmpty()
        if (vin.isEmpty() || modelId.isEmpty()) return null
        return VehicleProfile(
            vin = vin,
            modelId = modelId,
            boundAtMillis = store.getLong(KEY_BOUND_AT, 0L),
        )
    }

    // ------------------------------------------------------------ 设置项

    /** 自动查询开关，默认 true。 */
    var autoRefresh: Boolean
        get() = store.getBoolean(KEY_AUTO_REFRESH, true)
        set(value) {
            store.write { putBoolean(KEY_AUTO_REFRESH, value) }
        }

    /**
     * 自动查询周期（秒），默认 60。
     * 仅允许 [REFRESH_INTERVAL_OPTIONS]（30/60/180/300）；写入其他值会被忽略（保留旧值）。
     */
    var refreshIntervalSeconds: Int
        get() = store.getInt(KEY_REFRESH_INTERVAL_SECONDS, 60).let { stored ->
            if (stored in REFRESH_INTERVAL_OPTIONS) stored else 60
        }
        set(value) {
            if (value in REFRESH_INTERVAL_OPTIONS) {
                store.write { putInt(KEY_REFRESH_INTERVAL_SECONDS, value) }
            }
        }

    /** 减少动效，默认 false。 */
    var reduceMotion: Boolean
        get() = store.getBoolean(KEY_REDUCE_MOTION, false)
        set(value) {
            store.write { putBoolean(KEY_REDUCE_MOTION, value) }
        }

    /** 车机悬浮窗开关，默认 false（仅车机使用）。 */
    var overlayEnabled: Boolean
        get() = store.getBoolean(KEY_OVERLAY_ENABLED, false)
        set(value) {
            store.write { putBoolean(KEY_OVERLAY_ENABLED, value) }
        }

    /** 车机开机自启动开关，默认 false（仅车机使用）。 */
    var autoStartEnabled: Boolean
        get() = store.getBoolean(KEY_AUTO_START_ENABLED, false)
        set(value) {
            store.write { putBoolean(KEY_AUTO_START_ENABLED, value) }
        }

    /** 最近一次已弹过祝贺的 key，默认 null；用于避免同一次确认反复弹祝贺。 */
    var lastCelebratedKey: String?
        get() = store.getString(KEY_LAST_CELEBRATED_KEY, null)
        set(value) {
            store.write {
                if (value == null) remove(KEY_LAST_CELEBRATED_KEY) else putString(KEY_LAST_CELEBRATED_KEY, value)
            }
        }

    /** 车机首次引导是否已看过，默认 false。 */
    var carSetupSeen: Boolean
        get() = store.getBoolean(KEY_CAR_SETUP_SEEN, false)
        set(value) {
            store.write { putBoolean(KEY_CAR_SETUP_SEEN, value) }
        }

    // ------------------------------------------------------------ OTA 状态（Repository 内部使用）

    internal fun readOtaState(): StoredOtaState = StoredOtaState(
        record = OtaRecordCodec.decode(store.getString(KEY_RECORD_JSON, null)),
        confirmedRecord = OtaRecordCodec.decode(store.getString(KEY_CONFIRMED_RECORD_JSON, null)),
        lastQueryAtMillis = store.getLong(KEY_LAST_QUERY_AT, 0L),
        queryCount = store.getInt(KEY_QUERY_COUNT, 0),
        lastError = store.getString(KEY_LAST_ERROR, null),
    )

    internal fun writeOtaState(state: StoredOtaState) {
        store.write {
            if (state.record == null) remove(KEY_RECORD_JSON)
            else putString(KEY_RECORD_JSON, OtaRecordCodec.encode(state.record))
            if (state.confirmedRecord == null) remove(KEY_CONFIRMED_RECORD_JSON)
            else putString(KEY_CONFIRMED_RECORD_JSON, OtaRecordCodec.encode(state.confirmedRecord))
            putLong(KEY_LAST_QUERY_AT, state.lastQueryAtMillis)
            putInt(KEY_QUERY_COUNT, state.queryCount)
            if (state.lastError == null) remove(KEY_LAST_ERROR) else putString(KEY_LAST_ERROR, state.lastError)
        }
    }

    internal fun writeProfile(profile: VehicleProfile?) {
        store.write {
            if (profile == null) {
                remove(KEY_VIN)
                remove(KEY_MODEL_ID)
                remove(KEY_BOUND_AT)
            } else {
                putString(KEY_VIN, profile.vin)
                putString(KEY_MODEL_ID, profile.modelId)
                putLong(KEY_BOUND_AT, profile.boundAtMillis)
            }
        }
    }
}

/**
 * SharedPreferences 中持久化的 OTA 状态（record/confirmed/计数/错误）。
 * 与车辆档案绑定：切换车辆或解绑时清空；粘性确认只会在切换车辆/解绑/debugReset 时清除。
 */
internal data class StoredOtaState(
    val record: OtaRecord? = null,
    val confirmedRecord: OtaRecord? = null,
    val lastQueryAtMillis: Long = 0L,
    val queryCount: Int = 0,
    val lastError: String? = null,
) {
    companion object {
        val EMPTY = StoredOtaState()
    }
}
