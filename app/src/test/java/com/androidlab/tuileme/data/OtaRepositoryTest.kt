package com.androidlab.tuileme.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OtaRepository / AppStore / OtaStateBus 状态机单测（纯 JVM）：
 * 用内存 KeyValueStore + fake transport 注入，验证绑定/解绑、旧版本不确认、边界确认、粘性确认、
 * 失败保留、计数、debug 模拟/重置、广播、单飞并发、请求期间切换车辆丢弃旧结果。
 * **不访问真实网络**。
 */
class OtaRepositoryTest {

    private val sh = TestFixtures

    // ------------------------------------------------------------ fakes

    private data class Req(val url: String, val headers: Map<String, String>, val body: String)

    private class RepoTransport : OtaHttpTransport {
        @Volatile
        var handler: (Req) -> OtaHttpResponse = { error("handler not configured") }

        val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())

        override fun postForm(url: String, headers: Map<String, String>, formBody: String): OtaHttpResponse {
            val request = Req(url, headers.toMap(), formBody)
            requests += request
            return handler(request)
        }

        fun tokenRequests(): List<Req> = requests.filter { it.url.contains("getOtaEncryptStr") }
        fun infoRequests(): List<Req> = requests.filter { it.url.contains("getOtaUpdateInfo") }
    }

    private class Harness(
        val repo: OtaRepository,
        val store: AppStore,
        val backend: FakeKeyValueStore,
        val transport: RepoTransport,
    )

    private fun harness(handler: (Req) -> OtaHttpResponse): Harness {
        val backend = FakeKeyValueStore()
        val store = AppStore(backend)
        val transport = RepoTransport().apply { this.handler = handler }
        val client = OtaClient(transport) { }
        return Harness(OtaRepository(store, client), store, backend, transport)
    }

    private fun isToken(req: Req): Boolean = req.url.contains("getOtaEncryptStr")

    private fun tokenOk(): OtaHttpResponse = OtaHttpResponse(200, TestFixtures.ENCRYPT_OK_JSON)

    private fun oldVersionHandler(req: Req): OtaHttpResponse =
        if (isToken(req)) tokenOk() else OtaHttpResponse(200, TestFixtures.OLD_VERSION_JSON)

    private fun noUpdateHandler(req: Req): OtaHttpResponse =
        if (isToken(req)) tokenOk() else OtaHttpResponse(200, TestFixtures.NO_UPDATE_JSON)

    private fun infoJson(
        pushTime: String,
        version: String = "V1.5.0",
        hasUpdate: Boolean = true,
    ): String =
        """{"ret":200,"data":{"brand":"byd","vin":"${TestFixtures.TEST_VIN}","has_update":$hasUpdate,"title":"您的车辆可升级OTA","content":"本次车辆升级版本：$version","content_one":"预估推送时间：$pushTime,开始分批推送","version":"$version","push_time":"$pushTime"},"msg":"","request_id":"r"}"""

    private fun retJson(ret: Int, msg: String = ""): String =
        """{"ret":$ret,"data":{},"msg":"$msg","request_id":"r"}"""

    private fun handlerFor(infoBody: String): (Req) -> OtaHttpResponse = { req ->
        if (isToken(req)) tokenOk() else OtaHttpResponse(200, infoBody)
    }

    // ------------------------------------------------------------ initial / bind

    @Test
    fun emptyRepository_snapshotIsEmpty() {
        val h = harness(::oldVersionHandler)
        val snap = h.repo.snapshot(sh.NOW)
        assertNull(snap.profile)
        assertNull(snap.model)
        assertNull(snap.batch)
        assertNull(snap.evaluation)
        assertNull(snap.record)
        assertNull(snap.confirmedRecord)
        assertNull(snap.celebrationKey)
        assertNull(snap.lastError)
        assertEquals(0, snap.queryCount)
        assertEquals(0L, snap.lastQueryAtMillis)
    }

    @Test
    fun bindVehicle_validatesNormalizesAndBroadcastsWithoutQuerying() {
        val h = harness(::oldVersionHandler)
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            // 非法输入 → false，且不改状态、不广播。
            assertFalse(h.repo.bindVehicle("bad", "ocean_seal06_dm"))
            assertFalse(h.repo.bindVehicle("", "ocean_seal06_dm"))
            assertFalse(h.repo.bindVehicle(sh.TEST_VIN, "not_a_model"))
            assertFalse(h.repo.bindVehicle(sh.TEST_VIN, ""))
            assertNull(h.repo.snapshot().profile)
            assertTrue("非法 bind 不应广播", received.isEmpty())

            // 合法输入：trim + uppercase VIN，modelId trim。
            assertTrue(h.repo.bindVehicle("  lc0test0000000001  ", " ocean_seal06_dm "))
            assertTrue("bind 成功应广播", received.size == 1)
            assertEquals(sh.TEST_VIN, received[0].profile?.vin)

            val snap = h.repo.snapshot(sh.NOW)
            assertEquals(sh.TEST_VIN, snap.profile!!.vin)
            assertEquals("ocean_seal06_dm", snap.model!!.id)
            assertEquals(Batch.SECOND, snap.batch)
            assertNull(snap.record)
            assertNull(snap.confirmedRecord)
            assertNull(snap.celebrationKey)
            assertNull(snap.lastError)
            assertEquals(0, snap.queryCount)
            assertEquals(0L, snap.lastQueryAtMillis)
            assertTrue(snap.profile!!.boundAtMillis > 0L)

            // 新绑定：无记录、未查询，按时间得到 WAITING + 约 8.53%（2026-12-29 12:00，第二批计划 2027-01-25）。
            val eval = snap.evaluation!!
            assertEquals(WaitPhase.WAITING, eval.phase)
            assertFalse(eval.confirmed)
            assertEquals(8.534f, eval.progressPercent, 0.01f)
            assertEquals(sh.shanghai(2027, 1, 25) - sh.NOW, eval.remainingMillis)
            assertEquals(0L, eval.elapsedSincePlanMillis)
            // 绑定本身不发请求。
            assertTrue(h.transport.requests.isEmpty())
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    @Test
    fun bindVehicle_sameProfileKeepsCache_changeClearsVehicleScopedState() {
        val h = harness(::oldVersionHandler)
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
        val boundAt1 = h.store.getProfile()!!.boundAtMillis

        // 模拟用户设置与 UI 写入的庆祝 key。
        h.store.overlayEnabled = true
        h.store.autoStartEnabled = true
        h.store.carSetupSeen = true
        h.store.lastCelebratedKey = "old-celebrated-key"

        // 让一次查询转为确认（第二批，提前不足 10 天的 push_time，计划前即确认）。
        h.transport.handler = handlerFor(infoJson("2027-01-20 10:00:00"))
        val first = runBlocking { h.repo.fetchLatest() }
        assertTrue(first is FetchResult.Success && first.newlyConfirmed)
        val confirmedKey = h.repo.snapshot().celebrationKey
        assertNotNull(confirmedKey)
        h.store.lastCelebratedKey = confirmedKey
        val confirmedRecord = h.repo.snapshot().confirmedRecord
        assertNotNull(confirmedRecord)

        Thread.sleep(5)
        // 同一 VIN + 车型重复绑定：保留缓存、确认态、计数、庆祝 key、boundAt。
        assertTrue(h.repo.bindVehicle("  lc0test0000000001 ", "ocean_seal06_dm"))
        val same = h.repo.snapshot()
        assertEquals(confirmedRecord, same.confirmedRecord)
        assertEquals(confirmedRecord, same.record)
        assertEquals(confirmedKey, same.celebrationKey)
        assertEquals(1, same.queryCount)
        assertEquals(WaitPhase.CONFIRMED, same.evaluation?.phase)
        assertEquals(boundAt1, same.profile!!.boundAtMillis)
        assertEquals(confirmedKey, h.store.lastCelebratedKey)
        assertTrue(h.store.overlayEnabled)
        assertTrue(h.store.autoStartEnabled)
        assertTrue(h.store.carSetupSeen)

        // 车辆变化（同 VIN 换车型）：清空车辆相关状态；不碰 overlay/autoStart/carSetupSeen。
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "denza_d9"))
        val changed = h.repo.snapshot(sh.NOW)
        assertEquals("denza_d9", changed.profile!!.modelId)
        assertEquals(Batch.THIRD, changed.batch)
        assertNotEquals(boundAt1, changed.profile!!.boundAtMillis)
        assertNull(changed.record)
        assertNull(changed.confirmedRecord)
        assertNull(changed.celebrationKey)
        assertNull(changed.lastError)
        assertEquals(0, changed.queryCount)
        assertEquals(0L, changed.lastQueryAtMillis)
        assertEquals(WaitPhase.WAITING, changed.evaluation?.phase)
        assertFalse(changed.evaluation!!.confirmed)
        assertNull(h.store.lastCelebratedKey)
        assertTrue("切换车辆不清 overlayEnabled", h.store.overlayEnabled)
        assertTrue("切换车辆不清 autoStartEnabled", h.store.autoStartEnabled)
        assertTrue("切换车辆不清 carSetupSeen", h.store.carSetupSeen)

        // 换 VIN（车型相同也算变化）：同样清空。
        // 先绑定回第二批并确认（第三批车型对 2027-01-25 的记录早于 2027-02-15，不满足提前 10 天窗口）。
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
        h.transport.handler = handlerFor(infoJson("2027-01-25 00:00:00"))
        assertTrue((runBlocking { h.repo.fetchLatest() } as FetchResult.Success).newlyConfirmed)
        assertNotNull(h.repo.snapshot().confirmedRecord)
        assertTrue(h.repo.bindVehicle(sh.NO_UPDATE_VIN, "ocean_seal06_dm"))
        val newVin = h.repo.snapshot()
        assertEquals(sh.NO_UPDATE_VIN, newVin.profile!!.vin)
        assertNull(newVin.confirmedRecord)
        assertNull(newVin.record)
        assertNull(newVin.celebrationKey)
        assertEquals(0, newVin.queryCount)
    }

    // ------------------------------------------------------------ fetch: old version / no update

    @Test
    fun fetchLatest_realTestVinOldVersion_neverConfirms_butSavesRecordAndCounts() {
        val h = harness(::oldVersionHandler)
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm")) // 第二批
            val first = runBlocking { h.repo.fetchLatest() }
            assertTrue(first is FetchResult.Success)
            assertFalse((first as FetchResult.Success).newlyConfirmed)

            val snap = first.snapshot
            assertEquals("V1.4.0", snap.record?.version)
            assertEquals("2026-10-19 00:00:00", snap.record?.pushTimeRaw)
            assertEquals(sh.shanghai(2026, 10, 19), snap.record?.pushTimeMillis)
            assertNull(snap.confirmedRecord)
            assertNull(snap.celebrationKey)
            assertNull(snap.lastError)
            assertEquals(1, snap.queryCount)
            assertTrue(snap.lastQueryAtMillis > 0L)

            val eval = snap.evaluation!!
            assertFalse(eval.confirmed)
            assertNotEquals(WaitPhase.CONFIRMED, eval.phase)
            assertTrue(eval.hasOldUpdate)
            assertFalse(eval.hasUnverifiableUpdate)
            assertEquals("V1.4.0", eval.version)

            // 用显式 now 校验：第二批 2026-12-29 12:00 → WAITING，约 8.53%。
            val atFixedNow = h.repo.snapshot(sh.NOW).evaluation!!
            assertEquals(WaitPhase.WAITING, atFixedNow.phase)
            assertEquals(8.534f, atFixedNow.progressPercent, 0.01f)
            assertTrue(atFixedNow.hasOldUpdate)
            assertFalse(atFixedNow.confirmed)

            // 请求走比亚迪域名，表单正确，VIN 不在 URL。
            assertEquals(2, h.transport.requests.size)
            assertEquals(1, h.transport.tokenRequests().size)
            assertEquals(1, h.transport.infoRequests().size)
            assertTrue(h.transport.tokenRequests()[0].url.startsWith("https://csccim.byd.com/"))
            assertEquals("param=${sh.TEST_VIN}", h.transport.tokenRequests()[0].body)
            assertEquals("vin=${sh.TEST_VIN}&encryptData=header.payload.sig", h.transport.infoRequests()[0].body)
            assertFalse(h.transport.requests.any { it.url.contains(sh.TEST_VIN) })

            // 再查一次仍是旧版本：记录刷新、计数 +1、仍不确认。
            Thread.sleep(3)
            val lastQuery1 = snap.lastQueryAtMillis
            val second = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(second.newlyConfirmed)
            assertEquals(2, second.snapshot.queryCount)
            assertTrue(second.snapshot.lastQueryAtMillis >= lastQuery1)
            assertNull(second.snapshot.confirmedRecord)
            assertNull(second.snapshot.celebrationKey)
            assertTrue(second.snapshot.evaluation!!.hasOldUpdate)
            assertEquals(4, h.transport.requests.size)

            // 换第一批车型（换车清空计数）：真实旧版本在已开闸窗口仍不确认，WINDOW_OPEN + 99%。
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "dynasty_han"))
            val third = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(third.newlyConfirmed)
            val thirdSnap = third.snapshot
            assertEquals(1, thirdSnap.queryCount)
            assertTrue(thirdSnap.evaluation!!.hasOldUpdate)
            assertFalse(thirdSnap.evaluation!!.confirmed)
            val firstBatchFixed = h.repo.snapshot(sh.NOW).evaluation!!
            assertEquals(WaitPhase.WINDOW_OPEN, firstBatchFixed.phase)
            assertEquals(99f, firstBatchFixed.progressPercent, 0.0001f)
            assertNull(thirdSnap.confirmedRecord)
            assertNull(thirdSnap.celebrationKey)

            // 无更新响应：仍不确认、不蓝、不庆祝，记录更新为 has_update=false。
            h.transport.handler = ::noUpdateHandler
            val fourth = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(fourth.newlyConfirmed)
            val fourthSnap = fourth.snapshot
            assertFalse(fourthSnap.record!!.hasUpdate)
            assertEquals("车辆不在本次升级范围", fourthSnap.record!!.title)
            assertEquals(2, fourthSnap.queryCount)
            assertNull(fourthSnap.lastError)
            assertNull(fourthSnap.confirmedRecord)
            assertNull(fourthSnap.celebrationKey)
            assertFalse(fourthSnap.evaluation!!.confirmed)
            assertFalse(fourthSnap.evaluation!!.hasOldUpdate)
            assertFalse(fourthSnap.evaluation!!.hasUnverifiableUpdate)
            // 每次 fetch 成功都广播一次（bind + 4 次 fetch = 5）。
            assertTrue(received.size >= 5)
            assertTrue(received.any { it.evaluation?.hasOldUpdate == true })
            assertTrue(received.none { it.evaluation?.phase == WaitPhase.CONFIRMED })
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    // ------------------------------------------------------------ fetch: boundary confirmation + sticky

    @Test
    fun fetchLatest_earlyPushWithinWindowConfirmsFirstTime_andStickyConfirmationSurvivesEverything() {
        // 第二批计划 2027-01-25；2027-01-20 10:00 提前不足 10 天 → 新版本，首次查询即确认。
        val h = harness(handlerFor(infoJson("2027-01-20 10:00:00")))
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))

            // 计划日前 5 天的提前推送（2027-01-20 10:00:00）→ 首次确认。
            val first = runBlocking { h.repo.fetchLatest() }
            assertTrue(first is FetchResult.Success)
            assertTrue((first as FetchResult.Success).newlyConfirmed)
            var snap = first.snapshot
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(snap.record, snap.confirmedRecord)
            assertNotNull(snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertTrue(snap.evaluation!!.confirmed)
            assertEquals(100f, snap.evaluation!!.progressPercent, 0.0001f)
            assertFalse(snap.evaluation!!.hasOldUpdate)
            assertFalse(snap.evaluation!!.hasUnverifiableUpdate)
            assertNull(snap.lastError)
            assertEquals(1, snap.queryCount)
            assertEquals(
                OtaEvaluator.confirmKey(snap.profile!!, snap.model!!, snap.confirmedRecord),
                snap.celebrationKey,
            )
            // Repository 不写 lastCelebratedKey（由 UI 在真正展示祝贺时写）。
            assertNull(h.store.lastCelebratedKey)
            val key = snap.celebrationKey

            // 提前确认：在计划时刻之前重算快照，也必须是 CONFIRMED / 100% 且 key 非空。
            val earlyNow = sh.shanghai(2027, 1, 20, 11, 0, 0)
            val earlySnap = h.repo.snapshot(earlyNow)
            assertEquals(WaitPhase.CONFIRMED, earlySnap.evaluation?.phase)
            assertTrue("提前确认应 confirmed=true", earlySnap.evaluation!!.confirmed)
            assertEquals(100f, earlySnap.evaluation!!.progressPercent, 0.0001f)
            assertTrue("此时尚未到计划时刻，remaining 应 > 0", earlySnap.evaluation!!.remainingMillis > 0L)
            assertFalse(earlySnap.evaluation!!.hasOldUpdate)
            assertEquals(key, earlySnap.celebrationKey)

            // 粘性 1：后续返回无更新 → 确认态与 key 保留；record 更新；newlyConfirmed=false。
            h.transport.handler = ::noUpdateHandler
            val second = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(second.newlyConfirmed)
            snap = second.snapshot
            assertFalse(snap.record!!.hasUpdate)
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(key, snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertEquals(100f, snap.evaluation!!.progressPercent, 0.0001f)
            assertNull(snap.lastError)
            assertEquals(2, snap.queryCount)

            // 粘性 2：后续返回旧版本 → 仍确认（按 confirmedRecord 评估）。
            h.transport.handler = ::oldVersionHandler
            val third = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(third.newlyConfirmed)
            snap = third.snapshot
            assertEquals("V1.4.0", snap.record?.version)
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(key, snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertEquals("V1.5.0", snap.evaluation?.version)
            assertFalse(snap.evaluation!!.hasOldUpdate)
            assertEquals(3, snap.queryCount)

            // 粘性 3：后续返回另一条可确认的新版本 → 仍保留首次确认与同一 key（不重复庆祝），record 更新。
            h.transport.handler = handlerFor(infoJson("2027-02-01 00:00:00", version = "V1.6.0"))
            val fourth = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(fourth.newlyConfirmed)
            snap = fourth.snapshot
            assertEquals("V1.6.0", snap.record?.version)
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(key, snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertEquals(4, snap.queryCount)

            // 粘性 4：后续请求失败 → 确认态、key 保留；写 lastError；计数 +1。
            h.transport.handler = handlerFor(retJson(40013, "无效VIN"))
            Thread.sleep(3)
            val beforeFailureAt = snap.lastQueryAtMillis
            val fifth = runBlocking { h.repo.fetchLatest() }
            assertTrue(fifth is FetchResult.Failure)
            assertTrue((fifth as FetchResult.Failure).message.contains("40013"))
            snap = fifth.snapshot
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(key, snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertEquals(100f, snap.evaluation!!.progressPercent, 0.0001f)
            assertNotNull(snap.lastError)
            assertTrue(snap.lastError!!.contains("40013"))
            assertEquals(5, snap.queryCount)
            assertTrue(snap.lastQueryAtMillis >= beforeFailureAt)

            // 成功后清 lastError，确认态依旧。
            h.transport.handler = ::noUpdateHandler
            val sixth = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(sixth.newlyConfirmed)
            snap = sixth.snapshot
            assertNull(snap.lastError)
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(key, snap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation?.phase)
            assertEquals(6, snap.queryCount)

            // 广播：每次 fetch 都发快照（bind 1 + fetch 6 = 7），其中包含失败快照；从未出现旧版本被确认。
            assertEquals(7, received.size)
            assertTrue(received.any { it.lastError != null })
            assertTrue(received.last().confirmedRecord != null)
            assertTrue(received.all { it.celebrationKey == null || it.celebrationKey == key })
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    @Test
    fun fetchLatest_failureBeforeConfirm_keepsRecordAndSetsError_thenSuccessClears() {
        val h = harness(::oldVersionHandler)
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
        val okResult = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
        val recordBefore = okResult.snapshot.record
        assertNotNull(recordBefore)
        val countBefore = okResult.snapshot.queryCount
        val atBefore = okResult.snapshot.lastQueryAtMillis

        // 业务错误：保留旧版本记录，不确认，写 lastError，计数 +1。
        h.transport.handler = handlerFor(retJson(40013, "无效VIN"))
        Thread.sleep(3)
        val failed = runBlocking { h.repo.fetchLatest() }
        assertTrue(failed is FetchResult.Failure)
        val failure = failed as FetchResult.Failure
        assertTrue(failure.message.contains("40013"))
        assertEquals(failure.message, failure.snapshot.lastError)
        var snap = failure.snapshot
        assertEquals(recordBefore, snap.record)
        assertNull(snap.confirmedRecord)
        assertNull(snap.celebrationKey)
        assertEquals(countBefore + 1, snap.queryCount)
        assertTrue(snap.lastQueryAtMillis >= atBefore)
        assertFalse(snap.evaluation!!.confirmed)

        // 网络超时：同样保留记录、设置可读错误、计数 +1。
        h.transport.handler = { _ -> throw SocketTimeoutException("read timed out") }
        val timedOut = runBlocking { h.repo.fetchLatest() }
        assertTrue(timedOut is FetchResult.Failure)
        snap = (timedOut as FetchResult.Failure).snapshot
        assertTrue(snap.lastError!!.contains("超时"))
        assertEquals(recordBefore, snap.record)
        assertNull(snap.confirmedRecord)
        assertEquals(countBefore + 2, snap.queryCount)

        // 紧接着 h.transport 的 handler 返回旧版本，成功后清 lastError。
        h.transport.handler = ::oldVersionHandler
        val recovered = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
        assertFalse(recovered.newlyConfirmed)
        snap = recovered.snapshot
        assertNull(snap.lastError)
        assertNull(snap.confirmedRecord)
        assertEquals("V1.4.0", snap.record?.version)
        assertEquals(countBefore + 3, snap.queryCount)
        assertTrue(snap.lastQueryAtMillis > 0L)
    }

    @Test
    fun fetchLatest_tenDayEarlyWindow_allThreeBatches_exactBoundaryOld_nextSecondConfirmsAndSticks() {
        // 官方 push_time 为秒精度：窗口起点整点仍为旧版本；窗口起点 +1 秒即首次确认。
        data class WindowCase(
            val modelId: String,
            val tenDaysBefore: String,
            val oneSecondInside: String,
        )
        val cases = listOf(
            WindowCase("dynasty_han", "2026-12-17 00:00:00", "2026-12-17 00:00:01"),
            WindowCase("ocean_seal06_dm", "2027-01-15 00:00:00", "2027-01-15 00:00:01"),
            WindowCase("denza_d9", "2027-02-15 00:00:00", "2027-02-15 00:00:01"),
        )

        for (case in cases) {
            val h = harness(handlerFor(infoJson(case.tenDaysBefore)))
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, case.modelId))

            // 1) 提前恰好 10 天整：旧版本，不确认、不蓝、不生成 key。
            val old = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse("${case.modelId}: 提前恰好 10 天不得首次确认", old.newlyConfirmed)
            val oldSnap = old.snapshot
            assertNull(oldSnap.confirmedRecord)
            assertNull(oldSnap.celebrationKey)
            assertTrue("${case.modelId}: 应标记 hasOldUpdate", oldSnap.evaluation!!.hasOldUpdate)
            assertFalse(oldSnap.evaluation!!.confirmed)
            assertNotEquals(WaitPhase.CONFIRMED, oldSnap.evaluation!!.phase)
            assertTrue(oldSnap.evaluation!!.progressPercent in 0f..99f)

            // 2) 提前 10 天 + 1 秒：首次确认（newlyConfirmed=true），progress=100、key 非空。
            h.transport.handler = handlerFor(infoJson(case.oneSecondInside))
            val confirmed = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertTrue("${case.modelId}: 提前 10 天 + 1 秒应首次确认", confirmed.newlyConfirmed)
            val snap = confirmed.snapshot
            assertEquals("V1.5.0", snap.confirmedRecord?.version)
            assertEquals(snap.record, snap.confirmedRecord)
            val key = snap.celebrationKey
            assertNotNull("${case.modelId}: 提前确认后 celebrationKey 应非空", key)
            assertEquals(OtaEvaluator.confirmKey(snap.profile!!, snap.model!!, snap.confirmedRecord), key)
            assertEquals(WaitPhase.CONFIRMED, snap.evaluation!!.phase)
            assertTrue(snap.evaluation!!.confirmed)
            assertEquals(100f, snap.evaluation!!.progressPercent, 0.0001f)
            assertFalse(snap.evaluation!!.hasOldUpdate)

            // 用计划前 1 分钟的时刻重算：仍是 CONFIRMED / 100%，且 remaining > 0（尚未到计划时刻）。
            val beforePlanNow = snap.evaluation!!.planAtMillis - 60_000L
            val earlySnap = h.repo.snapshot(beforePlanNow)
            assertEquals(WaitPhase.CONFIRMED, earlySnap.evaluation!!.phase)
            assertTrue(earlySnap.evaluation!!.confirmed)
            assertEquals(100f, earlySnap.evaluation!!.progressPercent, 0.0001f)
            assertTrue("${case.modelId}: 此时尚未到计划时刻", earlySnap.evaluation!!.remainingMillis > 0L)
            assertEquals(key, earlySnap.celebrationKey)

            // 3) 粘性：之后再返回恰好提前 10 天的旧版本 → 首次确认与 key 保留，
            //    newlyConfirmed=false，record 更新为最新，evaluation 仍按 confirmedRecord 判定。
            h.transport.handler = handlerFor(infoJson(case.tenDaysBefore, version = "V1.5.1"))
            val sticky = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse("${case.modelId}: 粘性确认后不得再次 newlyConfirmed", sticky.newlyConfirmed)
            val stickySnap = sticky.snapshot
            assertEquals("V1.5.1", stickySnap.record?.version)
            assertEquals("V1.5.0", stickySnap.confirmedRecord?.version)
            assertEquals(key, stickySnap.celebrationKey)
            assertEquals(WaitPhase.CONFIRMED, stickySnap.evaluation!!.phase)
            assertEquals(100f, stickySnap.evaluation!!.progressPercent, 0.0001f)
            assertFalse(stickySnap.evaluation!!.hasOldUpdate)
            // 1 次旧版本查询 + 1 次首次确认 + 1 次粘性查询 = 3。
            assertEquals(3, stickySnap.queryCount)
        }
    }

    @Test
    fun fetchLatest_hasUpdateTrueWithUnverifiableDate_isConservativeNoConfirm() {
        val h = harness(handlerFor(infoJson("待定", version = "V1.5.0")))
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
        val result = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
        assertFalse(result.newlyConfirmed)
        val snap = result.snapshot
        assertEquals("V1.5.0", snap.record?.version)
        assertEquals("待定", snap.record?.pushTimeRaw)
        assertNull(snap.record?.pushTimeMillis)
        assertNull(snap.confirmedRecord)
        assertNull(snap.celebrationKey)
        assertTrue(snap.evaluation!!.hasUnverifiableUpdate)
        assertFalse(snap.evaluation!!.hasOldUpdate)
        assertFalse(snap.evaluation!!.confirmed)
        assertNotEquals(WaitPhase.CONFIRMED, snap.evaluation!!.phase)
    }

    @Test
    fun fetchLatest_withoutProfileOrWithUnknownModel_failsWithoutCountingOrBroadcast() {
        val h = harness(::oldVersionHandler)
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            val noProfile = runBlocking { h.repo.fetchLatest() }
            assertTrue(noProfile is FetchResult.Failure)
            assertTrue((noProfile as FetchResult.Failure).message.contains("绑定"))
            assertTrue("未绑车不发请求", h.transport.requests.isEmpty())
            assertEquals(0, noProfile.snapshot.queryCount)
            assertEquals(0L, noProfile.snapshot.lastQueryAtMillis)
            assertNull(noProfile.snapshot.lastError)
            assertTrue(received.isEmpty())

            // 损坏档案：modelId 不在目录里。
            h.store.writeProfile(VehicleProfile(sh.TEST_VIN, "ghost_model", 1L))
            val unknownModel = runBlocking { h.repo.fetchLatest() }
            assertTrue(unknownModel is FetchResult.Failure)
            assertTrue((unknownModel as FetchResult.Failure).message.contains("车型"))
            assertTrue(h.transport.requests.isEmpty())
            assertEquals(0, unknownModel.snapshot.queryCount)
            assertNull(unknownModel.snapshot.evaluation)
            assertNull(unknownModel.snapshot.celebrationKey)
            assertTrue(received.isEmpty())
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    // ------------------------------------------------------------ unbind

    @Test
    fun unbindVehicle_clearsVehicleScopedStateAndSettings_keepsAgreementAndPreferences() {
        val h = harness(handlerFor(infoJson("2027-01-20 10:00:00")))
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            // 先同意协议并改一些偏好。
            h.store.acceptAgreement(111L)
            h.store.autoRefresh = false
            h.store.refreshIntervalSeconds = 180
            h.store.reduceMotion = true
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
            h.store.overlayEnabled = true
            h.store.autoStartEnabled = true
            h.store.carSetupSeen = true
            assertTrue((runBlocking { h.repo.fetchLatest() } as FetchResult.Success).newlyConfirmed)
            val key = h.repo.snapshot().celebrationKey
            assertNotNull(key)
            h.store.lastCelebratedKey = key
            val countBefore = h.repo.snapshot().queryCount

            h.repo.unbindVehicle()
            val snap = h.repo.snapshot(sh.NOW)
            assertNull(snap.profile)
            assertNull(snap.model)
            assertNull(snap.batch)
            assertNull(snap.evaluation)
            assertNull(snap.record)
            assertNull(snap.confirmedRecord)
            assertNull(snap.celebrationKey)
            assertNull(snap.lastError)
            assertEquals(0, snap.queryCount)
            assertEquals(0L, snap.lastQueryAtMillis)

            // 车机相关开关与庆祝 key / carSetupSeen 清空。
            assertFalse(h.store.overlayEnabled)
            assertFalse(h.store.autoStartEnabled)
            assertFalse(h.store.carSetupSeen)
            assertNull(h.store.lastCelebratedKey)
            assertNull(h.store.getProfile())
            // 协议与普通偏好保留。
            assertTrue(h.store.hasAcceptedAgreement())
            assertEquals(111L, h.store.agreementAcceptedAtMillis)
            assertFalse(h.store.autoRefresh)
            assertEquals(180, h.store.refreshIntervalSeconds)
            assertTrue(h.store.reduceMotion)

            // 广播了空快照；unbind 前的确认快照仍留存在历史里。
            assertTrue(received.dropLast(1).any { it.profile != null })
            assertTrue(received.any { it.confirmedRecord != null })
            // 由于 bus 回调在 JVM 下同步派发，最后一次广播应是 unbind 的空快照。
            val empty = received.last()
            assertNull(empty.profile)
            assertNull(empty.record)
            assertNull(empty.celebrationKey)

            // 解绑后 fetch 不再发请求、不计数。
            val before = h.transport.requests.size
            val result = runBlocking { h.repo.fetchLatest() }
            assertTrue(result is FetchResult.Failure)
            assertEquals(before, h.transport.requests.size)
            assertEquals(0, h.repo.snapshot().queryCount)
            assertTrue(countBefore > 0)
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    // ------------------------------------------------------------ debug QA

    @Test
    fun debugSimulateConfirmed_persistsStickyConfirmed_persistsVersionV150_andMatchesEvaluator() {
        val h = harness(::oldVersionHandler)
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            // 第三批：真实当前时间（2026-12-29）早于计划（2027-02-25），验证 QA 仍能进入蓝态。
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "denza_d9"))
            // 先制造 lastError 和 queryCount=1。
            h.transport.handler = handlerFor(retJson(40013, "无效VIN"))
            assertTrue(runBlocking { h.repo.fetchLatest() } is FetchResult.Failure)
            assertNotNull(h.repo.snapshot().lastError)
            h.store.lastCelebratedKey = "old-key-to-clear"

            val before = System.currentTimeMillis()
            h.repo.debugSimulateConfirmed()
            val after = System.currentTimeMillis()

            val snap = h.repo.snapshot(after)
            val record = snap.record!!
            assertFalse(h.transport.requests.isEmpty())
            assertEquals("V1.5.0", record.version)
            assertTrue(record.hasUpdate)
            assertEquals(record, snap.confirmedRecord)
            assertEquals(record, snap.record)
            assertEquals("qa", record.brand)
            assertEquals(sh.TEST_VIN, record.vin)
            // push_time = max(now, planAt)，严格不早于 planAt，且落在本次调用时间窗口内。
            val pushAt = record.pushTimeMillis!!
            assertTrue(
                "push_time=$pushAt 应落在 [max(before,planAt), max(after,planAt)]",
                pushAt >= maxOf(before, Batch.THIRD.planAtMillis) && pushAt <= maxOf(after, Batch.THIRD.planAtMillis),
            )
            assertEquals(pushAt, OtaEvaluator.parsePushTime(record.pushTimeRaw))
            assertTrue(record.pushTimeRaw.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")))

            // 与 UI 的逐帧重算完全一致：CONFIRMED / 100%。
            val eval = snap.evaluation!!
            assertEquals(WaitPhase.CONFIRMED, eval.phase)
            assertTrue(eval.confirmed)
            assertEquals(100f, eval.progressPercent, 0.0001f)
            assertFalse(eval.hasOldUpdate)
            assertFalse(eval.hasUnverifiableUpdate)
            assertEquals("V1.5.0", eval.version)
            assertEquals(WaitPhase.CONFIRMED, OtaEvaluator.evaluate(snap.confirmedRecord, snap.model!!, after).phase)
            assertTrue(OtaEvaluator.evaluate(snap.confirmedRecord, snap.model!!, after).confirmed)

            // celebrationKey 非空、等于 confirmKey、稳定。
            val key = snap.celebrationKey
            assertNotNull(key)
            assertEquals(OtaEvaluator.confirmKey(snap.profile!!, snap.model!!, record), key)
            assertEquals(key, h.repo.snapshot(before).celebrationKey)

            // 清 lastError、清 lastCelebratedKey、保留询问次数。
            assertNull(snap.lastError)
            assertNull(h.store.lastCelebratedKey)
            assertEquals(1, snap.queryCount)

            // 持久化：换 AppStore 实例（同一 backend）仍能看到确认态。
            val persisted = AppStore(h.backend).readOtaState()
            assertEquals(record, persisted.record)
            assertEquals(record, persisted.confirmedRecord)
            assertNull(persisted.lastError)

            // 广播：最后一次快照为 CONFIRMED。
            assertTrue(received.any { it.evaluation?.phase == WaitPhase.CONFIRMED && it.celebrationKey != null })
            assertEquals(WaitPhase.CONFIRMED, received.last().evaluation?.phase)
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    @Test
    fun debugSimulateConfirmed_withoutVehicle_isSafeNoOp() {
        val h = harness(::oldVersionHandler)
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            h.repo.debugSimulateConfirmed() // 不崩、不广播
            assertTrue(received.isEmpty())
            assertNull(h.repo.snapshot().confirmedRecord)
            assertNull(h.store.getProfile())
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    @Test
    fun debugSimulateConfirmed_batch1_usesNowWhenWindowAlreadyOpen() {
        // 第一批已开闸（2026-12-29 > 2026-12-27）：push_time 应为 now（>= planAt）。
        val h = harness(::oldVersionHandler)
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "dynasty_han"))
        val before = System.currentTimeMillis()
        h.repo.debugSimulateConfirmed()
        val after = System.currentTimeMillis()
        val snap = h.repo.snapshot(after)
        val pushAt = snap.record!!.pushTimeMillis!!
        assertTrue("第一批已开闸时 push_time 应取 now", pushAt >= Batch.FIRST.planAtMillis)
        if (before >= Batch.FIRST.planAtMillis) {
            assertTrue("push_time 应在调用窗口内（before=$before, pushAt=$pushAt, after=$after）", pushAt in before..after)
        }
        assertEquals("V1.5.0", snap.confirmedRecord!!.version)
        assertEquals(WaitPhase.CONFIRMED, snap.evaluation!!.phase)
        assertEquals(100f, snap.evaluation!!.progressPercent, 0.0001f)
        assertNotNull(snap.celebrationKey)
    }

    @Test
    fun debugResetOtaState_clearsConfirmRecordErrorAndCelebration_keepsProfileAndCounts() {
        val h = harness(handlerFor(infoJson("2027-01-20 10:00:00")))
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
            assertTrue((runBlocking { h.repo.fetchLatest() } as FetchResult.Success).newlyConfirmed)
            val beforeReset = h.repo.snapshot()
            val key = beforeReset.celebrationKey
            assertNotNull(key)
            h.store.lastCelebratedKey = key
            val count = beforeReset.queryCount
            val lastQueryAt = beforeReset.lastQueryAtMillis
            assertTrue(count > 0 && lastQueryAt > 0)

            // 再制造一次 lastError。
            h.transport.handler = handlerFor(retJson(40014, "查询异常"))
            runBlocking { h.repo.fetchLatest() }
            assertNotNull(h.repo.snapshot().lastError)
            val countAfterFailure = h.repo.snapshot().queryCount
            val lastQueryAfterFailure = h.repo.snapshot().lastQueryAtMillis

            h.repo.debugResetOtaState()

            val snap = h.repo.snapshot(sh.NOW)
            assertEquals("ocean_seal06_dm", snap.profile?.modelId) // 保留 VIN/车型
            assertEquals(sh.TEST_VIN, snap.profile?.vin)
            assertNull(snap.record)
            assertNull(snap.confirmedRecord)
            assertNull(snap.celebrationKey)
            assertNull(snap.lastError)
            assertNull(h.store.lastCelebratedKey)
            assertEquals("保留询问次数", countAfterFailure, snap.queryCount)
            assertEquals("保留最近查询时刻", lastQueryAfterFailure, snap.lastQueryAtMillis)
            // 回到等待态（按 2026-12-29 12:00：WAITING，约 8.53%），不是 CONFIRMED。
            val eval = snap.evaluation!!
            assertEquals(WaitPhase.WAITING, eval.phase)
            assertNotEquals(WaitPhase.CONFIRMED, eval.phase)
            assertFalse(eval.confirmed)
            assertEquals(8.534f, eval.progressPercent, 0.01f)
            assertNotNull(received.last())
            assertEquals("ocean_seal06_dm", received.last().profile?.modelId)
            assertNull(received.last().confirmedRecord)

            // 重置后再次真实查询，旧版本不会因为曾有确认而误判。
            h.transport.handler = ::oldVersionHandler
            val afterReset = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertFalse(afterReset.newlyConfirmed)
            assertNull(afterReset.snapshot.confirmedRecord)
            assertNull(afterReset.snapshot.celebrationKey)
            assertTrue(afterReset.snapshot.evaluation!!.hasOldUpdate)
            assertEquals(countAfterFailure + 1, afterReset.snapshot.queryCount)
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    // ------------------------------------------------------------ snapshot recompute

    @Test
    fun snapshot_recomputesEvaluationFromPassedNow_andDoesNotPersistIt() {
        val h = harness(::oldVersionHandler)
        assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "denza_d9")) // 第三批
        runBlocking { h.repo.fetchLatest() }

        val early = h.repo.snapshot(sh.shanghai(2026, 12, 29, 12)).evaluation!!
        assertEquals(WaitPhase.WAITING, early.phase)
        assertEquals(4.125f, early.progressPercent, 0.01f)
        assertTrue(early.hasOldUpdate)
        assertEquals(sh.shanghai(2027, 2, 25) - sh.shanghai(2026, 12, 29, 12), early.remainingMillis)

        val atPlan = h.repo.snapshot(sh.shanghai(2027, 2, 25)).evaluation!!
        assertEquals(WaitPhase.WINDOW_OPEN, atPlan.phase)
        assertEquals(99f, atPlan.progressPercent, 0.0001f)
        assertEquals(0L, atPlan.remainingMillis)
        assertTrue(atPlan.hasOldUpdate)
        assertFalse(atPlan.confirmed)

        val later = h.repo.snapshot(sh.shanghai(2027, 3, 1, 12)).evaluation!!
        assertEquals(WaitPhase.WINDOW_OPEN, later.phase)
        assertEquals(99f, later.progressPercent, 0.0001f)
        assertTrue(later.elapsedSincePlanMillis > 0L)
        assertEquals(0L, later.remainingMillis)
        assertFalse(later.confirmed)

        // 快照 evaluation 不落盘：backend 中不应出现 progress/phase 之类键。
        val rawKeys = h.backend.rawValues().keys
        assertTrue(rawKeys.none { it.contains("progress") || it.contains("phase") || it.contains("evaluation") })
    }

    // ------------------------------------------------------------ concurrency

    @Test
    fun fetchLatest_serializesConcurrentCalls_singleFlight() {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val infoCalls = AtomicInteger(0)
        val transport = object : OtaHttpTransport {
            override fun postForm(url: String, headers: Map<String, String>, formBody: String): OtaHttpResponse {
                val current = active.incrementAndGet()
                maxActive.accumulateAndGet(current) { a, b -> maxOf(a, b) }
                try {
                    if (url.contains("getOtaUpdateInfo")) {
                        infoCalls.incrementAndGet()
                        Thread.sleep(40)
                        return OtaHttpResponse(200, TestFixtures.OLD_VERSION_JSON)
                    }
                    Thread.sleep(5)
                    return OtaHttpResponse(200, TestFixtures.ENCRYPT_OK_JSON)
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        val backend = FakeKeyValueStore()
        val store = AppStore(backend)
        val repo = OtaRepository(store, OtaClient(transport) { })
        assertTrue(repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))

        val results = runBlocking {
            (1..3).map { async(Dispatchers.Default) { repo.fetchLatest() } }.awaitAll()
        }
        assertTrue(results.all { it is FetchResult.Success })
        assertTrue(results.all { !(it as FetchResult.Success).newlyConfirmed })
        assertEquals("同一时刻只应有一次请求在飞", 1, maxActive.get())
        assertEquals(3, infoCalls.get())
        assertEquals(3, repo.snapshot().queryCount)
        assertTrue(results.filterIsInstance<FetchResult.Success>().all { it.snapshot.queryCount in 1..3 })
        // 最终计数 3，记录为旧版本，未确认。
        assertEquals(3, store.readOtaState().queryCount)
        assertEquals("V1.4.0", repo.snapshot().record?.version)
        assertNull(repo.snapshot().confirmedRecord)
    }

    @Test
    fun fetchLatest_discardsStaleResultIfVehicleChangesDuringRequest() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blockFirstInfo = AtomicBoolean(true)
        val h = harness { req ->
            if (isToken(req)) {
                tokenOk()
            } else {
                if (blockFirstInfo.compareAndSet(true, false)) {
                    entered.complete(Unit)
                    // 阻塞该请求，直到测试线程完成换车后再放行。
                    runBlocking { release.await() }
                }
                OtaHttpResponse(200, TestFixtures.OLD_VERSION_JSON)
            }
        }
        val received = Collections.synchronizedList(mutableListOf<OtaStateSnapshot>())
        val listener: (OtaStateSnapshot) -> Unit = { received += it }
        OtaStateBus.register(listener)
        try {
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
            val result = runBlocking {
                val deferred = async(Dispatchers.Default) { h.repo.fetchLatest() }
                entered.await()
                // 请求进行中切换车型（第二批 → 第三批）。
                assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "denza_d9"))
                release.complete(Unit)
                deferred.await()
            }
            // 旧请求结果被丢弃：不改新车状态、不计数、不写错误；返回当前快照的 Success(false)。
            assertTrue(result is FetchResult.Success)
            assertFalse((result as FetchResult.Success).newlyConfirmed)
            val snap = result.snapshot
            assertEquals("denza_d9", snap.profile?.modelId)
            assertEquals(Batch.THIRD, snap.batch)
            assertNull(snap.record)
            assertNull(snap.confirmedRecord)
            assertNull(snap.lastError)
            assertNull(snap.celebrationKey)
            assertEquals(0, snap.queryCount)
            assertEquals(0L, snap.lastQueryAtMillis)
            assertEquals("denza_d9", h.store.getProfile()?.modelId)
            // 换车后到此刻的广播里，不应出现被丢弃的旧记录。
            assertTrue(received.none { it.record != null })

            // 后续查询按新车型（腾势域名）走，正常落盘。
            h.transport.handler = ::oldVersionHandler
            val next = runBlocking { h.repo.fetchLatest() } as FetchResult.Success
            assertEquals("denza_d9", next.snapshot.profile?.modelId)
            assertEquals(1, next.snapshot.queryCount)
            assertTrue(next.snapshot.record != null)
            val lastTokenUrl = h.transport.tokenRequests().last().url
            assertTrue("换车后应使用腾势域名: $lastTokenUrl", lastTokenUrl.startsWith("https://csccim.tengshiauto.com/"))
        } finally {
            OtaStateBus.unregister(listener)
        }
    }

    // ------------------------------------------------------------ OtaStateBus

    @Test
    fun stateBus_notifiesListeners_isolatesListenerFailures_andUnregisterWorks() {
        val h = harness(::oldVersionHandler)
        val receivedA = mutableListOf<OtaStateSnapshot>()
        val receivedB = mutableListOf<OtaStateSnapshot>()
        val callsA = AtomicInteger(0)
        val listenerA: (OtaStateSnapshot) -> Unit = { callsA.incrementAndGet(); receivedA += it }
        val throwing: (OtaStateSnapshot) -> Unit = { throw IllegalStateException("listener boom") }
        val listenerB: (OtaStateSnapshot) -> Unit = { receivedB += it }
        OtaStateBus.register(listenerA)
        OtaStateBus.register(listenerA) // 重复注册同一引用不应重复回调
        OtaStateBus.register(throwing)
        OtaStateBus.register(listenerB)
        try {
            assertTrue(h.repo.bindVehicle(sh.TEST_VIN, "ocean_seal06_dm"))
            assertEquals(1, callsA.get())
            assertEquals(1, receivedA.size)
            assertEquals(1, receivedB.size)
            assertEquals(sh.TEST_VIN, receivedA[0].profile?.vin)
            assertEquals(sh.TEST_VIN, receivedB[0].profile?.vin)

            OtaStateBus.unregister(listenerB)
            h.repo.unbindVehicle()
            assertEquals(2, callsA.get())
            assertEquals(2, receivedA.size)
            assertEquals("注销后的 listener 不应再收到回调", 1, receivedB.size)
            assertNull(receivedA[1].profile)
            assertNull(receivedA[1].evaluation)
        } finally {
            OtaStateBus.unregister(listenerA)
            OtaStateBus.unregister(throwing)
            OtaStateBus.unregister(listenerB)
        }
    }
}
