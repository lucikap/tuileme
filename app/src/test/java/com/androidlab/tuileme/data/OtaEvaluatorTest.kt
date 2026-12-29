package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 契约 §4：日期解析、旧版本判定、确认边界、进度规则、庆祝 key。
 * 全部为纯 JVM 测试，不联网。
 */
class OtaEvaluatorTest {

    private val sh = TestFixtures

    // ------------------------------------------------------------ 日期解析

    @Test
    fun parsePushTime_supportsAllContractFormats() {
        val expected = sh.shanghai(2026, 10, 19, 0, 0, 0)
        val samples = listOf(
            "2026-10-19 00:00:00",
            "2026-10-19 00:00",
            "2026-10-19",
            "2026年10月19日 00:00",
            "2026年10月19日",
            "2026/10/19 00:00",
            " 2026-10-19 00:00:00 ",
        )
        for (raw in samples) {
            assertEquals("应能解析: [$raw]", expected, OtaEvaluator.parsePushTime(raw))
        }
    }

    @Test
    fun parsePushTime_distinguishesTimeOfDay() {
        assertEquals(
            sh.shanghai(2026, 10, 19, 13, 45, 30),
            OtaEvaluator.parsePushTime("2026-10-19 13:45:30"),
        )
        assertEquals(
            sh.shanghai(2026, 10, 19, 13, 45, 0),
            OtaEvaluator.parsePushTime("2026-10-19 13:45"),
        )
        assertEquals(
            sh.shanghai(2026, 1, 5, 9, 5, 0),
            OtaEvaluator.parsePushTime("2026年1月5日 09:05"),
        )
        assertEquals(
            sh.shanghai(2026, 2, 3, 0, 0, 0),
            OtaEvaluator.parsePushTime("2026/02/03 00:00"),
        )
    }

    @Test
    fun parsePushTime_isAsiaShanghai() {
        val parsed = OtaEvaluator.parsePushTime("2026-10-19 00:00:00")
        assertEquals(Instant.parse("2026-10-18T16:00:00Z").toEpochMilli(), parsed)
        assertEquals(1_792_339_200_000L, parsed)
        // 计划时刻同样按 Asia/Shanghai 零点：第一批 2026-12-27；第二/三批按每月 25 日估算。
        assertEquals(Instant.parse("2026-12-26T16:00:00Z").toEpochMilli(), Batch.FIRST.planAtMillis)
        assertEquals(Instant.parse("2027-01-24T16:00:00Z").toEpochMilli(), Batch.SECOND.planAtMillis)
        assertEquals(Instant.parse("2027-02-24T16:00:00Z").toEpochMilli(), Batch.THIRD.planAtMillis)
    }

    @Test
    fun parsePushTime_emptyNullAndGarbageAreNull() {
        assertNull(OtaEvaluator.parsePushTime(null))
        assertNull(OtaEvaluator.parsePushTime(""))
        assertNull(OtaEvaluator.parsePushTime("   "))
        assertNull(OtaEvaluator.parsePushTime("not a date"))
        assertNull(OtaEvaluator.parsePushTime("2026-13-40 00:00:00"))
        assertNull(OtaEvaluator.parsePushTime("2026-10-19 25:00:00"))
        assertNull(OtaEvaluator.parsePushTime("0000-00-00"))
        assertNull(OtaEvaluator.parsePushTime("19/10/2026"))
        assertNull(OtaEvaluator.parsePushTime("2026-10-19 00:00:00 多余"))
    }

    // ------------------------------------------------------------ 测试 VIN 真实响应：三批都是旧版本

    @Test
    fun realTestVinResponse_isOldVersionForAllThreeBatches() {
        val now = sh.NOW // 2026-12-29 12:00 Asia/Shanghai
        val record = sh.oldVersionRecord()
        val models = listOf(sh.MODEL_BATCH1, sh.MODEL_BATCH2, sh.MODEL_BATCH3)

        for (model in models) {
            val eval = OtaEvaluator.evaluate(record, model, now)
            assertFalse("${model.fullName}: 旧版本 V1.4.0 不得确认", eval.confirmed)
            assertNotEquals("${model.fullName}: 不得进入 CONFIRMED", WaitPhase.CONFIRMED, eval.phase)
            assertTrue("${model.fullName}: hasOldUpdate 应为 true", eval.hasOldUpdate)
            assertFalse("${model.fullName}: 不应是日期不明", eval.hasUnverifiableUpdate)
            assertEquals("V1.4.0", eval.version)
            assertEquals("2026-10-19 00:00:00", eval.pushTimeRaw)
            assertEquals(model.batch.planAtMillis, eval.planAtMillis)
            assertEquals(now, eval.nowMillis)
        }

        // 第一批已开闸：窗口已开但仍未确认 → WINDOW_OPEN，进度 99 封顶。
        val first = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, now)
        assertEquals(WaitPhase.WINDOW_OPEN, first.phase)
        assertEquals(99f, first.progressPercent, 0.0001f)
        assertEquals(0L, first.remainingMillis)
        assertEquals(now - sh.MODEL_BATCH1.batch.planAtMillis, first.elapsedSincePlanMillis)

        // 第二批 2026-12-29 12:00：等待中，约 8.53%（1 月 25 日计划）。
        val second = OtaEvaluator.evaluate(record, sh.MODEL_BATCH2, now)
        assertEquals(WaitPhase.WAITING, second.phase)
        assertTrue("第二批进度应约 8.5%，实际 ${second.progressPercent}", second.progressPercent in 8.45f..8.60f)
        assertEquals(sh.shanghai(2027, 1, 25) - now, second.remainingMillis)
        assertEquals(0L, second.elapsedSincePlanMillis)

        // 第三批 2026-12-29 12:00：等待中，约 4.125%（2 月 25 日计划）。
        val third = OtaEvaluator.evaluate(record, sh.MODEL_BATCH3, now)
        assertEquals(WaitPhase.WAITING, third.phase)
        assertTrue("第三批进度应约 4.1%，实际 ${third.progressPercent}", third.progressPercent in 4.0f..4.25f)
        assertEquals(sh.shanghai(2027, 2, 25) - now, third.remainingMillis)
    }

    @Test
    fun realNoUpdateResponse_neverConfirms() {
        val now = sh.NOW
        val record = sh.noUpdateRecord()
        for (model in listOf(sh.MODEL_BATCH1, sh.MODEL_BATCH2, sh.MODEL_BATCH3)) {
            val eval = OtaEvaluator.evaluate(record, model, now)
            assertFalse(eval.confirmed)
            assertNotEquals(WaitPhase.CONFIRMED, eval.phase)
            assertFalse(eval.hasOldUpdate)
            assertFalse(eval.hasUnverifiableUpdate)
            assertEquals("", eval.version)
            assertEquals("", eval.pushTimeRaw)
            assertNull(OtaEvaluator.confirmKey(VehicleProfile(sh.TEST_VIN, model.id, now), model, record))
        }
        assertEquals(WaitPhase.WINDOW_OPEN, OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, now).phase)
        assertEquals(WaitPhase.WAITING, OtaEvaluator.evaluate(record, sh.MODEL_BATCH2, now).phase)
        assertEquals(WaitPhase.WAITING, OtaEvaluator.evaluate(record, sh.MODEL_BATCH3, now).phase)
    }

    // ------------------------------------------------------------ 确认边界（提前 10 天窗口）

    @Test
    fun earlyWindowConstants_areTenDays() {
        assertEquals(10, OtaEvaluator.EARLY_WINDOW_DAYS)
        assertEquals(864_000_000L, OtaEvaluator.EARLY_WINDOW_MILLIS)
        assertEquals(10L * 24L * 3600L * 1000L, OtaEvaluator.EARLY_WINDOW_MILLIS)
        // 与三批计划时刻组合后的窗口起点（Asia/Shanghai 零点）。
        assertEquals(sh.shanghai(2026, 12, 17), Batch.FIRST.planAtMillis - OtaEvaluator.EARLY_WINDOW_MILLIS)
        assertEquals(sh.shanghai(2027, 1, 15), Batch.SECOND.planAtMillis - OtaEvaluator.EARLY_WINDOW_MILLIS)
        assertEquals(sh.shanghai(2027, 2, 15), Batch.THIRD.planAtMillis - OtaEvaluator.EARLY_WINDOW_MILLIS)
    }

    @Test
    fun allThreeBatches_millisecondBoundariesAroundTenDayWindow() {
        val models = listOf(sh.MODEL_BATCH1, sh.MODEL_BATCH2, sh.MODEL_BATCH3)
        for (model in models) {
            val plan = model.batch.planAtMillis
            val threshold = plan - OtaEvaluator.EARLY_WINDOW_MILLIS // planAt - 10 天整
            val profile = VehicleProfile(sh.TEST_VIN, model.id, sh.NOW)
            val beforeWindow = threshold - 20L * 24L * 3_600_000L // 明显早于计划，未到窗口

            // 1) 提前恰好 10 天整：严格大于才确认 → 仍是旧版本，不确认、无 key。
            val exactTenDays = sh.recordAt(threshold)
            val exactEval = OtaEvaluator.evaluate(exactTenDays, model, beforeWindow)
            assertFalse("${model.fullName}: 提前恰好 10 天不得确认", exactEval.confirmed)
            assertTrue("${model.fullName}: 提前恰好 10 天应判旧版本", exactEval.hasOldUpdate)
            assertFalse(exactEval.hasUnverifiableUpdate)
            assertEquals(WaitPhase.WAITING, exactEval.phase) // now 远早于计划，未到窗口
            assertTrue(exactEval.progressPercent < 99f)
            assertNull(
                "${model.fullName}: 旧版本不得生成 confirmKey",
                OtaEvaluator.confirmKey(profile, model, exactTenDays),
            )

            // 2) 提前恰好 10 天再早 1ms：更是旧版本。
            val earlierThanWindow = sh.recordAt(threshold - 1)
            val earlierEval = OtaEvaluator.evaluate(earlierThanWindow, model, beforeWindow)
            assertFalse(earlierEval.confirmed)
            assertTrue(earlierEval.hasOldUpdate)
            assertNull(OtaEvaluator.confirmKey(profile, model, earlierThanWindow))

            // 3) planAt - 10 天 + 1ms：确认（即使 now 仍远早于计划）。
            val justInside = sh.recordAt(threshold + 1)
            val justInsideEval = OtaEvaluator.evaluate(justInside, model, beforeWindow)
            assertTrue("${model.fullName}: 提前 10 天 + 1ms 应确认", justInsideEval.confirmed)
            assertFalse(justInsideEval.hasOldUpdate)
            assertFalse(justInsideEval.hasUnverifiableUpdate)
            assertEquals(WaitPhase.CONFIRMED, justInsideEval.phase)
            assertEquals(100f, justInsideEval.progressPercent, 0.0001f)
            val justInsideKey = OtaEvaluator.confirmKey(profile, model, justInside)
            assertNotNull("${model.fullName}: 提前确认后 confirmKey 应非空", justInsideKey)
            assertTrue(justInsideKey!!.startsWith("ota-"))
            // 已确认的 phase/进度不随 now 变化；now=planAt-1ms 时 remaining=1ms。
            val justInsideLater = OtaEvaluator.evaluate(justInside, model, plan - 1)
            assertTrue(justInsideLater.confirmed)
            assertEquals(WaitPhase.CONFIRMED, justInsideLater.phase)
            assertEquals(100f, justInsideLater.progressPercent, 0.0001f)
            assertEquals(1L, justInsideLater.remainingMillis)

            // 4) planAt - 1ms：确认。
            val oneMsBefore = sh.recordAt(plan - 1)
            val oneMsBeforeEval = OtaEvaluator.evaluate(oneMsBefore, model, beforeWindow)
            assertTrue("${model.fullName}: planAt - 1ms 应确认", oneMsBeforeEval.confirmed)
            assertFalse(oneMsBeforeEval.hasOldUpdate)
            assertEquals(WaitPhase.CONFIRMED, oneMsBeforeEval.phase)
            assertEquals(100f, oneMsBeforeEval.progressPercent, 0.0001f)
            assertNotNull(OtaEvaluator.confirmKey(profile, model, oneMsBefore))

            // 5) planAt 整点：确认。
            val atPlan = sh.recordAt(plan)
            val atPlanEval = OtaEvaluator.evaluate(atPlan, model, plan)
            assertTrue("${model.fullName}: planAt 整点应确认", atPlanEval.confirmed)
            assertFalse(atPlanEval.hasOldUpdate)
            assertEquals(WaitPhase.CONFIRMED, atPlanEval.phase)
            assertEquals(100f, atPlanEval.progressPercent, 0.0001f)
            assertNotNull(OtaEvaluator.confirmKey(profile, model, atPlan))
        }
    }

    @Test
    fun firstBatch_boundaryIs2026_12_17Midnight_andPlanMidnight() {
        val plan = sh.shanghai(2026, 12, 27)
        val threshold = sh.shanghai(2026, 12, 17)
        // 提前恰好 10 天整：旧版本；到了计划日窗口已开也仍不确认。
        val exactTenDays = sh.recordWithPush("2026-12-17 00:00:00")
        val oldAtWindow = OtaEvaluator.evaluate(exactTenDays, sh.MODEL_BATCH1, plan)
        assertFalse(oldAtWindow.confirmed)
        assertTrue(oldAtWindow.hasOldUpdate)
        assertEquals(WaitPhase.WINDOW_OPEN, oldAtWindow.phase)
        assertEquals(99f, oldAtWindow.progressPercent, 0.0001f)
        assertNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH1.id, sh.NOW),
                sh.MODEL_BATCH1,
                exactTenDays,
            )
        )

        // 提前 10 天 + 1 秒（官方字段秒精度）→ 确认。
        val earlySecond = sh.recordWithPush("2026-12-17 00:00:01")
        val earlyEval = OtaEvaluator.evaluate(earlySecond, sh.MODEL_BATCH1, threshold)
        assertTrue(earlyEval.confirmed)
        assertEquals(WaitPhase.CONFIRMED, earlyEval.phase)
        assertEquals(100f, earlyEval.progressPercent, 0.0001f)

        // 计划日前 1 秒（2026-12-26 23:59:59）也属于提前不足 10 天 → 确认。
        val oneSecondBefore = sh.recordWithPush("2026-12-26 23:59:59")
        assertTrue(OtaEvaluator.evaluate(oneSecondBefore, sh.MODEL_BATCH1, sh.NOW).confirmed)

        // 计划时刻整点确认。
        val atPlan = sh.recordWithPush("2026-12-27 00:00:00")
        val atPlanEval = OtaEvaluator.evaluate(atPlan, sh.MODEL_BATCH1, plan)
        assertTrue(atPlanEval.confirmed)
        assertEquals(WaitPhase.CONFIRMED, atPlanEval.phase)
        assertEquals(100f, atPlanEval.progressPercent, 0.0001f)
        assertFalse(atPlanEval.hasOldUpdate)
        assertFalse(atPlanEval.hasUnverifiableUpdate)
    }

    @Test
    fun secondBatch_boundaryIs2027_01_15Midnight_andPlanMidnight() {
        val before = sh.NOW
        val threshold = sh.shanghai(2027, 1, 15)
        val atPlanNow = sh.shanghai(2027, 1, 25, 0, 0, 0)

        // 提前恰好 10 天整（2027-01-15 00:00:00）→ 旧版本；即使到了计划日窗口已开也不确认。
        val exactTenDays = sh.recordWithPush("2027-01-15 00:00:00")
        val oldAtBefore = OtaEvaluator.evaluate(exactTenDays, sh.MODEL_BATCH2, before)
        assertFalse(oldAtBefore.confirmed)
        assertTrue(oldAtBefore.hasOldUpdate)
        assertEquals(WaitPhase.WAITING, oldAtBefore.phase)
        val oldAtWindow = OtaEvaluator.evaluate(exactTenDays, sh.MODEL_BATCH2, atPlanNow)
        assertFalse(oldAtWindow.confirmed)
        assertTrue(oldAtWindow.hasOldUpdate)
        assertEquals(WaitPhase.WINDOW_OPEN, oldAtWindow.phase)
        assertEquals(99f, oldAtWindow.progressPercent, 0.0001f)
        assertNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH2.id, before),
                sh.MODEL_BATCH2,
                exactTenDays,
            )
        )

        // 提前 10 天 + 1 秒 / 计划日前 1 秒 / 计划整点 → 均确认。
        for (raw in listOf("2027-01-15 00:00:01", "2027-01-24 23:59:59", "2027-01-25 00:00:00")) {
            val eval = OtaEvaluator.evaluate(sh.recordWithPush(raw), sh.MODEL_BATCH2, before)
            assertTrue("第二批 [$raw] 应确认", eval.confirmed)
            assertEquals(WaitPhase.CONFIRMED, eval.phase)
            assertEquals(100f, eval.progressPercent, 0.0001f)
            assertFalse(eval.hasOldUpdate)
        }
        // 窗口起点当时（now=threshold）：旧记录仍 WAITING，进度未封顶。
        val oldAtThreshold = OtaEvaluator.evaluate(exactTenDays, sh.MODEL_BATCH2, threshold)
        assertEquals(WaitPhase.WAITING, oldAtThreshold.phase)
        assertTrue(oldAtThreshold.progressPercent < 99f)
    }

    @Test
    fun thirdBatch_boundaryIs2027_02_15Midnight_andPlanMidnight() {
        val atPlanNow = sh.shanghai(2027, 2, 25, 0, 0, 0)
        val exactTenDays = sh.recordWithPush("2027-02-15 00:00:00")

        val old = OtaEvaluator.evaluate(exactTenDays, sh.MODEL_BATCH3, atPlanNow)
        assertFalse(old.confirmed)
        assertTrue(old.hasOldUpdate)
        assertEquals(WaitPhase.WINDOW_OPEN, old.phase)
        assertEquals(99f, old.progressPercent, 0.0001f)
        assertNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH3.id, sh.NOW),
                sh.MODEL_BATCH3,
                exactTenDays,
            )
        )

        for (raw in listOf("2027-02-15 00:00:01", "2027-02-24 23:59:59", "2027-02-25 00:00:00")) {
            val eval = OtaEvaluator.evaluate(sh.recordWithPush(raw), sh.MODEL_BATCH3, sh.NOW)
            assertTrue("第三批 [$raw] 应确认", eval.confirmed)
            assertEquals(WaitPhase.CONFIRMED, eval.phase)
            assertEquals(100f, eval.progressPercent, 0.0001f)
            assertFalse(eval.hasOldUpdate)
        }

        val confirmed = OtaEvaluator.evaluate(sh.recordWithPush("2027-02-25 00:00:00"), sh.MODEL_BATCH3, atPlanNow)
        assertTrue(confirmed.confirmed)
        assertEquals(WaitPhase.CONFIRMED, confirmed.phase)
        assertEquals(100f, confirmed.progressPercent, 0.0001f)
    }

    @Test
    fun hasUpdateTrue_butMissingOrUnparseableDate_isUnverifiableAndNotConfirmed() {
        val now = sh.shanghai(2027, 3, 1, 12, 0, 0)
        val missing = OtaRecord(hasUpdate = true, version = "V9.9.9", pushTimeRaw = "", pushTimeMillis = null)
        val blank = OtaRecord(hasUpdate = true, version = "V9.9.9", pushTimeRaw = "   ", pushTimeMillis = null)
        val garbage = OtaRecord(hasUpdate = true, version = "V9.9.9", pushTimeRaw = "昨天推送的", pushTimeMillis = null)

        for (record in listOf(missing, blank, garbage)) {
            val eval = OtaEvaluator.evaluate(record, sh.MODEL_BATCH2, now)
            assertTrue("缺失/乱码日期应保守算没推", eval.hasUnverifiableUpdate)
            assertFalse(eval.confirmed)
            assertFalse(eval.hasOldUpdate)
            assertEquals(WaitPhase.WINDOW_OPEN, eval.phase)
            assertNotEquals(WaitPhase.CONFIRMED, eval.phase)
            assertEquals(99f, eval.progressPercent, 0.0001f)
            assertEquals("V9.9.9", eval.version)
            assertNull(
                OtaEvaluator.confirmKey(
                    VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH2.id, now),
                    sh.MODEL_BATCH2,
                    record,
                )
            )
        }
    }

    @Test
    fun pushTimeMillisAloneCanConfirm_andRawAloneIsParsed() {
        val now = sh.NOW
        // 仅 pushTimeMillis（raw 为空）：提前 10 天 + 1ms 也确认（严格大于阈值）。
        val threshold = sh.shanghai(2026, 12, 17)
        val millisOnly = OtaRecord(
            hasUpdate = true,
            version = "V1.5.0",
            pushTimeRaw = "",
            pushTimeMillis = threshold + 1,
        )
        val evalMillisOnly = OtaEvaluator.evaluate(millisOnly, sh.MODEL_BATCH1, now)
        assertTrue(evalMillisOnly.confirmed)
        assertFalse(evalMillisOnly.hasUnverifiableUpdate)
        assertEquals(WaitPhase.CONFIRMED, evalMillisOnly.phase)
        assertEquals(100f, evalMillisOnly.progressPercent, 0.0001f)

        // 仅 raw（pushTimeMillis=null）：解析后按同一规则判定（2026-12-27 整点 → 确认）。
        val rawOnly = OtaRecord(
            hasUpdate = true,
            version = "V1.5.0",
            pushTimeRaw = "2026-12-27 00:00:00",
            pushTimeMillis = null,
        )
        val evalRawOnly = OtaEvaluator.evaluate(rawOnly, sh.MODEL_BATCH1, now)
        assertTrue(evalRawOnly.confirmed)
        assertFalse(evalRawOnly.hasUnverifiableUpdate)
        assertNotNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH1.id, now),
                sh.MODEL_BATCH1,
                rawOnly,
            )
        )
    }

    // ------------------------------------------------------------ 无记录 / phase

    @Test
    fun nullRecord_phaseFollowsTime_notNoQuery() {
        val record: OtaRecord? = null
        // 第一批开闸前（活动起点前）：WAITING，进度按 0 下限。
        val beforeCampaign = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 20))
        assertEquals(WaitPhase.WAITING, beforeCampaign.phase)
        assertNotEquals(WaitPhase.NO_QUERY, beforeCampaign.phase)
        assertEquals(0f, beforeCampaign.progressPercent, 0.0001f)
        assertFalse(beforeCampaign.confirmed)
        assertFalse(beforeCampaign.hasOldUpdate)
        assertFalse(beforeCampaign.hasUnverifiableUpdate)
        assertEquals("", beforeCampaign.version)
        assertEquals("", beforeCampaign.pushTimeRaw)

        // 第一批计划时刻前 1ms：仍 WAITING、进度 0。
        val justBeforeFirst = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 27) - 1)
        assertEquals(WaitPhase.WAITING, justBeforeFirst.phase)
        assertEquals(0f, justBeforeFirst.progressPercent, 0.0001f)
        assertEquals(1L, justBeforeFirst.remainingMillis)

        // 恰好计划时刻：WINDOW_OPEN、99%、remaining=0、elapsed=0。
        val atFirstPlan = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 27))
        assertEquals(WaitPhase.WINDOW_OPEN, atFirstPlan.phase)
        assertEquals(99f, atFirstPlan.progressPercent, 0.0001f)
        assertEquals(0L, atFirstPlan.remainingMillis)
        assertEquals(0L, atFirstPlan.elapsedSincePlanMillis)

        // 第二批等待中，第三批开闸前 1ms：仍未到窗口。
        assertEquals(WaitPhase.WAITING, OtaEvaluator.evaluate(record, sh.MODEL_BATCH2, sh.NOW).phase)
        val justBeforeThird = OtaEvaluator.evaluate(record, sh.MODEL_BATCH3, sh.shanghai(2027, 2, 25) - 1)
        assertEquals(WaitPhase.WAITING, justBeforeThird.phase)
        // 距开闸 1ms 时数学上已极接近 99，Float 可能舍入为 99.0f，但绝不能超过 99。
        assertTrue(justBeforeThird.progressPercent in 0f..99f)
        // 距开闸 1 分钟时仍严格小于 99。
        val oneMinuteBeforeThird = OtaEvaluator.evaluate(record, sh.MODEL_BATCH3, sh.shanghai(2027, 2, 25) - 60_000L)
        assertEquals(WaitPhase.WAITING, oneMinuteBeforeThird.phase)
        assertTrue(oneMinuteBeforeThird.progressPercent < 99f)
        val atThird = OtaEvaluator.evaluate(record, sh.MODEL_BATCH3, sh.shanghai(2027, 2, 25))
        assertEquals(WaitPhase.WINDOW_OPEN, atThird.phase)
        assertEquals(99f, atThird.progressPercent, 0.0001f)
    }

    @Test
    fun remainingAndElapsedAreClampedAndConsistent() {
        val plan = Batch.SECOND.planAtMillis
        val before = plan - 5_000L
        val after = plan + 7_000L

        val e1 = OtaEvaluator.evaluate(null, sh.MODEL_BATCH2, before)
        assertEquals(5_000L, e1.remainingMillis)
        assertEquals(0L, e1.elapsedSincePlanMillis)

        val e2 = OtaEvaluator.evaluate(null, sh.MODEL_BATCH2, after)
        assertEquals(0L, e2.remainingMillis)
        assertEquals(7_000L, e2.elapsedSincePlanMillis)

        val e3 = OtaEvaluator.evaluate(null, sh.MODEL_BATCH2, plan)
        assertEquals(0L, e3.remainingMillis)
        assertEquals(0L, e3.elapsedSincePlanMillis)
    }

    @Test
    fun evaluateUsesPassedNowAndDoesNotMutate() {
        // 一条提前恰好 10 天的旧版本记录：确认结论不随 now 变化，但 phase/进度随 now 变化。
        val record = sh.recordWithPush("2026-12-17 00:00:00")
        val before = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 20, 12))
        val after = OtaEvaluator.evaluate(record, sh.MODEL_BATCH1, sh.NOW)
        assertFalse(before.confirmed)
        assertFalse(after.confirmed)
        assertTrue(before.hasOldUpdate)
        assertTrue(after.hasOldUpdate)
        assertEquals(WaitPhase.WAITING, before.phase)
        assertEquals(WaitPhase.WINDOW_OPEN, after.phase)
        assertTrue(before.progressPercent in 0f..99f)
        assertTrue(before.progressPercent < 99f)
        assertEquals(99f, after.progressPercent, 0.0001f)
        assertTrue(before.remainingMillis > 0L)
        assertEquals(0L, after.remainingMillis)
        // 同一 record 在不同 now 下给出不同 phase/进度；record 本身不变。
        assertEquals("2026-12-17 00:00:00", record.pushTimeRaw)
        assertEquals(sh.shanghai(2026, 12, 17), record.pushTimeMillis)

        // 确认只看 pushTime > planAt - 10 天，与传入 now 无关：提前 10 天 + 1 秒即确认。
        val early = sh.recordWithPush("2026-12-17 00:00:01")
        assertTrue(OtaEvaluator.evaluate(early, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 20, 12)).confirmed)
        assertTrue(OtaEvaluator.evaluate(early, sh.MODEL_BATCH1, sh.NOW).confirmed)
        // 计划时刻整点同样确认。
        val atPlan = sh.recordWithPush("2026-12-27 00:00:00")
        assertTrue(OtaEvaluator.evaluate(atPlan, sh.MODEL_BATCH1, sh.shanghai(2026, 12, 27)).confirmed)
        assertTrue(OtaEvaluator.evaluate(atPlan, sh.MODEL_BATCH1, sh.NOW).confirmed)
    }

    // ------------------------------------------------------------ 进度

    @Test
    fun progress_secondBatchAt2026_12_29_12_00_isAbout8_53Percent() {
        val now = sh.shanghai(2026, 12, 29, 12, 0, 0)
        val expected = ((now - Batch.CAMPAIGN_START_MILLIS).toDouble() / (Batch.SECOND.planAtMillis - Batch.CAMPAIGN_START_MILLIS).toDouble()) * 99.0
        val percent = OtaEvaluator.progressPercent(Batch.SECOND.planAtMillis, now, confirmed = false)
        assertEquals(expected.toFloat(), percent, 0.001f)
        // 2026-12-27 → 2027-01-25：216,000,000 / 2,505,600,000 × 99 = 8.53448%。
        assertEquals(8.5345f, percent, 0.001f)
        assertTrue("实际 $percent", percent in 8.45f..8.60f)
        assertEquals(percent, OtaEvaluator.evaluate(null, sh.MODEL_BATCH2, now).progressPercent, 0.0001f)
    }

    @Test
    fun progress_thirdBatchAt2026_12_29_12_00_isAbout4_125Percent() {
        val now = sh.shanghai(2026, 12, 29, 12, 0, 0)
        val expected = ((now - Batch.CAMPAIGN_START_MILLIS).toDouble() / (Batch.THIRD.planAtMillis - Batch.CAMPAIGN_START_MILLIS).toDouble()) * 99.0
        val percent = OtaEvaluator.progressPercent(Batch.THIRD.planAtMillis, now, confirmed = false)
        assertEquals(expected.toFloat(), percent, 0.001f)
        // 2026-12-27 → 2027-02-25：216,000,000 / 5,184,000,000 × 99 = 4.125%。
        assertEquals(4.125f, percent, 0.001f)
        assertTrue("实际 $percent", percent in 4.0f..4.25f)
        assertEquals(percent, OtaEvaluator.evaluate(null, sh.MODEL_BATCH3, now).progressPercent, 0.0001f)
    }

    @Test
    fun progress_capsAt99UntilConfirmed_then100() {
        val secondPlan = Batch.SECOND.planAtMillis
        // 开闸后未确认恒为 99（无论过了多久）。
        assertEquals(99f, OtaEvaluator.progressPercent(secondPlan, secondPlan, confirmed = false), 0.0001f)
        assertEquals(99f, OtaEvaluator.progressPercent(secondPlan, secondPlan + 1, confirmed = false), 0.0001f)
        assertEquals(99f, OtaEvaluator.progressPercent(secondPlan, sh.shanghai(2030, 1, 1), confirmed = false), 0.0001f)
        // 确认后 100（即使时间还在计划前）。
        assertEquals(100f, OtaEvaluator.progressPercent(secondPlan, sh.shanghai(2026, 12, 1), confirmed = true), 0.0001f)
        assertEquals(100f, OtaEvaluator.progressPercent(secondPlan, secondPlan + 1, confirmed = true), 0.0001f)

        // 第一批：开闸前 0，开闸后未确认 99，确认后 100。
        val firstPlan = Batch.FIRST.planAtMillis
        assertEquals(0f, OtaEvaluator.progressPercent(firstPlan, firstPlan - 1, confirmed = false), 0.0001f)
        assertEquals(0f, OtaEvaluator.progressPercent(firstPlan, sh.shanghai(2026, 1, 1), confirmed = false), 0.0001f)
        assertEquals(99f, OtaEvaluator.progressPercent(firstPlan, firstPlan, confirmed = false), 0.0001f)
        assertEquals(99f, OtaEvaluator.progressPercent(firstPlan, sh.NOW, confirmed = false), 0.0001f)
        assertEquals(100f, OtaEvaluator.progressPercent(firstPlan, sh.NOW, confirmed = true), 0.0001f)

        // 活动起点之前（第二批）钳制到 0。
        assertEquals(0f, OtaEvaluator.progressPercent(secondPlan, Batch.CAMPAIGN_START_MILLIS, confirmed = false), 0.0001f)
        assertEquals(0f, OtaEvaluator.progressPercent(secondPlan, sh.shanghai(2026, 11, 1), confirmed = false), 0.0001f)
        // 计划时刻前 1 分钟仍严格小于 99；前 1ms 受 Float 精度影响可能舍入为 99.0f，但绝不超 99。
        assertTrue(OtaEvaluator.progressPercent(secondPlan, secondPlan - 60_000L, confirmed = false) < 99f)
        assertTrue(OtaEvaluator.progressPercent(secondPlan, secondPlan - 1, confirmed = false) in 0f..99f)
    }

    @Test
    fun progress_isMonotonicBeforePlan_andNeverExceeds99WhenUnconfirmed() {
        val plan = Batch.THIRD.planAtMillis
        var previous = -1f
        var t = Batch.CAMPAIGN_START_MILLIS
        while (t < plan) {
            val p = OtaEvaluator.progressPercent(plan, t, confirmed = false)
            assertTrue("未确认进度不得超过 99：$p", p in 0f..99f)
            assertTrue("进度应单调不减：prev=$previous now=$p", p >= previous)
            previous = p
            t += 24L * 3_600_000L
        }
        // 确认后 100。
        assertEquals(100f, OtaEvaluator.progressPercent(plan, plan - 1, confirmed = true), 0.0001f)
    }

    // ------------------------------------------------------------ 庆祝 key

    @Test
    fun confirmKey_isStableNonEmptyAndHidesVin() {
        val profile = VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH1.id, sh.NOW)
        val record = sh.recordWithPush("2026-12-27 00:00:00", version = "V1.5.0")
        val key = OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, record)
        assertNotNull(key)
        assertTrue(key!!.startsWith("ota-"))
        assertTrue(key.length >= 20)
        assertFalse("key 不应包含明文 VIN", key.contains(sh.TEST_VIN))
        assertFalse(key.contains(sh.TEST_VIN.take(8)))
        // 稳定：重复调用、不同时刻都相同。
        assertEquals(key, OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, record))
        assertEquals(key, OtaEvaluator.confirmKey(profile.copy(boundAtMillis = 123L), sh.MODEL_BATCH1, record))
        // 不同 VIN / 车型 / 版本 / 推送时间 → 不同 key。
        val otherVinProfile = VehicleProfile("LC0TEST0000000002", sh.MODEL_BATCH1.id, sh.NOW)
        assertNotEquals(key, OtaEvaluator.confirmKey(otherVinProfile, sh.MODEL_BATCH1, record))
        assertNotEquals(key, OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, record.copy(version = "V1.6.0")))
        assertNotEquals(key, OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, record.copy(pushTimeMillis = sh.shanghai(2026, 12, 28))))
        val otherModel = VehicleCatalog.byId("dynasty_song_pro_dmi")!!
        assertNotEquals(key, OtaEvaluator.confirmKey(profile, otherModel, record))

        // 提前不足 10 天的新版本同样生成稳定 key；与计划整点的 key 不同。
        val earlyRecord = sh.recordAt(sh.MODEL_BATCH1.batch.planAtMillis - OtaEvaluator.EARLY_WINDOW_MILLIS + 1)
        val earlyKey = OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, earlyRecord)
        assertNotNull(earlyKey)
        assertEquals(earlyKey, OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH1, earlyRecord))
        assertNotEquals(key, earlyKey)
    }

    @Test
    fun confirmKey_isNullForOldUnverifiableNoUpdateOrMissingRecord() {
        val profile = VehicleProfile(sh.TEST_VIN, sh.MODEL_BATCH2.id, sh.NOW)
        // 旧版本（真实测试 VIN 响应）→ null。
        assertNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, sh.oldVersionRecord()))
        // 无更新 → null。
        assertNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, sh.noUpdateRecord()))
        // 日期乱码/缺失 → null。
        assertNull(
            OtaEvaluator.confirmKey(
                profile,
                sh.MODEL_BATCH2,
                OtaRecord(hasUpdate = true, version = "V9", pushTimeRaw = "???"),
            )
        )
        assertNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, OtaRecord(hasUpdate = true, version = "V9")))
        // 不存在记录 → null。
        assertNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, null))
        // has_update=false 即使带了未来日期也不确认。
        assertNull(
            OtaEvaluator.confirmKey(
                profile,
                sh.MODEL_BATCH2,
                OtaRecord(hasUpdate = false, version = "V9", pushTimeRaw = "2027-02-01 00:00:00"),
            )
        )
        // 提前恰好 10 天整（2027-01-15 00:00:00）→ 旧版本 null；+1ms → 非空。
        val threshold = Batch.SECOND.planAtMillis - OtaEvaluator.EARLY_WINDOW_MILLIS
        assertNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, sh.recordAt(threshold)))
        assertNotNull(OtaEvaluator.confirmKey(profile, sh.MODEL_BATCH2, sh.recordAt(threshold + 1)))
    }

    @Test
    fun confirmKey_nonNullExactlyWhenEvaluationConfirms() {
        val model = sh.MODEL_BATCH1
        val profile = VehicleProfile(sh.TEST_VIN, model.id, sh.NOW)
        val cases = listOf(
            sh.oldVersionRecord(),
            sh.noUpdateRecord(),
            sh.recordWithPush("2026-12-16 23:59:59"), // 早于 10 天窗口：旧
            sh.recordWithPush("2026-12-17 00:00:00"), // 恰好提前 10 天：旧
            sh.recordWithPush("2026-12-17 00:00:01"), // 提前不足 10 天：新
            sh.recordWithPush("2026-12-26 23:59:59"),
            sh.recordWithPush("2026-12-27 00:00:00"),
            sh.recordWithPush("2026-12-28 10:00:00"),
            OtaRecord(hasUpdate = true, version = "V1.5.0", pushTimeRaw = "garbage"),
            OtaRecord(hasUpdate = false, version = "V1.5.0", pushTimeRaw = "2026-12-28 10:00:00"),
        )
        for (record in cases) {
            val confirmed = OtaEvaluator.evaluate(record, model, sh.NOW).confirmed
            val key = OtaEvaluator.confirmKey(profile, model, record)
            assertEquals("confirmKey 非空当且仅当确认: $record", confirmed, key != null)
        }
    }
}
