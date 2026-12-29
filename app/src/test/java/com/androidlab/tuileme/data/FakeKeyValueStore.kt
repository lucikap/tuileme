package com.androidlab.tuileme.data

/**
 * 内存版 KeyValueStore：让 AppStore / OtaRepository 的状态机可以在纯 JVM 上单测
 * （生产实现是 SharedPrefsKeyValueStore，位于 AppStore.kt）。
 */
internal class FakeKeyValueStore : KeyValueStore {

    private val values = mutableMapOf<String, Any>()

    override fun getString(key: String, defaultValue: String?): String? = (values[key] as? String) ?: defaultValue

    override fun getInt(key: String, defaultValue: Int): Int = (values[key] as? Int) ?: defaultValue

    override fun getLong(key: String, defaultValue: Long): Long = (values[key] as? Long) ?: defaultValue

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        (values[key] as? Boolean) ?: defaultValue

    override fun write(block: KeyValueWriter.() -> Unit) {
        val pending = mutableListOf<Pair<String, Any?>>()
        val writer = object : KeyValueWriter {
            override fun putString(key: String, value: String?) {
                pending += key to value
            }

            override fun putInt(key: String, value: Int) {
                pending += key to value
            }

            override fun putLong(key: String, value: Long) {
                pending += key to value
            }

            override fun putBoolean(key: String, value: Boolean) {
                pending += key to value
            }

            override fun remove(key: String) {
                pending += key to null
            }
        }
        writer.block()
        for ((key, value) in pending) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    /** 便于断言持久化内容（不参与生产逻辑）。 */
    fun rawValues(): Map<String, Any> = values.toMap()
}
