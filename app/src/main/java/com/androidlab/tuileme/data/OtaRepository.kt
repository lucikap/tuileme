package com.androidlab.tuileme.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * OTA 数据仓库：唯一状态机（绑定/查询/粘性确认/计数/调试模拟），UI 与 Service 共用。
 *
 * 并发：
 * - [fetchLatest] 用 [Mutex] 单飞：同一时刻只发一次官方请求，后来者排队后顺序执行；
 * - 所有状态读写用同一把锁串行化；请求期间若车辆被切换/解绑/重置（epoch 变化），
 *   旧请求结果会被丢弃，绝不写到新车上，也不计入新车的询问次数；
 * - 快照里的 evaluation 每次按传入的 `nowMillis` 由 [OtaEvaluator.evaluate] 实时重算（不持久化）。
 *
 * 状态迁移：
 * - 成功：保存 latest record；若无粘性确认且新 record 满足确认规则
 *   （`has_update && pushTime != null && pushTime > planAt - 10 天`，提前不足 10 天的推送也算新版本）
 *   → 写入 confirmedRecord、newlyConfirmed=true；成功后清空 lastError。
 * - 失败：保留已有 record 与粘性确认，仅写 lastError；成功/失败都 queryCount+1、lastQueryAtMillis=本次结束时刻。
 * - 粘性：confirmedRecord 一旦写入，后续成功/失败都不清除、不替换，newlyConfirmed 恒为 false，
 *   直到 bindVehicle（车辆变化）/unbindVehicle/debugResetOtaState。
 */
class OtaRepository internal constructor(
    val store: AppStore,
    private val client: OtaClient,
) {

    /** 生产构造：SharedPreferences + 真实 HttpURLConnection 传输（单测用 internal 主构造注入 fake）。 */
    private constructor(context: Context) : this(
        store = AppStore(context),
        client = OtaClient(
            transport = UrlConnectionOtaTransport(),
            log = { message -> repoLogD(message) },
        ),
    )

    private val fetchMutex = Mutex()
    private val stateLock = Any()
    private val stateEpoch = AtomicLong(0L)

    companion object {
        private const val DEBUG_SIMULATED_VERSION = "V1.5.0"

        @Volatile
        private var instance: OtaRepository? = null

        /** 进程内单例（持有 applicationContext，不会泄漏 Activity）。 */
        fun get(context: Context): OtaRepository {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: OtaRepository(context.applicationContext ?: context).also { instance = it }
            }
        }
    }

    // ------------------------------------------------------------ snapshot

    /**
     * 当前状态快照；evaluation（phase/进度/倒计时）按传入的 `nowMillis` 实时重算。
     * 未绑定车辆时返回全空快照（evaluation/celebrationKey 为 null）。
     */
    fun snapshot(nowMillis: Long = System.currentTimeMillis()): OtaStateSnapshot =
        synchronized(stateLock) { buildSnapshotLocked(nowMillis) }

    private fun buildSnapshotLocked(nowMillis: Long): OtaStateSnapshot {
        val profile = store.getProfile()
        if (profile == null) {
            return OtaStateSnapshot(
                profile = null,
                model = null,
                batch = null,
                evaluation = null,
                record = null,
                confirmedRecord = null,
                lastQueryAtMillis = 0L,
                queryCount = 0,
                lastError = null,
                celebrationKey = null,
            )
        }
        val model = VehicleCatalog.byId(profile.modelId)
        val state = store.readOtaState()
        val evaluation = if (model != null) {
            // sticky confirmedRecord 优先：只要它存在就按它判定（其 pushTime 必然 > planAt - 10 天）。
            OtaEvaluator.evaluate(state.confirmedRecord ?: state.record, model, nowMillis)
        } else {
            null
        }
        val key = if (model != null && state.confirmedRecord != null) {
            OtaEvaluator.confirmKey(profile, model, state.confirmedRecord)
        } else {
            null
        }
        return OtaStateSnapshot(
            profile = profile,
            model = model,
            batch = model?.batch,
            evaluation = evaluation,
            record = state.record,
            confirmedRecord = state.confirmedRecord,
            lastQueryAtMillis = state.lastQueryAtMillis,
            queryCount = state.queryCount,
            lastError = state.lastError,
            celebrationKey = key,
        )
    }

    // ------------------------------------------------------------ bind / unbind

    /**
     * 绑定/编辑车辆。VIN 或车型非法返回 false（不改任何状态）。
     *
     * - 车辆变化（VIN 或车型不同）：清空旧缓存/确认态/错误/询问次数/庆祝 key，boundAt=now，广播新快照。
     * - 同一 VIN+车型重复绑定：保留既有缓存/确认态/计数/庆祝 key 与 boundAt，仅广播当前快照。
     *   不清 overlayEnabled / autoStartEnabled / carSetupSeen（这些仅解绑时清）。
     */
    fun bindVehicle(vin: String, modelId: String): Boolean {
        val normalizedVin = VinValidator.normalize(vin)
        if (!VinValidator.isValid(normalizedVin)) return false
        val model = VehicleCatalog.byId(modelId.trim()) ?: return false
        val now = System.currentTimeMillis()
        val snap: OtaStateSnapshot = synchronized(stateLock) {
            val existing = store.getProfile()
            val unchanged = existing != null && existing.vin == normalizedVin && existing.modelId == model.id
            if (!unchanged) {
                stateEpoch.incrementAndGet()
                store.writeProfile(VehicleProfile(vin = normalizedVin, modelId = model.id, boundAtMillis = now))
                store.writeOtaState(StoredOtaState.EMPTY)
                store.lastCelebratedKey = null
            }
            buildSnapshotLocked(now)
        }
        OtaStateBus.publish(snap)
        return true
    }

    /**
     * 解绑：清 profile、OTA 缓存/确认态/计数/错误、overlayEnabled/autoStartEnabled、
     * 庆祝 key、carSetupSeen（协议保留）；广播全空快照。
     */
    fun unbindVehicle() {
        val now = System.currentTimeMillis()
        val snap: OtaStateSnapshot = synchronized(stateLock) {
            stateEpoch.incrementAndGet()
            store.writeProfile(null)
            store.writeOtaState(StoredOtaState.EMPTY)
            store.overlayEnabled = false
            store.autoStartEnabled = false
            store.lastCelebratedKey = null
            store.carSetupSeen = false
            buildSnapshotLocked(now)
        }
        OtaStateBus.publish(snap)
    }

    // ------------------------------------------------------------ fetch

    /**
     * 真实请求官方接口。内部切 IO；成功/失败都持久化并广播快照；并发调用排队顺序执行（同一时刻只发一次请求）。
     *
     * - 未绑车/车型异常：直接返回 Failure（不计数，不改状态）。
     * - 成功：写 latest record、按规则首次确认、清 lastError、计数 +1。
     * - 失败：保留 record 与粘性确认、写 lastError、计数 +1。
     * - 请求期间车辆被切换/解绑/调试重置：丢弃本次结果，返回当前快照的 Success(newlyConfirmed=false)。
     */
    suspend fun fetchLatest(): FetchResult = fetchMutex.withLock {
        withContext(Dispatchers.IO) { executeFetch() }
    }

    private fun executeFetch(): FetchResult {
        val startedAt = System.currentTimeMillis()
        val target: FetchTarget = synchronized(stateLock) {
            val profile = store.getProfile()
            FetchTarget(
                epoch = stateEpoch.get(),
                profile = profile,
                model = profile?.let { VehicleCatalog.byId(it.modelId) },
            )
        }
        val profile = target.profile
        val model = target.model
        if (profile == null) {
            repoLogD("fetch skipped: no vehicle bound")
            return FetchResult.Failure(snapshot(), "还没有绑定车辆，先选好车型再来问。")
        }
        if (model == null) {
            repoLogD("fetch skipped: unknown model id")
            return FetchResult.Failure(snapshot(), "车型信息异常，请重新选择车型后再试。")
        }
        repoLogD("fetch start brand=${model.brand}")
        val outcome: OtaApiResult = try {
            client.fetch(profile.vin, model.brand)
        } catch (t: Throwable) {
            repoLogW("fetch failed: ${t.javaClass.simpleName}")
            OtaApiResult.Failure("查询出了点小状况，请稍后再试。")
        }
        val finishedAt = System.currentTimeMillis()
        repoLogD(
            "fetch finished brand=${model.brand} ok=${outcome is OtaApiResult.Success} elapsedMs=${finishedAt - startedAt}"
        )

        val applied: Pair<FetchResult, OtaStateSnapshot?> = synchronized(stateLock) {
            if (stateEpoch.get() != target.epoch) {
                // 车辆在请求期间被切换/解绑/重置：丢弃旧结果，避免污染新车状态，也不计数。
                repoLogD("fetch stale: vehicle changed during request, result dropped")
                FetchResult.Success(buildSnapshotLocked(finishedAt), newlyConfirmed = false) to null
            } else {
                val before = store.readOtaState()
                val nextCount = before.queryCount + 1
                val nextResult: FetchResult = when (outcome) {
                    is OtaApiResult.Success -> {
                        val record = outcome.record
                        var confirmed = before.confirmedRecord
                        var newlyConfirmed = false
                        if (confirmed == null && OtaEvaluator.evaluate(record, model, finishedAt).confirmed) {
                            // 首次确认：pushTime > planAt - 10 天（含提前不足 10 天的推送）；
                            // 提前恰好 10 天/更早或日期不明不会走到这里。
                            confirmed = record
                            newlyConfirmed = true
                        }
                        store.writeOtaState(
                            before.copy(
                                record = record,
                                confirmedRecord = confirmed,
                                lastQueryAtMillis = finishedAt,
                                queryCount = nextCount,
                                lastError = null,
                            )
                        )
                        FetchResult.Success(buildSnapshotLocked(finishedAt), newlyConfirmed)
                    }

                    is OtaApiResult.Failure -> {
                        store.writeOtaState(
                            before.copy(
                                lastQueryAtMillis = finishedAt,
                                queryCount = nextCount,
                                lastError = outcome.message,
                            )
                        )
                        FetchResult.Failure(buildSnapshotLocked(finishedAt), outcome.message)
                    }
                }
                val snap = when (nextResult) {
                    is FetchResult.Success -> nextResult.snapshot
                    is FetchResult.Failure -> nextResult.snapshot
                }
                nextResult to snap
            }
        }
        val (result, broadcast) = applied
        broadcast?.let { OtaStateBus.publish(it) }
        return result
    }

    // ------------------------------------------------------------ debug QA（debug 构建使用；release 下也可调用，但不建议）

    /**
     * 仅用于 debug 构建 QA：伪造一条新的已确认 OTA（version "V1.5.0"），持久化并广播。
     *
     * - 同时写入 record 与 sticky confirmedRecord；清 lastError；清 lastCelebratedKey（让新确认可以再次触发祝贺）；
     *   保留询问次数/最近查询时刻；未绑车时安全无操作。
     * - push_time：`max(now, planAt)`，严格不早于该车型计划时刻。
     *   第一批（及任何已开闸批次）即 `now`；第二/三批在计划时刻前做 QA 时取 planAt——
     *   保证假 record 一定落在新确认规则内（`planAt > planAt - 10 天`），可验证蓝态/庆祝
     *   （与契约「push_time=now」的唯一偏差，已与 lead 确认）。
     * - `OtaEvaluator.evaluate(confirmedRecord, model, now)` 会得到 CONFIRMED / 100%，与 UI 逐帧重算一致。
     */
    fun debugSimulateConfirmed() {
        val now = System.currentTimeMillis()
        val snap: OtaStateSnapshot? = synchronized(stateLock) {
            val profile = store.getProfile()
            val model = profile?.let { VehicleCatalog.byId(it.modelId) }
            if (profile == null || model == null) {
                null
            } else {
                stateEpoch.incrementAndGet()
                val pushAt = maxOf(now, model.batch.planAtMillis)
                val pushRaw = OtaEvaluator.formatPushTime(pushAt)
                val fake = OtaRecord(
                    hasUpdate = true,
                    version = DEBUG_SIMULATED_VERSION,
                    pushTimeRaw = pushRaw,
                    pushTimeMillis = pushAt,
                    title = "您的车辆可升级OTA",
                    content = "本次车辆升级版本：$DEBUG_SIMULATED_VERSION",
                    contentOne = "预估推送时间：$pushRaw，开始分批推送（QA 模拟数据）",
                    brand = "qa",
                    vin = profile.vin,
                )
                val before = store.readOtaState()
                store.writeOtaState(
                    before.copy(
                        record = fake,
                        confirmedRecord = fake,
                        lastError = null,
                    )
                )
                store.lastCelebratedKey = null
                buildSnapshotLocked(now)
            }
        }
        if (snap == null) {
            repoLogW("debugSimulateConfirmed ignored: no vehicle bound")
            return
        }
        OtaStateBus.publish(snap)
    }

    /**
     * 仅用于 debug 构建 QA：清掉确认态、最近记录、错误、庆祝 key，回到等待态；
     * 保留 VIN/车型/询问次数（以及 lastQueryAtMillis）；不改变 queryCount。
     * 广播新快照（evaluation 按当前时间重算：窗口前 WAITING，窗口后 WINDOW_OPEN）。
     */
    fun debugResetOtaState() {
        val now = System.currentTimeMillis()
        val snap: OtaStateSnapshot = synchronized(stateLock) {
            stateEpoch.incrementAndGet()
            val before = store.readOtaState()
            store.writeOtaState(
                before.copy(
                    record = null,
                    confirmedRecord = null,
                    lastError = null,
                )
            )
            store.lastCelebratedKey = null
            buildSnapshotLocked(now)
        }
        OtaStateBus.publish(snap)
    }

    // ------------------------------------------------------------ internals

    private data class FetchTarget(
        val epoch: Long,
        val profile: VehicleProfile?,
        val model: VehicleModel?,
    )
}

// ------------------------------------------------------------ safe logging

private const val OTA_REPO_LOG_TAG = "OtaRepository"

/** 生产环境走 android.util.Log；纯 JVM 单测（android.jar stub 无实现）安全忽略。 */
private fun repoLogD(message: String) {
    try {
        Log.d(OTA_REPO_LOG_TAG, message)
    } catch (_: Throwable) {
        // JVM 单测环境：忽略
    }
}

private fun repoLogW(message: String) {
    try {
        Log.w(OTA_REPO_LOG_TAG, message)
    } catch (_: Throwable) {
        // JVM 单测环境：忽略
    }
}
