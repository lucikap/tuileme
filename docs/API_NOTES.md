# API_NOTES — 「推了么」OTA 数据层与真实接口实测记录

> 责任范围：`com.androidlab.tuileme.data`（core-api / core-r2）。本文档记录 2026-12-29 的接口实测、
> 判定规则落点、持久化/调试实现、单测结果与已知限制。
>
> **第二轮规则修订（2026-12-29）**：第二、三批计划时刻改为按「每月 25 日」估算
> （2027-01-25 / 2027-02-25）；计划日前不足 10 天的提前推送也算新版本（`pushTime > planAt - 10 天`，
> 严格大于）。详见 §3 与 §3.1。
>
> **重要声明**：这是粉丝自制的等待工具，**不是比亚迪/腾势/方程豹官方产品**。所用 OTA 查询接口
> 来自官方 H5 页面内部调用的非公开接口，没有官方文档与稳定性承诺，随时可能变更、限流或下线。
> 本应用不伪造官方界面、不使用官方 Logo/素材；计划时刻中第二、三批为**估算**（非官方公告）。
>
> **隐私与脱敏（2026-12-29 追加）**：本文档中出现的 VIN 均为**合成占位**
> `LC0TEST0000000001` / `LC0TEST0000000002`；实测阶段使用你提供的测试 VIN，该真实 VIN 已按要求
> 从 App、源码、测试夹具、APK 与文档中移除，不复述。文中「实测返回」的版本、日期与字段结构是
> 真实记录，VIN 字段已替换成合成占位；合成 VIN 本身不代表官方查询结果。

## 1. 接口来源与三个品牌域名

来源：官方 H5 `https://csccim.byd.com/H5/mobile/otaQuery`（2026-12-29 打开该页，读取其
SPA 脚本清单并核对）。

- 页面脚本 `app.1ac5253d.js` 的 `b899` 模块定义了：
  - `getVinEncryptStr` → `POST ?s=Customer.SanFang.getOtaEncryptStr`
  - `queryOTAUpdateWithVIN` → `POST ?s=Customer.SanFang.getOtaUpdateInfo`
- 页面业务 chunk `chunk-de262ca0.50cbc70c.js`：
  - `96a0` 模块即错误码表（见 §4）；
  - 查询流程：先取加密串 → 用 `{vin, encryptData}` 查 OTA → 判断 `has_update`；
  - H5 的 `maxRetryCount = 3`（签名过期最多重试 3 次，即最多 4 次请求）；
    **本实现按 CORE_CONTRACT 收紧为最多重试 2 次（最多 3 次 info 请求）**。
- 三个品牌入口（已逐一 curl 实测，`ret` 均为 200，均可正常返回 JSON）：

| 品牌 | base | Origin | Referer |
| --- | --- | --- | --- |
| 王朝网 `Brand.DYNASTY`、海洋网 `Brand.OCEAN` | `https://csccim.byd.com/` | `https://csccim.byd.com` | `https://csccim.byd.com/H5/mobile/otaQuery` |
| 腾势 `Brand.DENZA` | `https://csccim.tengshiauto.com/` | `https://csccim.tengshiauto.com` | `https://csccim.tengshiauto.com/H5/mobile/otaQuery` |
| 方程豹 `Brand.FANGCHENGBAO` | `https://csccopen.fangchengbao.com/im/` | `https://csccopen.fangchengbao.com` | `https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery` |

完整 URL：

- `POST {base}?s=Customer.SanFang.getOtaEncryptStr`
- `POST {base}?s=Customer.SanFang.getOtaUpdateInfo`

（`base` 末尾带 `/`，所以实际是 `https://csccim.byd.com/?s=...`、`https://csccopen.fangchengbao.com/im/?s=...`。）

### 1.1 请求头（与 H5 的 axios 表单请求一致）

```
User-Agent: Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36
Content-Type: application/x-www-form-urlencoded; charset=UTF-8
Accept: application/json, text/plain, */*
X-Requested-With: XMLHttpRequest
Referer: {见上表}
Origin: {见上表}
Accept-Encoding: identity
```

- 实测**不需要** `token` / `appid` / `enterid`（H5 在存在会话 `sessionStorage.token` 时会附加 token；
  OTA 查询页匿名可查，直接 curl 上述头即可成功）。
- 表单（`application/x-www-form-urlencoded`，UTF-8 做 `URLEncoder` 编码）：
  1. `param=<VIN>`
  2. `vin=<VIN>&encryptData=<JWT>`
- VIN/JWT 只放在 POST 表单体里，**不放在 URL 查询串**，避免被访问日志记录。
- 实现：`UrlConnectionOtaTransport`（`HttpURLConnection`，POST，连接/读取超时各 15s，
  `instanceFollowRedirects=false`，固定长度流式写 body，读 `inputStream`/`errorStream`）。
- 日志只输出品牌、步骤（encrypt/info）、HTTP 状态、ret、耗时；**不打印完整 VIN、JWT、表单**。
- 服务端错误 `msg` 若回显 VIN（17 位字母数字），会先脱敏为前 5 后 4 再进入文案/`lastError`；
  网络异常不透传底层 `message`。

### 1.2 实测 curl 片段

```bash
UA='Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36'
BASE='https://csccim.byd.com/'
REFERER='https://csccim.byd.com/H5/mobile/otaQuery'
ORIGIN='https://csccim.byd.com'

# 1) 取 JWT（约 10 分钟有效）
curl -sS -X POST "${BASE}?s=Customer.SanFang.getOtaEncryptStr" \
  -H "User-Agent: $UA" \
  -H 'Content-Type: application/x-www-form-urlencoded; charset=UTF-8' \
  -H 'Accept: application/json, text/plain, */*' \
  -H 'X-Requested-With: XMLHttpRequest' \
  -H "Referer: $REFERER" -H "Origin: $ORIGIN" -H 'Accept-Encoding: identity' \
  --data-urlencode 'param=LC0TEST0000000001'

# 2) 查 OTA（把上一步 data.data.encryptData 塞进 encryptData）
curl -sS -X POST "${BASE}?s=Customer.SanFang.getOtaUpdateInfo" \
  -H "User-Agent: $UA" \
  -H 'Content-Type: application/x-www-form-urlencoded; charset=UTF-8' \
  -H 'Accept: application/json, text/plain, */*' \
  -H 'X-Requested-With: XMLHttpRequest' \
  -H "Referer: $REFERER" -H "Origin: $ORIGIN" -H 'Accept-Encoding: identity' \
  --data-urlencode 'vin=LC0TEST0000000001' --data-urlencode 'encryptData=<JWT>'
```

腾势/方程豹只需替换 base / Origin / Referer（见上表）。

## 2. 样例响应（2026-12-29 实测原文）

### 2.1 取加密串成功

```json
{"ret":200,"data":{"code":0,"msg":"success","data":{"encryptData":"<JWT，约 140 字符，header.payload.sig>"}},"msg":"","request_id":"..."}
```

### 2.2 查 OTA：实测旧版本记录（VIN 已替换为合成占位）—— **旧版本**

```json
{"ret":200,"data":{"brand":"byd","vin":"LC0TEST0000000001","has_update":true,"title":"您的车辆可升级OTA","content":"本次车辆升级版本：V1.4.0","content_one":"预估推送时间：2026年10月19日,开始分批推送","version":"V1.4.0","push_time":"2026-10-19 00:00:00"},"msg":"","request_id":"..."}
```

### 2.3 查 OTA：无更新（`00000000000000000` 实测；VIN 占位已替换）

```json
{"ret":200,"data":{"has_update":false,"title":"车辆不在本次升级范围","content":"系统数据同步存在延迟，可持续关注官方OTA升级通知","version":"","push_time":""},"msg":"","request_id":"..."}
```

注意：无更新响应里**没有** `brand` / `vin` / `content_one` 字段；解析时缺失字段一律按空串，
`OtaRecord.vin` 为空不代表请求 VIN 丢失（UI 用 `profile.vin` 展示与脱敏）。

### 2.4 异常返回（实测补充）

```json
// 缺少必要参数（getOtaUpdateInfo 不带 encryptData）
{"ret":400,"data":{},"msg":"非法请求：缺少必要参数encryptData","request_id":"..."}
// 缺少 vin
{"ret":400,"data":{},"msg":"非法请求：缺少必要参数vin","request_id":"..."}
// 不存在的接口方法
{"ret":404,"data":{},"msg":"非法请求：接口服务Customer.SanFang.nope不存在","request_id":"..."}
// getOtaEncryptStr 传空 param：外层 ret=200，但 data.code=40000
{"ret":200,"data":{"code":40000,"msg":"缺少参数","data":[]},"msg":"","request_id":"..."}
// JWT 被篡改 / JWT 与 VIN 不匹配：ret=0 且 msg 为空（没有 msg 可读）
{"ret":0,"data":{},"msg":"","request_id":"..."}
```

## 3. 测试样例判定结论（必须保持）

实测时（你提供的测试 VIN，不复述）返回 `has_update=true, version=V1.4.0, push_time=2026-10-19 00:00:00`；
以下用合成占位 `LC0TEST0000000001` 指代该测试夹具（真实 VIN 字段已从测试/文档中替换）。
该 `push_time` 早于**所有三批**的计划时刻：

| 批次 | 计划时刻（Asia/Shanghai） | 与 2026-10-19 比较 | 判定 | 2026-12-29 12:00 时 phase | 该时刻进度 |
| --- | --- | --- | --- | --- | --- |
| 第一批 | 2026-12-27 00:00:00（官方已开启，非估算） | 早 69 天 | 旧版本：`hasOldUpdate=true`，`confirmed=false` | `WINDOW_OPEN` | 99.0%（封顶） |
| 第二批 | 2027-01-25 00:00:00（**按每月 25 日估算**，isEstimated=true） | 早 98 天 | 旧版本：`hasOldUpdate=true`，`confirmed=false` | `WAITING` | 约 8.53% |
| 第三批 | 2027-02-25 00:00:00（**按每月 25 日估算**，isEstimated=true） | 早 129 天 | 旧版本：`hasOldUpdate=true`，`confirmed=false` | `WAITING` | 约 4.125% |

- **三批都不得出现 CONFIRMED / 蓝色 / 祝贺**：`V1.4.0@2026-10-19` 早于三批的提前窗口起点
  （2026-12-17 / 2027-01-15 / 2027-02-15），因此均为旧版本。新版本确认规则见 §3.1：
  `has_update=true` 且日期可解析且 `push_time > planAt - 10 天`（严格大于）。
- 进度：确认 100；未确认且已到窗口 99；窗口前按
  `(now - 2026-12-27 00:00) / (planAt - 2026-12-27 00:00)` 线性映射到 0..99。
  仅 `planAt` 改变导致第二/三批进度变化：2026-12-29 12:00 时第二批约 8.534%、第三批约 4.125%。
- 第一批 `planAt == CAMPAIGN_START`（2026-12-27 00:00），开闸前按 0、开闸后未确认 99。
- 用同一实测 VIN（不复述）打腾势/方程豹域名，实测 `ret=200` 且 `has_update=false`（跨品牌 VIN 查不到该品牌升级）。
  应用内按所选车型品牌选择域名。
- 计划时刻常量：第一批 `1798300800000`、第二批 `1800806400000`、第三批 `1803484800000`（epoch millis，
  对应 UTC 前一日 16:00:00：2026-12-26T16:00:00Z、2027-01-24T16:00:00Z、2027-02-24T16:00:00Z）。

### 3.1 第二轮规则修订（2026-12-29）：每月 25 日 + 提前 10 天窗口

**计划日（Asia/Shanghai 00:00:00）**

| 批次 | planAtMillis | dateLabel | planText | isEstimated |
| --- | --- | --- | --- | --- |
| 第一批 | 1798300800000（2026-12-27 00:00:00，官方已开启） | `2026.12.27` | `已于 2026.12.27 开启` | false |
| 第二批 | 1800806400000（2027-01-25 00:00:00，按每月 25 日估算） | `2027.01.25` | `预计 2027.01.25 开启` | true |
| 第三批 | 1803484800000（2027-02-25 00:00:00，按每月 25 日估算） | `2027.02.25` | `预计 2027.02.25 开启` | true |

**确认规则（严格）**

- `EARLY_WINDOW_DAYS = 10`；`EARLY_WINDOW_MILLIS = 10 * 24 * 3600 * 1000 = 864,000,000`。
- `confirmed = hasUpdate && pushAt != null && pushAt > planAt - EARLY_WINDOW_MILLIS`（**严格大于**）。
- `hasOldUpdate = hasUpdate && pushAt != null && !confirmed`；`hasUnverifiableUpdate = hasUpdate && pushAt == null`（不变）。
- 日期解析（六种格式、Asia/Shanghai）、进度算法（未确认 99 封顶、确认 100）、粘性确认与 `confirmKey` 算法不变；
  仅 `planAt` 改变导致第二/三批进度变化。

**边界（三批同理）**

| `push_time` | 判定 | progress | `confirmKey` |
| --- | --- | --- | --- |
| `<= planAt - 10 天`（含恰好 `planAt - 10 天` 整点） | 旧版本：`hasOldUpdate=true`、`confirmed=false` | 未确认按时间（到窗口 99 封顶） | null |
| `planAt - 10 天 + 1ms` 起 | 新版本：`confirmed=true`、`hasOldUpdate=false` | 100% | 非空 |
| `planAt - 1ms`、`planAt` 整点及以后 | 新版本：`confirmed=true`、`hasOldUpdate=false` | 100% | 非空 |

- 具体窗口起点：第一批 2026-12-17 00:00:00、第二批 2027-01-15 00:00:00、第三批 2027-02-15 00:00:00。
  提前恰好 10 天及更早为旧版本；提前 9 天 23:59:59.999 起（`planAt - 10 天 + 1ms`）与计划日整点及以后确认。
- 官方 `push_time` 字段只有秒精度，因此真实接口最早能表达的提前确认是 `planAt - 10 天 + 1 秒`；
  毫秒边界（`-10 天整`、`-10 天 + 1ms`、`planAt - 1ms`、`planAt`）由 `OtaEvaluatorTest` 的
  `recordAt(pushAtMillis)` 用例覆盖，`OtaRepositoryTest` 则用 `-10 天整` 与 `-10 天 + 1 秒` 覆盖首次确认/粘性。
- 测试 VIN `V1.4.0@2026-10-19` 仍为旧版本：三批均 `confirmed=false`、不蓝、不庆祝、`confirmKey=null`。
- Repository 首次确认与粘性不变：首次查到满足新规则的 record 即写 `confirmedRecord`、`newlyConfirmed=true`、
  `celebrationKey` 非空；之后返回无更新/旧版本/另一条可确认记录/请求失败都保留首次确认与同一 key。
- `debugSimulateConfirmed` 仍用 `push_time = max(now, planAt)`，该值必然满足 `> planAt - 10 天`，蓝态/庆祝可用（见 §6.2）。

## 4. 错误码与客户端处理

H5 `chunk-de262ca0` 的 `96a0` 模块错误码表（原文）：

```js
{ ILLEGAL_REQUEST: 40011, INVALID_VIN: 40013, QUERY_EXCEPTION: 40014, EXPIRED_SIGN: 40015, VIN_NOT_MATCH: 40016 }
```

| 位置 | 码 | 含义 | 客户端行为 |
| --- | --- | --- | --- |
| 外层 `ret` | 200 | 成功 | `data.code`（取加密串）必须为 0 且 `encryptData` 非空；`data.has_update` 必须存在 |
| 外层 `ret` | 40011 | 请求非法 | 失败，文案含 `40011` |
| 外层 `ret` | 40013 | VIN 无效 | 失败，文案含 `40013` |
| 外层 `ret` | 40014 | 官方查询异常 | 失败，文案含 `40014` |
| 外层 `ret` | 40015 | 查询签名过期（EXPIRED_SIGN） | **重新取加密串 + 重查，最多重试 2 次**（共最多 3 次 info 请求）；仍失败则报错 |
| 外层 `ret` | 40016 | VIN 与签名不匹配 | 失败，文案含 `40016` |
| 外层 `ret` | 0 且 `msg` 为空 | 实测：JWT 被篡改 / 与 VIN 不匹配 | 按签名失效处理：重新取串 + 重试（同 40015 上限） |
| 外层 `ret` | 400 / 404 / 其他 | 缺参 / 接口不存在 / 其他业务错误 | 失败；有 `msg` 时拼接（脱敏、截断 80 字） |
| 加密串 `data.code` | 40000 | 缺少参数 | 失败，文案含 `40000`/`缺少参数` |
| 外层 HTTP | 非 2xx | 网关/服务错误 | 失败（文案含 HTTP 码）；不重试 |
| 网络 | `SocketTimeoutException` 等 | 15s 超时 / DNS / 连接失败 | 失败（可读中文文案）；不重试 |
| 解析 | 非 JSON / 缺 `data` / 缺 `has_update` | 响应异常 | 失败；不崩溃 |

重试只针对「签名失效」一种情况：`OtaClient.fetch` 首次取串 → info；
info 返回 40015（或 `ret==0 && msg` 为空）→ 清 token、重新取串、重查；`OTA_MAX_TOKEN_REFRESHES = 2`。
其余错误不重试，避免对官方接口造成压力。`ret != 200` 一律视为失败；`msg` 为空时使用内置中文文案。

## 5. 判定 / 状态机落点（与 CORE_CONTRACT 对照）

| 契约 | 实现 |
| --- | --- |
| 枚举、数据类、对象签名 | `Brand.kt`、`Batch.kt`、`VehicleModel.kt`（含 `VehicleCatalog`）、`VinValidator.kt`、`VehicleProfile.kt`、`OtaRecord.kt`、`OtaEvaluation.kt`（`WaitPhase`/`OtaEvaluation`/`OtaEvaluator`）、`OtaStateSnapshot.kt`（`OtaStateSnapshot`/`FetchResult`）、`OtaStateBus.kt`、`AppStore.kt`、`OtaRepository.kt` |
| 车型目录 34 款（5/13/16） | `VehicleCatalog.all`；品牌分布 王朝 14 / 海洋 15 / 腾势 2 / 方程豹 3；第一批 王朝2+海洋2+方程豹1；第二批 王朝6+海洋6+方程豹1；第三批 王朝6+海洋7+腾势2+方程豹1 |
| 名称 | 宋Pro 统一「宋Pro DM-i」；腾势 D9/N7；方程豹 钛7/钛3/豹5；海豹07 与 第二代海豹07 均保留；海狮06、海狮05 EV、海狮07 DM/EV、海狮05 DM 等全部按契约 |
| `fullName` | 王朝/海洋：`品牌 · 车型`（如「王朝网 · 汉」）；腾势/方程豹：`品牌 车型`（如「腾势 D9」「方程豹 钛7」） |
| id 稳定唯一 | 英文小写下划线，如 `dynasty_han`、`ocean_seal06_dm`、`ocean_sealion06`（海狮=sealion，海豹=seal）、`ocean_seal07_gen2`、`denza_d9`、`fangchengbao_ti7`；持久化只存 id |
| `groupedByBrand(batch)` | 按 `Brand` 枚举顺序（王朝网 → 海洋网 → 腾势 → 方程豹）分组，省略该批没有车型的品牌，组内保持目录顺序 |
| 日期解析 | `OtaEvaluator.parsePushTime`：`yyyy-MM-dd HH:mm:ss`、`yyyy-MM-dd HH:mm`、`yyyy-MM-dd`、`yyyy年M月d日 HH:mm`、`yyyy年M月d日`、`yyyy/MM/dd HH:mm`；固定 `Asia/Shanghai`（与系统默认时区无关）；空/null/乱码 → null |
| 新版本确认 | `hasUpdate && pushTime != null && pushTime > planAtMillis - EARLY_WINDOW_MILLIS`（`EARLY_WINDOW_DAYS=10`，`EARLY_WINDOW_MILLIS=864,000,000`，**严格大于**）。`pushTime` 取 `pushTimeMillis`，缺省时解析 `pushTimeRaw`（纯函数测试两者都覆盖；`OtaEvaluator.EARLY_WINDOW_DAYS` / `EARLY_WINDOW_MILLIS` 公开常量） |
| 旧版本/日期不明 | `hasUpdate && pushTime != null && pushTime <= planAt - 10 天` → `hasOldUpdate=true`（等价于 `hasUpdate && pushAt != null && !confirmed`）；`pushTime == null` 且 `hasUpdate` → `hasUnverifiableUpdate=true`；两者都 `confirmed=false`、绝不 CONFIRMED |
| `evaluate` 输入 | Repository/UI 统一传 `confirmedRecord ?: record`：有 sticky 确认时按 confirmedRecord 判定（其 `pushTime` 必然 `> planAt - 10 天` → CONFIRMED/100%），否则按最近 record |
| `record == null` | 按契约 phase 规则：`now < planAt` → `WAITING`，否则 `WINDOW_OPEN`；**不返回 `NO_QUERY`**。`NO_QUERY` 仅由 UI 在 `snapshot.evaluation == null`（未绑车/车型异常）时使用（已与 lead 确认） |
| 进度 | `progressPercent(planAt, now, confirmed)`：确认 100f（含提前确认，即使 now 仍在计划前）；未确认且 `now >= planAt` → 99f；否则按 `(now - CAMPAIGN_START)/(planAt - CAMPAIGN_START)` 限制 0..1 后 ×99f；第一批开闸前 0f。距开闸 1ms 时 Float 可能舍入到 99.0f，但绝不超过 99f。2026-12-29 12:00 期望：第二批约 8.534%、第三批约 4.125% |
| 粘性确认 | 首次满足规则时写 `confirmedRecord`；之后成功（含返回无更新/旧版本/另一条可确认记录）或失败都不清除、不替换；`newlyConfirmed` 仅在首次写入的那次为 true；切换车辆/解绑/debugReset 才清。后续出现更新的可确认记录也只保留首次确认（庆祝 key 稳定，不会重复庆祝） |
| 失败语义 | 保留已有 `record` 与 `confirmedRecord`；写 `lastError`；成功清空 `lastError`；成功/失败都 `queryCount+1`、`lastQueryAtMillis`=本次结束时刻（按当前车辆） |
| `lastError` 场景 | 网络/HTTP/业务码/解析错误；无效 VIN/车型的 `bindVehicle` 直接 false 不改状态；未绑车或车型 id 异常时 `fetchLatest` 返回 `Failure` 但不计数、不写 `lastError` |
| `celebrationKey` | `OtaEvaluator.confirmKey(profile, model, confirmedRecord)`：`"ota-" + sha256("tuileme-ota-confirm-v1|vin|modelId|batchNo|version|pushTimeRaw|pushTimeMillis").take(32)`。只对满足确认规则的 record 非空（含提前不足 10 天确认；旧版本=提前恰好 10 天或更早/无更新/日期不明 → null）；不含明文 VIN；同 record 结果稳定，版本/推送时间/VIN/车型变化则不同。Repository 仅在 `confirmedRecord != null` 时写入 snapshot |
| `bindVehicle` | 规范化 VIN + 校验；`modelId.trim()` 后 `byId`。VIN 或车型非法 → false。**profile 变化**（VIN 或车型不同）→ 清空 record/confirmed/lastError/queryCount/lastQueryAt/lastCelebratedKey、boundAt=now、epoch+1；同一 VIN+车型重复绑定 → 保留缓存与 boundAt。成功后广播快照。不清 overlayEnabled/autoStartEnabled/carSetupSeen（仅解绑清） |
| `unbindVehicle` | 清 profile、全部 OTA 状态/计数、`overlayEnabled=false`、`autoStartEnabled=false`、`lastCelebratedKey=null`、`carSetupSeen=false`；协议记录保留；广播全空快照 |
| `debugSimulateConfirmed` | 见 §6 |
| `debugResetOtaState` | 清 record/confirmedRecord/lastError/lastCelebratedKey；保留 profile、queryCount、lastQueryAtMillis；广播快照（按当前时间回到 WAITING/WINDOW_OPEN）。见 §6 |
| 快照 | `snapshot(now)` 每次按传入 now 重算 `evaluation`，不持久化 evaluation/progress；`celebrationKey` 仅在已确认时非空；无 profile → 全空快照（evaluation=null） |
| 单飞/并发 | `fetchLatest` 用 `Mutex.withLock` + `Dispatchers.IO`：同一时刻只发一次请求，后来者排队顺序执行。`snapshot/bind/unbind/debug/fetch 落盘` 共用 `stateLock`；`stateEpoch` 在切换车辆/解绑/debug 时递增，请求期间 epoch 变化则**丢弃旧结果**（不写状态、不计数、返回当前快照 `Success(newlyConfirmed=false)`），避免旧车结果污染新车 |
| `OtaStateBus` | `register/unregister`；`publish(snapshot)` 由 Repository 调用。主线程直接回调；后台线程 `Handler(mainLooper).post`；无 Looper（JVM）同步回调；单个 listener 异常被隔离。`register` 不补发当前快照（请先 `repo.snapshot()` 初始化） |

## 6. 持久化、调试模拟与偏差说明

### 6.1 SharedPreferences

- 单文件：`tuileme_store`（`Context.MODE_PRIVATE`），封装在 `AppStore`；不引入新依赖。
- 协议：`agreement_version`、`agreement_accepted_at`；`hasAcceptedAgreement()` 要求记录版本 `>= AGREEMENT_VERSION (1)`。
- 车辆档案：`profile_vin` / `profile_model_id` / `profile_bound_at`；`getProfile()` 任一为空则 null。
- 设置：`auto_refresh`（默认 true）、`refresh_interval_seconds`（默认 60；写入非 30/60/180/300 的值被忽略，保留旧值）、`reduce_motion`（false）、`overlay_enabled`（false）、`auto_start_enabled`（false）、`last_celebrated_key`（null）、`car_setup_seen`（false）。
- OTA 状态：`ota_record_json` / `ota_confirmed_record_json`（`OtaRecordCodec`，org.json 全字段 JSON，含 `pushTimeMillis`；损坏缓存按 null 处理不崩溃）、`ota_last_query_at_millis`、`ota_query_count`、`ota_last_error`。
- `acceptAgreement(now)` 总是写入当前版本与传入时刻；`lastCelebratedKey` 写 null 时 remove key。所有写入用 `apply()`（内存立即可见，磁盘异步）。
- VIN 仅在本地 SharedPreferences 与官方查询接口之间使用；不写日志、不发第三方。SharedPreferences 本身未加密（系统应用私有目录）。

### 6.2 debug QA 方法与与契约的一处已确认偏差

- `debugSimulateConfirmed()`：**不依赖 BuildConfig.DEBUG 也能调用**（release 下可调用但不建议；UI 的 QA 区块只在 debug 显示）。
  - 写入一条 `has_update=true, version="V1.5.0"` 的假 record 并同时设为 `record` 与 `confirmedRecord`（粘性），
    清 `lastError`、清 `lastCelebratedKey`（便于再次触发祝贺），保留 `queryCount`/`lastQueryAtMillis`；未绑车时安全无操作。
  - **`push_time = max(now, 该车型 planAtMillis)`**（Asia/Shanghai 的 `yyyy-MM-dd HH:mm:ss`；`pushTimeMillis` 同步）。
    这是与契约字面「push_time=now」的**唯一偏差**，已与 lead 确认：第一批（2026-12-27 已开闸，当前 2026-12-29）及任何已开闸批次就是 `now`；
    第二/三批在计划时刻前做 QA 时取 planAt（而不是更早的 now），确保假 record 一定满足新规则
    `push_time > planAt - 10 天`（planAt 整点比窗口起点晚 10 天整）；这样在计划日前做 QA 也能验证蓝态/庆祝。
    UI（PhoneDashboard/Car/Overlay）都直接用 `OtaEvaluator.evaluate(confirmedRecord ?: record, model, now)` 逐帧重算，
    因此假 record 的 `push_time` 必须落在确认窗口内（这里用 `>= planAt`，比 `> planAt - 10 天` 更保守），
    才能与 Repository 快照一致地进入 CONFIRMED/100%。若 QA 时看到伪造推送时间是未来计划日，这是有意为之。
  - 伪造字段：`version "V1.5.0"`、`title "您的车辆可升级OTA"`、`content "本次车辆升级版本：V1.5.0"`、
    `content_one "预估推送时间：<pushRaw>，开始分批推送（QA 模拟数据）"`、`brand "qa"`、`vin = profile.vin`。
  - 广播：`OtaStateBus.publish(snapshot(now))`，`celebrationKey` 非空（`confirmKey` 稳定），`evaluation.confirmed=true / phase=CONFIRMED / progress=100`。
- `debugResetOtaState()`：清 `record`、`confirmedRecord`、`lastError`、`lastCelebratedKey`；保留 `profile`、`queryCount`、`lastQueryAtMillis`；
  epoch+1；广播后 `evaluation` 按时间回到 `WAITING`（窗口前）或 `WINDOW_OPEN`（窗口后），进度 0%/99%。
- 真实首次确认不需要清 `lastCelebratedKey`：新确认的 key 由新的 record 生成，与旧 key 不同；`lastCelebratedKey` 由 UI（Dashboard/Celebration）写入。

## 7. 单测与实测结果

### 7.1 单测（JUnit4，纯 JVM，不联网）

位置：`app/src/test/java/com/androidlab/tuileme/data/`

- `VehicleCatalogTest`：总数 34、批次 5/13/16、品牌/批次分布、id 唯一且 `byId` 可回查、三批 `fullName` 精确清单、宋Pro DM-i / 海豹07 与 第二代海豹07 / 腾势·方程豹命名、`groupedByBrand` 覆盖与顺序、批次元数据（新 `dateLabel`/`planText`/`isEstimated`）与 Asia/Shanghai 零点 epoch（第二批 2027-01-25、第三批 2027-02-25，含新 epoch 常量与 UTC 对照）。
- `OtaEvaluatorTest`：六种日期格式与 Asia/Shanghai；测试 VIN 真实旧版本响应对三批均不确认（`hasOldUpdate`、phase、进度范围）；无更新响应不确认；`EARLY_WINDOW_DAYS=10` / `EARLY_WINDOW_MILLIS=864,000,000` 常量与窗口起点；**三批毫秒边界**（`planAt-10 天` 整旧版本不确认/no key、`-10 天+1ms` 确认且 progress=100/confirmKey 非空、`planAt-1ms` 确认、`planAt` 整点确认）；第一批/第二批/第三批的 `-10 天+1 秒`、计划日前 1 秒、计划整点确认与恰好提前 10 天仍不确认；`has_update=true` 但日期缺失/乱码 → `hasUnverifiableUpdate` 且不确认；`record==null` phase；remaining/elapsed 钳制；进度公式（第二批 2026-12-29 12:00 = 8.534%、第三批 = 4.125%）、99 封顶、确认 100、第一批开闸前 0；`confirmKey` 稳定性/差异性/旧版本为 null、提前确认 key 非空且稳定、与 confirmed 等价（含 `-10 天整`/`+1ms` 边界）。
- `VinValidatorTest`：normalize、17 位校验、脱敏 `LC0TE••••••••0001`、短串不泄漏。
- `OtaApiClientTest`（fake transport，无真实网络）：三品牌 URL/Origin/Referer 与全部请求头、表单编码、真实旧版本/无更新样例解析（并验证 V1.4.0@2026-10-19 对三批均为旧版本）、提前 5 天推送（2027-01-20）经解析后确认/100%/key 非空、恰早 10 天（2027-01-15 00:00）仍为旧版本、40015 重新取串重试成功、最多 2 次重试上限、ret=0 空 msg 按签名失效重试、40013/40011/40014/40016/40000 映射、HTTP 500/503、非 JSON、缺 `has_update`/`data`、超时/IO 异常、JWT 特殊字符编码、服务端 msg 回显 VIN 脱敏、日志不含 VIN/JWT。
- `OtaRecordCodecTest`：全字段往返、无更新（null pushTime）、提前不足 10 天的确认记录（2026-12-17 00:00:01）往返后仍确认/100%、恰好提前 10 天（2026-12-17 00:00:00）往返后仍为旧版本、损坏 JSON 容错、缺省字段。
- `OtaRepositoryTest`（内存 `KeyValueStore` + fake transport，不联网）：初始空快照；bind 校验/规范化/广播/不发请求；同档案保留缓存、换车清空车辆级状态；真实测试 VIN 旧版本三批不确认且计数/记录/错误正确；**三批 10 天窗口 Repository 边界**（各批独立仓库：恰好提前 10 天为旧版本不确认；提前 10 天+1 秒首次确认 `newlyConfirmed=true`、progress=100、key 非空、计划前重算仍 CONFIRMED/100% 且 remaining>0；随后再返回旧版本保持粘性，key 不变、newlyConfirmed=false、queryCount=3）；`fetchLatest_earlyPushWithinWindowConfirmsFirstTime_andStickyConfirmationSurvivesEverything`（第二批 2027-01-20 提前确认 + 粘性 1–4：无更新/旧版本/另一条可确认版本/失败均保留，成功后清 lastError）；`has_update=true` 日期不明保守不确认；失败保留 record 与确认并写 `lastError`、成功后清除；未绑车/车型异常不计数不广播；unbind 清车辆级状态与车机开关/庆祝 key/carSetupSeen、保留协议与偏好；`debugSimulateConfirmed`（V1.5.0、`push_time=max(now,planAt)`、粘性、清错误/清庆祝 key、保留次数、与 `OtaEvaluator.evaluate` 逐帧重算一致、持久化、广播）；`debugResetOtaState`（清确认/记录/错误/庆祝 key、保留档案与次数）；`snapshot(now)` 重算（第三批 2026-12-29 12:00 = 4.125%）；3 个并发 `fetchLatest` 严格串行（maxActive=1）；请求期间换车丢弃旧结果且不污染新车；`OtaStateBus` 重复注册去重、异常隔离、注销生效。
- `AppStoreTest`（内存 backend）：协议默认/接受/持久化；各设置默认值与跨实例持久化；刷新周期白名单（非法值忽略、读取非法回退 60）；`lastCelebratedKey` 置空；档案读写与半损坏返回 null；OTA 状态 JSON 往返。

独立校验（在他人模块尚未补齐、全量 Gradle 被阻塞期间，用 toolchain 的 Kotlin 2.0.21 编译器 + `android.jar` + 真实 org.json + JUnit 4.13.2 先跑了第一版 68 条纯逻辑用例；**历史记录，当前数量见 §7.3 的 97 条**）：

```
MAIN COMPILE OK
TEST COMPILE OK
JUnit version 4.13.2
....................................................................
Time: 0.17

OK (68 tests)
```

全量 Gradle 结果见 §7.3（第二轮规则更新后最终 97 条全部通过）。

### 7.2 live API 核对（2026-12-29，curl.exe）

- `getOtaEncryptStr`（byd 域名，你提供的测试 VIN，不复述）：HTTP 200，`ret=200`，`data.code=0`，`encryptData` 140 字符 JWT，约 0.2s。
- `getOtaUpdateInfo`（byd 域名，同一实测 VIN）：HTTP 200，`ret=200`，`has_update=true, V1.4.0, push_time=2026-10-19 00:00:00`，约 0.27s。
- `00000000000000000`：`ret=200, has_update=false`。
- 腾势域名（同一实测 VIN）：`getOtaEncryptStr` 成功（JWT）；`getOtaUpdateInfo` `ret=200, has_update=false`。
- 方程豹域名（同一实测 VIN）：两个接口均 `ret=200`；info `has_update=false`。
- 负向探测：空 `param` → 外层 `ret=200` 但 `data.code=40000`；缺 `encryptData`/`vin` → `ret=400` + msg；未知方法 → `ret=404`；篡改 JWT 或 JWT 与 VIN 不匹配 → `ret=0` + 空 msg。
- 未触发过真实的 40015（无法在客户端伪造合法过期签名）；按 H5 错误码表与契约实现重试，并用 fake transport 单测覆盖。

### 7.3 全量 Gradle 测试

命令（在 `apps/tuileme` 下）：

```powershell
. D:\Androidcodingdir\scripts\env.ps1
.\gradlew.bat :app:testPhoneDebugUnitTest --console=plain
```

**结果：BUILD SUCCESSFUL（2026-12-29 12:51，耗时 5s）** —— 第二轮规则更新后由 core-r2 执行（`phoneDebug` 单元测试；本次 main 与全部 UI 模块同时编译通过，无阻塞）：

```
> Task :app:compilePhoneDebugKotlin UP-TO-DATE
> Task :app:compilePhoneDebugUnitTestKotlin
> Task :app:testPhoneDebugUnitTest

BUILD SUCCESSFUL in 5s
```

`app/build/test-results/testPhoneDebugUnitTest/TEST-*.xml` 汇总：**7 个测试类，97 条用例，failures=0，errors=0，skipped=0（97/97 通过）**：

| 测试类 | 用例数 | 结果 |
| --- | --- | --- |
| `VehicleCatalogTest` | 14 | 通过 |
| `OtaEvaluatorTest` | 23 | 通过 |
| `VinValidatorTest` | 4 | 通过 |
| `OtaRecordCodecTest` | 5 | 通过 |
| `OtaApiClientTest` | 25 | 通过 |
| `OtaRepositoryTest` | 18 | 通过 |
| `AppStoreTest` | 8 | 通过 |

过程说明：在 `task-1` 实现期间，全量编译一度被其他模块未完成文件阻塞（`MainActivity`/`OnboardingActivity` 引用的
`CarDashboardActivity` 尚未创建、`service` 包仍在编写）；当时编译日志中没有任何 `data/` 报错，并已用独立编译器确认
data 层可编译、第一版 68 条纯逻辑用例通过。其他模块补齐后 Gradle 全量任务通过（历史首版 94 条；第二轮规则后为 97 条）。

`task-6`（第二轮规则：每月 25 日计划日 + 提前 10 天窗口）更新后，再次执行上述命令：首次运行 97 条中 1 条新增的
Repository 边界用例失败，原因是测试里手写的 `queryCount` 期望值笔误（实际为 3 次：恰好提前 10 天查询 1 次 + 窗口内首次确认 1 次 + 之后旧版本粘性查询 1 次）；
修正测试断言后重跑 **BUILD SUCCESSFUL，97/97 通过**。该次为纯测试期望修正，未放宽任何旧断言，产品代码在第二次运行前未再改动。

## 8. 已知限制与注意事项

1. **非官方接口**：域名、路径、字段、错误码、风控策略均可能在不通知的情况下变化；H5 自身实现（如对 40015 的重试判断）也可能与真实返回不一致。客户端对未知字段/未知 ret 做了保守失败处理，不会崩溃。
2. **JWT 约 10 分钟有效**：每次 `fetchLatest` 都重新取加密串（不缓存 token）；40015 时最多重试 2 次（H5 为 3 次，本实现按契约收紧）。
3. **限流未公开**：默认自动查询 60s（可设 30/60/180/300s），请勿高频刷接口；手动刷新/多入口可能触发并发，Repository 已用 Mutex 单飞。
4. **无更新响应缺 `vin`/`brand`/`content_one`**：按空串保存；不要把 `record.vin` 当请求 VIN 使用。
5. **日期格式与提前窗口**：仅支持契约列出的六种（另容忍首尾空白）；其他格式（如 ISO `T` 分隔）一律按日期不明（保守算没推）。`push_time <= planAt - 10 天`（提前恰好 10 天或更早）为旧版本；`push_time > planAt - 10 天`（提前 9 天 23:59:59.999 起、计划日整点及以后）确认。官方字段只有秒精度，真实最早可表达的提前确认是 `planAt - 10 天 + 1 秒`。
6. **计划时刻**：第一批 2026-12-27 为官方已开启；第二/三批按「每月 25 日」估算（2027-01-25、2027-02-25），`Batch.isEstimated=true`，UI 必须标注预计/非官方。
7. **调试模拟的时间偏差**：见 §6.2；release 下方法仍可调用（UI 不暴露），不建议在真实用户路径使用。
8. **VIN 校验**：`^[A-Z0-9]{17}$`（规范化后）；比官方校验宽松（不做校验位/字符集限制），最终以官方返回为准。VIN 仅本地持久化 + 发官方接口；日志与错误文案不出现完整 VIN（服务端 msg 回显会脱敏）。
9. **Epoch/并发**：`fetchLatest` 期间切换车辆/解绑/debug 会丢弃旧请求结果（返回当前快照的 Success）；该次旧请求不计入新车询问次数。进程被杀时进行中的请求不会补写。
10. **测试边界**：`AppStore` / `OtaRepository` / `OtaStateBus` / `HttpURLConnection` 传输属 Android 运行时路径，未在纯 JVM 单测中执行（无 Robolectric 依赖，未修改 build.gradle）；其纯逻辑由 `OtaEvaluator`/`OtaRecordCodec`/`OtaClient` 单测与独立编译覆盖，真机/模拟器端到端由 lead 验证。修改 `OtaRecord`/`app/src/main` 后请重跑 `testPhoneDebugUnitTest`。
