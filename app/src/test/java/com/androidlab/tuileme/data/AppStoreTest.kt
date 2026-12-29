package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AppStore 契约字段：协议、车辆档案、默认值、刷新周期白名单、持久化。 */
class AppStoreTest {

    private fun newStore(backend: FakeKeyValueStore = FakeKeyValueStore()): Pair<AppStore, FakeKeyValueStore> =
        AppStore(backend) to backend

    @Test
    fun defaults_matchContract() {
        val (store, _) = newStore()
        assertFalse(store.hasAcceptedAgreement())
        assertEquals(0L, store.agreementAcceptedAtMillis)
        assertNull(store.getProfile())

        assertTrue(store.autoRefresh)
        assertEquals(60, store.refreshIntervalSeconds)
        assertFalse(store.reduceMotion)
        assertFalse(store.overlayEnabled)
        assertFalse(store.autoStartEnabled)
        assertNull(store.lastCelebratedKey)
        assertFalse(store.carSetupSeen)
    }

    @Test
    fun agreement_acceptAndPersistAcrossInstances() {
        val backend = FakeKeyValueStore()
        val store1 = AppStore(backend)
        store1.acceptAgreement(nowMillis = 1_234_567L)
        assertTrue(store1.hasAcceptedAgreement())
        assertEquals(1_234_567L, store1.agreementAcceptedAtMillis)

        val store2 = AppStore(backend)
        assertTrue("协议同意状态应持久化", store2.hasAcceptedAgreement())
        assertEquals(1_234_567L, store2.agreementAcceptedAtMillis)

        // 重新同意会更新时刻（同版本幂等）。
        store2.acceptAgreement(2_000_000L)
        assertTrue(store2.hasAcceptedAgreement())
        assertEquals(2_000_000L, store2.agreementAcceptedAtMillis)
    }

    @Test
    fun settings_setAndPersistAcrossInstances() {
        val backend = FakeKeyValueStore()
        val store1 = AppStore(backend)
        store1.autoRefresh = false
        store1.refreshIntervalSeconds = 180
        store1.reduceMotion = true
        store1.overlayEnabled = true
        store1.autoStartEnabled = true
        store1.lastCelebratedKey = "ota-abc"
        store1.carSetupSeen = true
        store1.acceptAgreement(42L)

        val store2 = AppStore(backend)
        assertFalse(store2.autoRefresh)
        assertEquals(180, store2.refreshIntervalSeconds)
        assertTrue(store2.reduceMotion)
        assertTrue(store2.overlayEnabled)
        assertTrue(store2.autoStartEnabled)
        assertEquals("ota-abc", store2.lastCelebratedKey)
        assertTrue(store2.carSetupSeen)
        assertTrue(store2.hasAcceptedAgreement())
        assertEquals(42L, store2.agreementAcceptedAtMillis)
    }

    @Test
    fun refreshIntervalSeconds_onlyAllows30_60_180_300() {
        val (store, _) = newStore()
        assertEquals(60, store.refreshIntervalSeconds)

        for (allowed in listOf(30, 60, 180, 300)) {
            store.refreshIntervalSeconds = allowed
            assertEquals(allowed, store.refreshIntervalSeconds)
        }
        // 非法值被忽略（保留旧值）。
        store.refreshIntervalSeconds = 300
        for (invalid in listOf(0, -1, 10, 31, 45, 59, 61, 120, 179, 181, 299, 301, 600, Int.MAX_VALUE)) {
            store.refreshIntervalSeconds = invalid
            assertEquals("非法周期 $invalid 应被忽略", 300, store.refreshIntervalSeconds)
        }
        assertEquals(listOf(30, 60, 180, 300), AppStore.REFRESH_INTERVAL_OPTIONS)
    }

    @Test
    fun refreshIntervalSeconds_storedGarbageFallsBackTo60() {
        // 即使持久化里被写入了非法值，读取也回退到 60。
        val backend = FakeKeyValueStore()
        backend.write { putInt("refresh_interval_seconds", 45) }
        val store = AppStore(backend)
        assertEquals(60, store.refreshIntervalSeconds)
    }

    @Test
    fun lastCelebratedKey_canBeClearedToNull() {
        val (store, _) = newStore()
        store.lastCelebratedKey = "k1"
        assertEquals("k1", store.lastCelebratedKey)
        store.lastCelebratedKey = null
        assertNull(store.lastCelebratedKey)
    }

    @Test
    fun profile_readWriteAndPartialDataIsNull() {
        val backend = FakeKeyValueStore()
        val store = AppStore(backend)
        assertNull(store.getProfile())

        store.writeProfile(VehicleProfile("LC0TEST0000000001", "ocean_seal06_dm", 999L))
        val profile = store.getProfile()
        assertNotNull(profile)
        assertEquals("LC0TEST0000000001", profile!!.vin)
        assertEquals("ocean_seal06_dm", profile.modelId)
        assertEquals(999L, profile.boundAtMillis)

        // 新实例读到同一档案。
        assertEquals(profile, AppStore(backend).getProfile())

        // 只写了一半的损坏档案 → null，不崩溃。
        val partial = FakeKeyValueStore()
        partial.write { putString("profile_vin", "LC0TEST0000000001") }
        assertNull(AppStore(partial).getProfile())

        store.writeProfile(null)
        assertNull(store.getProfile())
        assertNull(AppStore(backend).getProfile())
    }

    @Test
    fun otaState_readWriteRoundTrip_withoutTouchingProfileOrSettings() {
        val backend = FakeKeyValueStore()
        val store = AppStore(backend)
        assertNull(store.readOtaState().record)
        assertEquals(StoredOtaState.EMPTY, store.readOtaState())

        val record = TestFixtures.oldVersionRecord()
        val confirmed = TestFixtures.recordWithPush("2027-01-25 00:00:00")
        store.writeOtaState(
            StoredOtaState(
                record = record,
                confirmedRecord = confirmed,
                lastQueryAtMillis = 123_456L,
                queryCount = 7,
                lastError = "oops",
            )
        )
        // 换一个 AppStore 实例（同一 backend）也能读回，说明已持久化。
        val read = AppStore(backend).readOtaState()
        assertEquals(record, read.record)
        assertEquals(confirmed, read.confirmedRecord)
        assertEquals(123_456L, read.lastQueryAtMillis)
        assertEquals(7, read.queryCount)
        assertEquals("oops", read.lastError)
        // 不污染 profile / 设置。
        assertNull(store.getProfile())
        assertTrue(store.autoRefresh)

        store.writeOtaState(StoredOtaState.EMPTY)
        val cleared = store.readOtaState()
        assertEquals(StoredOtaState.EMPTY, cleared)
        assertEquals(StoredOtaState.EMPTY, AppStore(backend).readOtaState())
    }
}
