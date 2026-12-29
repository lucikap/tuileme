# 数据与规则契约（core）

> 包名：`com.androidlab.tuileme`。所有 core 类位于 `com.androidlab.tuileme.data`。
> 实现者：`core-api`。**其他 UI 模块按本契约调用，不要各自复制一套 OTA 规则。**
> core 不依赖 UI、不依赖 Service；不要修改 `app/build.gradle.kts`、主题/颜色、Manifest。

## 1. 真实接口（已在 2026-12-29 实测）

来源：`https://csccim.byd.com/H5/mobile/otaQuery` 的 SPA chunk `chunk-de262ca0.50cbc70c.js`。

1) 取加密串：`POST {base}?s=Customer.SanFang.getOtaEncryptStr`，表单 `param=<VIN>`。返回：
`{"ret":200,"data":{"code":0,"msg":"success","data":{"encryptData":"<JWT>"}},"msg":"","request_id":"..."}`
2) 查 OTA：`POST {base}?s=Customer.SanFang.getOtaUpdateInfo`，表单 `vin=<VIN>&encryptData=<JWT>`。返回：
`{"ret":200,"data":{"brand":"byd","vin":"LC0TEST0000000001","has_update":true,"title":"您的车辆可升级OTA","content":"本次车辆升级版本：V1.4.0","content_one":"预估推送时间：2026年10月19日,开始分批推送","version":"V1.4.0","push_time":"2026-10-19 00:00:00"},"msg":"","request_id":"..."}`
无更新时：`{"ret":200,"data":{"has_update":false,"title":"车辆不在本次升级范围","content":"系统数据同步存在延迟，可持续关注官方OTA升级通知","version":"","push_time":""},"msg":"","request_id":"..."}`
异常：`ret != 200`（如 40011/40013/40014/40015/40016），以及外层 HTTP 错误。JWT 约 10 分钟过期；`40015` 时重新取加密串并重试，最多 2 次。

**品牌域名（实测或从官方 H5 确认）**：

- `Brand.DYNASTY` / `Brand.OCEAN` → base `https://csccim.byd.com/`，Referer `https://csccim.byd.com/H5/mobile/otaQuery`，Origin `https://csccim.byd.com`。
- `Brand.DENZA` → base `https://csccim.tengshiauto.com/`，Referer `https://csccim.tengshiauto.com/H5/mobile/otaQuery`，Origin `https://csccim.tengshiauto.com`。
- `Brand.FANGCHENGBAO` → base `https://csccopen.fangchengbao.com/im/`，Referer `https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery`，Origin `https://csccopen.fangchengbao.com`。

请求头：浏览器 UA（Android Chrome mobile 即可）、`Content-Type: application/x-www-form-urlencoded; charset=UTF-8`、`Accept: application/json, text/plain, */*`、`X-Requested-With: XMLHttpRequest`、Referer、Origin、`Accept-Encoding: identity`。用 `HttpURLConnection` 即可，超时 15s。**不要打印完整 VIN 到日志**（日志最多打品牌/状态码/耗时）。

测试样例：`LC0TEST0000000001`（**合成占位**；实测时你提供的真实 VIN 已按要求从软件/测试/文档移除，不复述）。实测官方返回字段：`has_update=true, version=V1.4.0, push_time=2026-10-19 00:00:00`；夹具中的 VIN 字段已替换为合成值。由于早于本批提前窗口，**必须判为尚未推送（旧版本）**，不得出现祝贺/蓝态。
无更新参考：`00000000000000000` 实测返回 `has_update=false`；`LC0TEST0000000002` 是替换后的合成占位（原实测 VIN 已移除，仅用于夹具，不代表真实查询结果）。

## 2. 车型与批次（必须完全覆盖，共 34 款）

计划时刻（Asia/Shanghai）：

- 第一批：`2026-12-27 00:00:00`，官方已开启。5 款：方程豹 钛7；王朝网 汉、宋Pro DM-i；海洋网 海豚、海狮06。
- 第二批：`2027-01-25 00:00:00`（1 月按每月 25 日估算，必须标注预估）。13 款：方程豹 钛3；王朝网 第三代唐EV、元UP、宋L DM、秦L DM、秦L EV、秦MAX；海洋网 海豹06 DM、海豹06 EV、海豹06GT、海狮05 EV、海鸥、宋PLUS。
- 第三批：`2027-02-25 00:00:00`（2 月按每月 25 日估算，必须标注预估）。16 款：腾势 D9、N7；方程豹 豹5；王朝网 唐DM、宋Ultra、秦PLUS、元PLUS、夏、宋L EV；海洋网 海豹EV、海豹07、第二代海豹07、海豹05 DM、海狮07 DM、海狮07 EV、海狮05 DM。

> 第二轮更新（2026-12-29）：「月底」统一按**每月 25 日**估算；第二/三批计划时刻分别为 `2027-01-25 00:00:00` / `2027-02-25 00:00:00`；第一批保持官方 `2026-12-27 00:00:00`。

必须提供以下签名（字段名、类型、包名保持一致；实现细节可加，但不要改这些名字）：

```kotlin
package com.androidlab.tuileme.data

enum class Brand(val label: String) { DYNASTY("王朝网"), OCEAN("海洋网"), DENZA("腾势"), FANGCHENGBAO("方程豹") }

enum class Batch(
    val number: Int,
    val title: String,          // "第一批" / "第二批" / "第三批"
    val planAtMillis: Long,     // Asia/Shanghai 的 00:00:00 对应 epoch millis
    val dateLabel: String,      // "2026.12.27" / "2027.01.25" / "2027.02.25"
    val planText: String,       // "已于 2026.12.27 开启" / "预计 2027.01.25 开启" / "预计 2027.02.25 开启"
    val isEstimated: Boolean    // 第一批 false；第二、三批 true
) {
    companion object {
        const val CAMPAIGN_START_MILLIS: Long = /* 2026-12-27 00:00:00 Asia/Shanghai */
        fun fromNumber(number: Int): Batch?
        fun all(): List<Batch>
    }
}

data class VehicleModel(
    val id: String,            // 稳定英文 id，例如 dynasty_han / ocean_seal06_dm，持久化用
    val name: String,          // 仅车型名，例如 "汉" / "D9" / "海豹06 DM"
    val brand: Brand,
    val batch: Batch
) {
    val fullName: String       // 展示用，例如 "王朝网 · 汉" / "腾势 D9" / "方程豹 钛7"
}

object VehicleCatalog {
    val all: List<VehicleModel>
    fun byId(id: String): VehicleModel?
    fun byBatch(batch: Batch): List<VehicleModel>
    fun groupedByBrand(batch: Batch): List<Pair<Brand, List<VehicleModel>>>
    fun countByBatch(batch: Batch): Int
}

data class VehicleProfile(val vin: String, val modelId: String, val boundAtMillis: Long)

object VinValidator {
    fun normalize(raw: String): String   // trim + uppercase(Locale.ROOT)
    fun isValid(raw: String): Boolean    // ^[A-Z0-9]{17}$
    fun mask(vin: String): String        // 例如 "LC0TE••••••••0001"（前 5 后 4）
}

data class OtaRecord(
    val hasUpdate: Boolean,
    val version: String = "",
    val pushTimeRaw: String = "",
    val pushTimeMillis: Long? = null,
    val title: String = "",
    val content: String = "",
    val contentOne: String = "",
    val brand: String = "",
    val vin: String = ""
)

enum class WaitPhase { NO_QUERY, WAITING, WINDOW_OPEN, CONFIRMED }

data class OtaEvaluation(
    val phase: WaitPhase,
    val planAtMillis: Long,
    val nowMillis: Long,
    val remainingMillis: Long,           // max(0, planAt - now)
    val elapsedSincePlanMillis: Long,    // max(0, now - planAt)
    val progressPercent: Float,          // 0..100；未确认最多 99.0；确认后 100.0
    val hasOldUpdate: Boolean,           // has_update=true 且 push_time 早于 planAt（旧版本，不算推送）
    val hasUnverifiableUpdate: Boolean,  // has_update=true 但 push_time 缺失/无法解析（保守算没推）
    val version: String,
    val pushTimeRaw: String,
    val confirmed: Boolean
)

object OtaEvaluator {
    fun evaluate(record: OtaRecord?, model: VehicleModel, nowMillis: Long): OtaEvaluation
    fun parsePushTime(raw: String?): Long?
    fun progressPercent(planAtMillis: Long, nowMillis: Long, confirmed: Boolean): Float
    fun confirmKey(profile: VehicleProfile, model: VehicleModel, record: OtaRecord?): String?
}

data class OtaStateSnapshot(
    val profile: VehicleProfile?,
    val model: VehicleModel?,
    val batch: Batch?,
    val evaluation: OtaEvaluation?,       // 无 profile/model 时为 null
    val record: OtaRecord?,               // 最近一次展示记录（可能是旧版本）
    val confirmedRecord: OtaRecord?,      // 已确认的新版本（粘性，切车/解绑/重置后清空）
    val lastQueryAtMillis: Long,
    val queryCount: Int,
    val lastError: String?,
    val celebrationKey: String?           // 仅已确认时非空；由 confirmKey 生成
)

sealed class FetchResult {
    data class Success(val snapshot: OtaStateSnapshot, val newlyConfirmed: Boolean) : FetchResult()
    data class Failure(val snapshot: OtaStateSnapshot, val message: String) : FetchResult()
}

object OtaStateBus {
    fun register(listener: (OtaStateSnapshot) -> Unit)
    fun unregister(listener: (OtaStateSnapshot) -> Unit)
    // 必须保证 listener 在主线程被回调；无 Looper 的环境（JVM 单测）可直接同步回调或安全忽略。
}

class AppStore(context: Context) {
    companion object { const val AGREEMENT_VERSION = 1 }
    fun hasAcceptedAgreement(): Boolean
    fun acceptAgreement(nowMillis: Long = System.currentTimeMillis())
    val agreementAcceptedAtMillis: Long
    fun getProfile(): VehicleProfile?
    var autoRefresh: Boolean              // 默认 true
    var refreshIntervalSeconds: Int       // 仅允许 30 / 60 / 180 / 300；默认 60
    var reduceMotion: Boolean             // 默认 false
    var overlayEnabled: Boolean           // 默认 false（仅车机使用）
    var autoStartEnabled: Boolean         // 默认 false（仅车机使用）
    var lastCelebratedKey: String?        // 默认 null；用于避免同一次确认反复弹祝贺
    var carSetupSeen: Boolean             // 默认 false
}

class OtaRepository private constructor(context: Context) {
    val store: AppStore
    companion object { fun get(context: Context): OtaRepository }

    fun snapshot(nowMillis: Long = System.currentTimeMillis()): OtaStateSnapshot

    /** 绑定/编辑车辆。VIN 或车型非法返回 false；若 profile 变了，清空该车旧缓存、确认态、错误、询问次数、庆祝 key。 */
    fun bindVehicle(vin: String, modelId: String): Boolean

    /** 解绑：清 profile、OTA 缓存/确认态/计数、overlayEnabled/autoStartEnabled、庆祝 key、carSetupSeen（协议保留）。发出空快照。 */
    fun unbindVehicle()

    /** 真实请求；内部切 IO；成功后写缓存、粘性确认、计数 +1，并通过 OtaStateBus 在主线程广播快照。失败也计数 +1、写错误、广播。 */
    suspend fun fetchLatest(): FetchResult

    /** 仅用于 debug 构建 QA：伪造一条新的已确认 OTA（version "V1.5.0"，push_time=now），持久化并广播。 */
    fun debugSimulateConfirmed()

    /** 仅用于 debug 构建 QA：清掉确认态、最近记录、错误、庆祝 key，回到等待态（保留 VIN/车型/询问次数）。 */
    fun debugResetOtaState()
}
```

## 3. 判定与进度（必须按此实现并单测）

- 新 OTA 确认（第二轮新规则）：`has_update && pushTime != null && pushTime > planAtMillis - 10 天`。即：
  - 计划日当天 00:00 及以后 → 确认；
  - **计划日前不足 10 天**（提前 9 天 23:59:59.999 至计划日前 1ms）的提前推送 → 也算刚推送的新版本，确认；
  - 提前**恰好 10 天**（`pushTime == planAt - 10 天`）或更早 → 仍算旧版本，不确认。
  - 常量：`EARLY_WINDOW_DAYS = 10`，`EARLY_WINDOW_MILLIS = 10L * 24 * 60 * 60 * 1000`。
- `has_update=true` 但日期已解析且 `pushTime <= planAt - 10 天` → `hasOldUpdate=true`、`confirmed=false`、不是 CONFIRMED；不能触发任何祝贺、蓝色或“推了”文案。若日期缺失或格式不认识 → `hasUnverifiableUpdate=true`、`confirmed=false`。
- 支持 `yyyy-MM-dd HH:mm:ss`、`yyyy-MM-dd HH:mm`、`yyyy-MM-dd`、`yyyy年M月d日 HH:mm`、`yyyy年M月d日`、`yyyy/MM/dd HH:mm`；按 `Asia/Shanghai` 解析。空串 → null。
- `phase`：
  - 有 sticky confirmedRecord（或本次 record 确认）→ `CONFIRMED`。
  - 否则 `now < planAt` → `WAITING`；`now >= planAt` → `WINDOW_OPEN`。
- `remainingMillis = max(0, planAt-now)`；`elapsedSincePlanMillis = max(0, now-planAt)`。
- 进度条：`progressPercent`：
  - 确认 → 100f。
  - 否则 `now >= planAt` → 99f。
  - 否则 `fraction = (now - CAMPAIGN_START) / (planAt - CAMPAIGN_START)` 限制到 0..1，乘 99f（CAMPAIGN_START = 2026-12-27 00:00 Asia/Shanghai）。第一批在开闸前按 0、开闸后按 99（因为已到窗口但未确认）。
  - 第二轮把计划日改为 2027-01-25 / 2027-02-25 后：2026-12-29 12:00 时第二批约 8.6%，第三批约 4.2%。UI 会格式化为 1 位小数；99% 封顶直到官方确认。
- 粘性确认：一旦真实查询确认（或 debugSimulateConfirmed），后续查询失败/返回无更新不得清除该确认；切换车辆、解绑、debugReset 才清。fetchLatest 在粘性确认后返回 `newlyConfirmed=false`（若刚转为确认则 true）。
- 记录保存：最近一次成功返回的 record 持久化（用于离线展示旧版本/最近结果）；失败保留已有 record 和粘性确认，设置 lastError；成功后清 lastError。询问次数每次 fetchLatest +1（成功失败都算，按当前车辆）。`lastQueryAtMillis` 每次尝试结束时更新。
- 进度、倒计时由 UI 用 `nowMillis` 自行实时重算；core 的 snapshot 的 evaluation 以 snapshot(now) 为准。UI 也可从 snapshot 的 model/batch/record/confirmedRecord 调用 OtaEvaluator.evaluate 自行逐帧计算。**请让 `snapshot(now)` 每次按传入 now 重算 evaluation/progress（不要持久化过期 evaluation）**。
- `celebrationKey`：来自 `OtaEvaluator.confirmKey(profile, model, confirmedRecord)`；只要 confirmedRecord 存在就非空，格式稳定即可。`lastCelebratedKey` 由 UI 写入。
- `bindVehicle` 成功后通过 OtaStateBus 广播新快照（无记录、未查询）；`unbindVehicle` 广播空快照；`debug*` 广播。
- `fetchLatest()` 必须防重入/并发（用 Mutex 或单飞锁）；同一时刻只发一次请求，后来者等待后使用最新结果或顺序执行。Service 与 Activity 可能同时触发。

## 4. 单测要求（JUnit4，`app/src/test/java/com/androidlab/tuileme/`）

- 车型目录：总数 34，批次数量 5/13/16，品牌分布正确，id 唯一，全部能 byId。
- 日期解析：样例 `2026-10-19 00:00:00` 能解析；无 `push_time` / 空串 → null。
- 判定（使用测试 VIN 真实响应）：
  - 第一批（2026-12-27）、第二批、第三批：`V1.4.0 @ 2026-10-19` 都是旧版本，不确认。
  - 第一批 `2026-12-27 00:00:00` → 确认；`2026-12-17 00:00:00`（提前整 10 天）→ 旧版本、不确认；`2026-12-17 00:00:00.001`（提前不足 10 天）→ 确认；`2026-12-26 23:59:59` → 确认。
  - 第二批计划 2027-01-25 00:00：`2027-01-15 00:00:00`（整 10 天）→ 旧版本；`2027-01-15 00:00:00.001`、`2027-01-24 23:59:59`、`2027-01-25 00:00:00` → 确认。
  - 第三批计划 2027-02-25 00:00：`2027-02-15 00:00:00`（整 10 天）→ 旧版本；`2027-02-15 00:00:00.001`、`2027-02-24 23:59:59`、`2027-02-25 00:00:00` → 确认。
  - `has_update=false` → 不确认；日期乱码 → hasUnverifiableUpdate=true 且不确认。
- 进度：第二批在 2026-12-29 12:00 时约 8.6%、第三批约 4.2%；开闸后未确认恒为 99；确认后 100；第一批开闸后 99；确认后 100。
- 提前确认（在计划日前不足 10 天）：`confirmed=true`、`progressPercent=100`、`confirmKey` 非空、Repository 首次写入粘性确认。
- 可用纯 JVM 测试，不依赖真机；**不要修改 build.gradle**（已含 junit 与 org.json 测试依赖）。不要做真实联网单测（避免不稳定）；真实接口由 lead 在模拟器/真机上验证。

## 5. 交付

- 实现上述所有文件，放 `app/src/main/java/com/androidlab/tuileme/data/`；测试放 `app/src/test/java/com/androidlab/tuileme/`。
- 写 `docs/API_NOTES.md`：接口来源、三个品牌 base、样例响应、错误码、测试样例判定结论、已知限制（非官方接口可能变更）。
- 运行 `.\gradlew.bat testPhoneDebugUnitTest --console=plain`，提交结果（通过/失败）。如果全量构建因其他模块尚未完成失败，只需确保 `testPhoneDebugUnitTest` 过；可让 lead 知道遗留编译问题。
