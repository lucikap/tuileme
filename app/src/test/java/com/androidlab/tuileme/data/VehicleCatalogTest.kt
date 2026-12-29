package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 契约 §4：车型目录 34 款、批次 5/13/16、品牌分布、id 唯一稳定、名称一致。 */
class VehicleCatalogTest {

    @Test
    fun totalIs34() {
        assertEquals(34, VehicleCatalog.all.size)
    }

    @Test
    fun batchCountsAre5_13_16() {
        assertEquals(5, VehicleCatalog.countByBatch(Batch.FIRST))
        assertEquals(13, VehicleCatalog.countByBatch(Batch.SECOND))
        assertEquals(16, VehicleCatalog.countByBatch(Batch.THIRD))
        assertEquals(5, VehicleCatalog.byBatch(Batch.FIRST).size)
        assertEquals(13, VehicleCatalog.byBatch(Batch.SECOND).size)
        assertEquals(16, VehicleCatalog.byBatch(Batch.THIRD).size)
        assertEquals(34, Batch.all().sumOf { VehicleCatalog.countByBatch(it) })
    }

    @Test
    fun brandDistributionIsCorrect() {
        // 全量：王朝网 14、海洋网 15、腾势 2、方程豹 3。
        assertEquals(14, VehicleCatalog.all.count { it.brand == Brand.DYNASTY })
        assertEquals(15, VehicleCatalog.all.count { it.brand == Brand.OCEAN })
        assertEquals(2, VehicleCatalog.all.count { it.brand == Brand.DENZA })
        assertEquals(3, VehicleCatalog.all.count { it.brand == Brand.FANGCHENGBAO })

        // 第一批：王朝 2、海洋 2、方程豹 1。
        assertEquals(
            mapOf(Brand.DYNASTY to 2, Brand.OCEAN to 2, Brand.FANGCHENGBAO to 1),
            VehicleCatalog.byBatch(Batch.FIRST).groupingBy { it.brand }.eachCount(),
        )
        // 第二批：王朝 6、海洋 6、方程豹 1。
        assertEquals(
            mapOf(Brand.DYNASTY to 6, Brand.OCEAN to 6, Brand.FANGCHENGBAO to 1),
            VehicleCatalog.byBatch(Batch.SECOND).groupingBy { it.brand }.eachCount(),
        )
        // 第三批：王朝 6、海洋 7、腾势 2、方程豹 1。
        assertEquals(
            mapOf(Brand.DYNASTY to 6, Brand.OCEAN to 7, Brand.DENZA to 2, Brand.FANGCHENGBAO to 1),
            VehicleCatalog.byBatch(Batch.THIRD).groupingBy { it.brand }.eachCount(),
        )
    }

    @Test
    fun idsAreUniqueStableAndResolvable() {
        val ids = VehicleCatalog.all.map { it.id }
        assertEquals(34, ids.toSet().size)
        assertTrue(ids.all { it.isNotBlank() })
        assertTrue(ids.all { Regex("^[a-z0-9_]+$").matches(it) })
        for (model in VehicleCatalog.all) {
            assertSame("byId 应返回同一对象: ${model.id}", model, VehicleCatalog.byId(model.id))
            assertEquals(model.id, VehicleCatalog.byId(model.id)?.id)
        }
        assertNull(VehicleCatalog.byId("not_a_real_model"))
        assertNull(VehicleCatalog.byId(""))
        // 重复查询稳定。
        assertEquals(VehicleCatalog.byId("dynasty_han"), VehicleCatalog.byId("dynasty_han"))
    }

    @Test
    fun firstBatchNamesMatchContract() {
        val models = VehicleCatalog.byBatch(Batch.FIRST)
        assertEquals(
            listOf("方程豹 钛7", "王朝网 · 汉", "王朝网 · 宋Pro DM-i", "海洋网 · 海豚", "海洋网 · 海狮06"),
            models.map { it.fullName },
        )
        assertEquals(Brand.FANGCHENGBAO, models[0].brand)
        assertEquals(Batch.FIRST, models[0].batch)
        // 宋Pro 统一用「宋Pro DM-i」，不能简写成「宋Pro」。
        assertTrue(models.any { it.name == "宋Pro DM-i" })
        assertFalse(models.any { it.name == "宋Pro" })
    }

    @Test
    fun secondBatchNamesMatchContract() {
        val models = VehicleCatalog.byBatch(Batch.SECOND)
        assertEquals(
            listOf(
                "方程豹 钛3",
                "王朝网 · 第三代唐EV",
                "王朝网 · 元UP",
                "王朝网 · 宋L DM",
                "王朝网 · 秦L DM",
                "王朝网 · 秦L EV",
                "王朝网 · 秦MAX",
                "海洋网 · 海豹06 DM",
                "海洋网 · 海豹06 EV",
                "海洋网 · 海豹06GT",
                "海洋网 · 海狮05 EV",
                "海洋网 · 海鸥",
                "海洋网 · 宋PLUS",
            ),
            models.map { it.fullName },
        )
    }

    @Test
    fun thirdBatchNamesMatchContract() {
        val models = VehicleCatalog.byBatch(Batch.THIRD)
        assertEquals(
            listOf(
                "腾势 D9",
                "腾势 N7",
                "方程豹 豹5",
                "王朝网 · 唐DM",
                "王朝网 · 宋Ultra",
                "王朝网 · 秦PLUS",
                "王朝网 · 元PLUS",
                "王朝网 · 夏",
                "王朝网 · 宋L EV",
                "海洋网 · 海豹EV",
                "海洋网 · 海豹07",
                "海洋网 · 第二代海豹07",
                "海洋网 · 海豹05 DM",
                "海洋网 · 海狮07 DM",
                "海洋网 · 海狮07 EV",
                "海洋网 · 海狮05 DM",
            ),
            models.map { it.fullName },
        )
    }

    @Test
    fun seal07AndSecondGenerationSeal07BothKept() {
        val third = VehicleCatalog.byBatch(Batch.THIRD)
        val seal07 = third.filter { it.name == "海豹07" }
        val seal07Gen2 = third.filter { it.name == "第二代海豹07" }
        assertEquals(1, seal07.size)
        assertEquals(1, seal07Gen2.size)
        assertEquals(Brand.OCEAN, seal07[0].brand)
        assertEquals(Brand.OCEAN, seal07Gen2[0].brand)
        assertTrue(seal07[0].id != seal07Gen2[0].id)
    }

    @Test
    fun allNamesAreUniqueWithinBrand() {
        // 同一品牌内不允许重名（不同品牌可同名，如海豹系列）。
        for (brand in Brand.entries) {
            val names = VehicleCatalog.all.filter { it.brand == brand }.map { it.name }
            assertEquals("$brand 内车型名重复", names.size, names.toSet().size)
        }
    }

    @Test
    fun denzaAndFangchengbaoFullNamesUseSpace() {
        assertEquals("腾势 D9", VehicleCatalog.byId("denza_d9")!!.fullName)
        assertEquals("腾势 N7", VehicleCatalog.byId("denza_n7")!!.fullName)
        assertEquals("方程豹 钛7", VehicleCatalog.byId("fangchengbao_ti7")!!.fullName)
        assertEquals("方程豹 钛3", VehicleCatalog.byId("fangchengbao_ti3")!!.fullName)
        assertEquals("方程豹 豹5", VehicleCatalog.byId("fangchengbao_bao5")!!.fullName)
        // 王朝/海洋用「·」连接。
        assertEquals("王朝网 · 汉", VehicleCatalog.byId("dynasty_han")!!.fullName)
        assertEquals("海洋网 · 海豹06 DM", VehicleCatalog.byId("ocean_seal06_dm")!!.fullName)
    }

    @Test
    fun groupedByBrandCoversAllModelsInBrandOrder() {
        for (batch in Batch.all()) {
            val grouped = VehicleCatalog.groupedByBrand(batch)
            val brands = grouped.map { it.first }
            // 品牌顺序 = 枚举顺序，且只出现该批次有车型的品牌，无空组。
            assertEquals(brands.sortedBy { it.ordinal }, brands)
            assertTrue(brands.all { brand -> grouped.first { it.first == brand }.second.isNotEmpty() })
            // 目录 `all` 按契约批次列表顺序（方程豹可能在前），分组后按品牌顺序重排：
            // 集合一致、无遗漏无重复；每个品牌组内保持目录原有相对顺序。
            val groupedModels = grouped.flatMap { it.second }
            assertEquals(VehicleCatalog.countByBatch(batch), groupedModels.size)
            assertEquals(VehicleCatalog.byBatch(batch).map { it.id }.toSet(), groupedModels.map { it.id }.toSet())
            for ((brand, models) in grouped) {
                assertEquals(VehicleCatalog.byBatch(batch).filter { it.brand == brand }.map { it.id }, models.map { it.id })
                assertTrue(models.all { it.brand == brand })
                assertTrue(models.all { it.batch == batch })
            }
            assertEquals(VehicleCatalog.countByBatch(batch), grouped.sumOf { it.second.size })
        }
        assertEquals(
            listOf(Brand.DYNASTY, Brand.OCEAN, Brand.FANGCHENGBAO),
            VehicleCatalog.groupedByBrand(Batch.FIRST).map { it.first },
        )
        assertEquals(
            listOf(Brand.DYNASTY, Brand.OCEAN, Brand.FANGCHENGBAO),
            VehicleCatalog.groupedByBrand(Batch.SECOND).map { it.first },
        )
        assertEquals(
            listOf(Brand.DYNASTY, Brand.OCEAN, Brand.DENZA, Brand.FANGCHENGBAO),
            VehicleCatalog.groupedByBrand(Batch.THIRD).map { it.first },
        )
    }

    @Test
    fun batchMetadataMatchesContract() {
        assertEquals(3, Batch.all().size)
        assertTrue(Batch.all().containsAll(listOf(Batch.FIRST, Batch.SECOND, Batch.THIRD)))
        assertEquals(Batch.FIRST, Batch.fromNumber(1))
        assertEquals(Batch.SECOND, Batch.fromNumber(2))
        assertEquals(Batch.THIRD, Batch.fromNumber(3))
        assertNull(Batch.fromNumber(0))
        assertNull(Batch.fromNumber(4))
        assertNull(Batch.fromNumber(-1))

        assertEquals("第一批", Batch.FIRST.title)
        assertEquals("第二批", Batch.SECOND.title)
        assertEquals("第三批", Batch.THIRD.title)
        assertEquals("2026.12.27", Batch.FIRST.dateLabel)
        assertEquals("2027.01.25", Batch.SECOND.dateLabel)
        assertEquals("2027.02.25", Batch.THIRD.dateLabel)
        assertEquals("已于 2026.12.27 开启", Batch.FIRST.planText)
        assertEquals("预计 2027.01.25 开启", Batch.SECOND.planText)
        assertEquals("预计 2027.02.25 开启", Batch.THIRD.planText)
        assertFalse(Batch.FIRST.isEstimated)
        assertTrue(Batch.SECOND.isEstimated)
        assertTrue(Batch.THIRD.isEstimated)
    }

    @Test
    fun planTimesAreMidnightShanghai() {
        assertEquals(TestFixtures.shanghai(2026, 12, 27), Batch.FIRST.planAtMillis)
        assertEquals(TestFixtures.shanghai(2027, 1, 25), Batch.SECOND.planAtMillis)
        assertEquals(TestFixtures.shanghai(2027, 2, 25), Batch.THIRD.planAtMillis)
        assertEquals(Batch.FIRST.planAtMillis, Batch.CAMPAIGN_START_MILLIS)

        // 与已知 epoch 常量一致：2026-12-27 00:00 +08:00 == 2026-12-26 16:00 UTC。
        assertEquals(1_798_300_800_000L, Batch.CAMPAIGN_START_MILLIS)
        assertEquals(1_800_806_400_000L, Batch.SECOND.planAtMillis)
        assertEquals(1_803_484_800_000L, Batch.THIRD.planAtMillis)
        assertEquals(
            java.time.Instant.parse("2026-12-26T16:00:00Z").toEpochMilli(),
            Batch.FIRST.planAtMillis,
        )
        assertEquals(
            java.time.Instant.parse("2027-01-24T16:00:00Z").toEpochMilli(),
            Batch.SECOND.planAtMillis,
        )
        assertEquals(
            java.time.Instant.parse("2027-02-24T16:00:00Z").toEpochMilli(),
            Batch.THIRD.planAtMillis,
        )
    }

    @Test
    fun everyModelHasLabelAndSaneBatch() {
        for (model in VehicleCatalog.all) {
            assertNotNull(model.id)
            assertNotNull(model.name)
            assertTrue(model.name.isNotBlank())
            assertTrue(model.brand.label.isNotBlank())
            assertTrue(model.fullName.contains(model.name))
            assertTrue(model.fullName.contains(model.brand.label))
            assertEquals(TestFixtures.shanghai(2026, 12, 27), VehicleCatalog.byId("dynasty_han")!!.batch.planAtMillis)
        }
    }
}
