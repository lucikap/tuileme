package com.androidlab.tuileme.data

/**
 * 一款支持本次 OTA 升级的车型。
 *
 * @property id 稳定英文 id（持久化用，发布后不可改）。
 * @property name 仅车型名，例如「汉」「D9」「海豹06 DM」。
 */
data class VehicleModel(
    val id: String,
    val name: String,
    val brand: Brand,
    val batch: Batch,
) {
    /**
     * 展示用全名：
     * - 王朝网 / 海洋网：「王朝网 · 汉」「海洋网 · 海豹06 DM」
     * - 腾势 / 方程豹：「腾势 D9」「方程豹 钛7」
     */
    val fullName: String
        get() = when (brand) {
            Brand.DYNASTY, Brand.OCEAN -> "${brand.label} · $name"
            Brand.DENZA, Brand.FANGCHENGBAO -> "${brand.label} $name"
        }
}

/**
 * 完整车型目录：34 款，第一批 5 / 第二批 13 / 第三批 16。
 *
 * 名称与批次严格按 docs/CORE_CONTRACT.md 第 2 节；`all` 的顺序即批次内展示顺序。
 * `groupedByBrand` 按 [Brand] 枚举顺序（王朝网 → 海洋网 → 腾势 → 方程豹）分组并省略空品牌。
 * 说明：宋Pro 的统一展示名为「宋Pro DM-i」；海豹07 与 第二代海豹07 均保留；
 * 海狮 = sealion，海豹 = seal（id 命名约定）。
 */
object VehicleCatalog {

    val all: List<VehicleModel> = listOf(
        // ------------------------------ 第一批（5 款，2026-12-27 已开启）
        VehicleModel("fangchengbao_ti7", "钛7", Brand.FANGCHENGBAO, Batch.FIRST),
        VehicleModel("dynasty_han", "汉", Brand.DYNASTY, Batch.FIRST),
        VehicleModel("dynasty_song_pro_dmi", "宋Pro DM-i", Brand.DYNASTY, Batch.FIRST),
        VehicleModel("ocean_dolphin", "海豚", Brand.OCEAN, Batch.FIRST),
        VehicleModel("ocean_sealion06", "海狮06", Brand.OCEAN, Batch.FIRST),

        // ------------------------------ 第二批（13 款，2027-01-25 按每月 25 日估算）
        VehicleModel("fangchengbao_ti3", "钛3", Brand.FANGCHENGBAO, Batch.SECOND),
        VehicleModel("dynasty_tang_ev_gen3", "第三代唐EV", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("dynasty_yuan_up", "元UP", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("dynasty_song_l_dm", "宋L DM", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("dynasty_qin_l_dm", "秦L DM", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("dynasty_qin_l_ev", "秦L EV", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("dynasty_qin_max", "秦MAX", Brand.DYNASTY, Batch.SECOND),
        VehicleModel("ocean_seal06_dm", "海豹06 DM", Brand.OCEAN, Batch.SECOND),
        VehicleModel("ocean_seal06_ev", "海豹06 EV", Brand.OCEAN, Batch.SECOND),
        VehicleModel("ocean_seal06_gt", "海豹06GT", Brand.OCEAN, Batch.SECOND),
        VehicleModel("ocean_sealion05_ev", "海狮05 EV", Brand.OCEAN, Batch.SECOND),
        VehicleModel("ocean_seagull", "海鸥", Brand.OCEAN, Batch.SECOND),
        VehicleModel("ocean_song_plus", "宋PLUS", Brand.OCEAN, Batch.SECOND),

        // ------------------------------ 第三批（16 款，2027-02-25 按每月 25 日估算）
        VehicleModel("denza_d9", "D9", Brand.DENZA, Batch.THIRD),
        VehicleModel("denza_n7", "N7", Brand.DENZA, Batch.THIRD),
        VehicleModel("fangchengbao_bao5", "豹5", Brand.FANGCHENGBAO, Batch.THIRD),
        VehicleModel("dynasty_tang_dm", "唐DM", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("dynasty_song_ultra", "宋Ultra", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("dynasty_qin_plus", "秦PLUS", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("dynasty_yuan_plus", "元PLUS", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("dynasty_xia", "夏", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("dynasty_song_l_ev", "宋L EV", Brand.DYNASTY, Batch.THIRD),
        VehicleModel("ocean_seal_ev", "海豹EV", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_seal07", "海豹07", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_seal07_gen2", "第二代海豹07", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_seal05_dm", "海豹05 DM", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_sealion07_dm", "海狮07 DM", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_sealion07_ev", "海狮07 EV", Brand.OCEAN, Batch.THIRD),
        VehicleModel("ocean_sealion05_dm", "海狮05 DM", Brand.OCEAN, Batch.THIRD),
    )

    private val byIdMap: Map<String, VehicleModel> = all.associateBy { it.id }

    /** 按稳定 id 查找；不存在返回 null。 */
    fun byId(id: String): VehicleModel? = byIdMap[id]

    /** 某批次全部车型（按目录内顺序）。 */
    fun byBatch(batch: Batch): List<VehicleModel> = all.filter { it.batch == batch }

    /** 某品牌全部车型（按目录内顺序）；additive helper，UI 可按需使用。 */
    fun byBrand(brand: Brand): List<VehicleModel> = all.filter { it.brand == brand }

    /**
     * 某批次按品牌分组，按 [Brand] 枚举顺序（王朝网 → 海洋网 → 腾势 → 方程豹），省略该批次没有车型的品牌。
     * 可直接用于引导页的分组列表。
     */
    fun groupedByBrand(batch: Batch): List<Pair<Brand, List<VehicleModel>>> {
        val inBatch = byBatch(batch)
        return Brand.entries.mapNotNull { brand ->
            val models = inBatch.filter { it.brand == brand }
            if (models.isEmpty()) null else brand to models
        }
    }

    /** 某批次车型数量（第一批 5 / 第二批 13 / 第三批 16）。 */
    fun countByBatch(batch: Batch): Int = all.count { it.batch == batch }
}
