package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SharedPreferences 里 record 的 JSON 编解码（org.json；JVM 单测用真实 org.json 依赖）。 */
class OtaRecordCodecTest {

    @Test
    fun roundTrip_fullRecord() {
        val original = TestFixtures.oldVersionRecord()
        val encoded = OtaRecordCodec.encode(original)
        assertTrue(encoded.contains("V1.4.0"))
        val decoded = OtaRecordCodec.decode(encoded)
        assertEquals(original, decoded)
        // 解出的 record 判定结果与原 record 一致（旧版本仍不确认）。
        assertEquals(
            OtaEvaluator.evaluate(original, TestFixtures.MODEL_BATCH1, TestFixtures.NOW),
            OtaEvaluator.evaluate(decoded, TestFixtures.MODEL_BATCH1, TestFixtures.NOW),
        )
    }

    @Test
    fun roundTrip_noUpdateRecord_withNullPushTime() {
        val original = TestFixtures.noUpdateRecord()
        val decoded = OtaRecordCodec.decode(OtaRecordCodec.encode(original))
        assertEquals(original, decoded)
        assertNull(decoded!!.pushTimeMillis)
        assertFalse(decoded.hasUpdate)
    }

    @Test
    fun roundTrip_confirmedRecord() {
        // 提前不足 10 天的推送（提前 9 天 23:59:59）也属于新版本：编解码往返后仍确认。
        val original = TestFixtures.recordWithPush("2026-12-17 00:00:01", version = "V1.5.0")
        val decoded = OtaRecordCodec.decode(OtaRecordCodec.encode(original))
        assertNotNull(decoded)
        assertEquals(original, decoded)
        val eval = OtaEvaluator.evaluate(decoded, TestFixtures.MODEL_BATCH1, TestFixtures.NOW)
        assertTrue(eval.confirmed)
        assertEquals(WaitPhase.CONFIRMED, eval.phase)
        assertEquals(100f, eval.progressPercent, 0.0001f)

        // 恰好提前 10 天（2026-12-17 00:00:00）仍为旧版本：往返后判定不变。
        val oldBoundary = TestFixtures.recordWithPush("2026-12-17 00:00:00", version = "V1.5.0")
        val decodedOld = OtaRecordCodec.decode(OtaRecordCodec.encode(oldBoundary))
        assertEquals(oldBoundary, decodedOld)
        val oldEval = OtaEvaluator.evaluate(decodedOld, TestFixtures.MODEL_BATCH1, TestFixtures.NOW)
        assertFalse(oldEval.confirmed)
        assertTrue(oldEval.hasOldUpdate)
    }

    @Test
    fun decode_blankOrCorruptReturnsNullInsteadOfCrashing() {
        assertNull(OtaRecordCodec.decode(null))
        assertNull(OtaRecordCodec.decode(""))
        assertNull(OtaRecordCodec.decode("   "))
        assertNull(OtaRecordCodec.decode("not json at all"))
        assertNull(OtaRecordCodec.decode("{"))
        assertNull(OtaRecordCodec.decode("[1,2,3]"))
    }

    @Test
    fun decode_missingOptionalFieldsUsesDefaults() {
        val decoded = OtaRecordCodec.decode("""{"hasUpdate":true}""")
        assertNotNull(decoded)
        assertEquals(
            OtaRecord(hasUpdate = true),
            decoded,
        )
        assertNull(decoded!!.pushTimeMillis)
        assertNull(OtaRecordCodec.decode("""{"hasUpdate":false,"pushTimeMillis":null}""")!!.pushTimeMillis)
    }
}
