package com.androidlab.tuileme.data

import org.json.JSONObject
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets

/**
 * 官方 OTA 查询接口客户端（真实接口，非官方文档；2026-12-29 实测）。
 *
 * 流程（与官方 H5 `otaQuery` 一致）：
 * 1. `POST {base}?s=Customer.SanFang.getOtaEncryptStr`，表单 `param=<VIN>` → `encryptData`（JWT，约 10 分钟有效）。
 * 2. `POST {base}?s=Customer.SanFang.getOtaUpdateInfo`，表单 `vin=<VIN>&encryptData=<JWT>` → OTA 展示数据。
 *
 * 错误：
 * - `ret != 200`（H5 错误码：40011 请求非法 / 40013 VIN 无效 / 40014 查询异常 / 40015 签名过期 / 40016 VIN 不匹配）。
 * - `ret == 40015` 时重新取加密串并重试，最多 2 次（共最多 3 次 info 请求）。
 * - 实测：JWT 被篡改或与 VIN 不匹配时官方返回 `ret=0` 且 `msg` 为空，同样按「签名失效」处理并重试。
 * - 外层 HTTP 非 2xx / 网络超时 / 非 JSON → 失败（中文可读文案，不重试）。
 *
 * 日志只输出品牌、HTTP 状态、ret、耗时；不输出完整 VIN、JWT 或表单。
 * 本文件不依赖 Android API（org.json 除外），可用 fake transport 做 JVM 单测。
 */
internal data class OtaEndpoint(
    val baseUrl: String,
    val origin: String,
    val referer: String,
)

/** 品牌 → 官方域名。王朝网 / 海洋网共用比亚迪域名；腾势、方程豹各有独立域名。 */
internal fun endpointFor(brand: Brand): OtaEndpoint = when (brand) {
    Brand.DYNASTY, Brand.OCEAN -> OtaEndpoint(
        baseUrl = "https://csccim.byd.com/",
        origin = "https://csccim.byd.com",
        referer = "https://csccim.byd.com/H5/mobile/otaQuery",
    )

    Brand.DENZA -> OtaEndpoint(
        baseUrl = "https://csccim.tengshiauto.com/",
        origin = "https://csccim.tengshiauto.com",
        referer = "https://csccim.tengshiauto.com/H5/mobile/otaQuery",
    )

    Brand.FANGCHENGBAO -> OtaEndpoint(
        baseUrl = "https://csccopen.fangchengbao.com/im/",
        origin = "https://csccopen.fangchengbao.com",
        referer = "https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery",
    )
}

internal const val OTA_QUERY_ENCRYPT = "?s=Customer.SanFang.getOtaEncryptStr"
internal const val OTA_QUERY_INFO = "?s=Customer.SanFang.getOtaUpdateInfo"
internal const val OTA_CONNECT_TIMEOUT_MS = 15_000
internal const val OTA_READ_TIMEOUT_MS = 15_000
internal const val OTA_MAX_TOKEN_REFRESHES = 2

internal const val OTA_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

/** 与 H5（axios）一致的请求头。 */
internal fun otaHeaders(endpoint: OtaEndpoint): Map<String, String> = linkedMapOf(
    "User-Agent" to OTA_USER_AGENT,
    "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
    "Accept" to "application/json, text/plain, */*",
    "X-Requested-With" to "XMLHttpRequest",
    "Referer" to endpoint.referer,
    "Origin" to endpoint.origin,
    "Accept-Encoding" to "identity",
)

/** `application/x-www-form-urlencoded` 编码（UTF-8，与浏览器表单一致）。 */
internal fun encodeForm(params: List<Pair<String, String>>): String =
    params.joinToString("&") { (key, value) ->
        URLEncoder.encode(key, StandardCharsets.UTF_8.name()) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    }

internal data class OtaHttpResponse(val httpCode: Int, val body: String)

/** 可替换的传输层（真实实现：[UrlConnectionOtaTransport]；单测用 fake）。 */
internal interface OtaHttpTransport {
    /** 阻塞 POST 表单。实现不得把表单内容写入日志。 */
    fun postForm(url: String, headers: Map<String, String>, formBody: String): OtaHttpResponse
}

/**
 * `HttpURLConnection` 实现：POST 表单、15s 连接/读取超时、不自动跟随重定向、`Accept-Encoding: identity`。
 */
internal class UrlConnectionOtaTransport(
    private val connectTimeoutMs: Int = OTA_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = OTA_READ_TIMEOUT_MS,
) : OtaHttpTransport {

    override fun postForm(url: String, headers: Map<String, String>, formBody: String): OtaHttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            useCaches = false
            doInput = true
            doOutput = true
            for ((name, value) in headers) setRequestProperty(name, value)
        }
        try {
            val bytes = formBody.toByteArray(StandardCharsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { out ->
                out.write(bytes)
                out.flush()
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { it.readBytes().toString(StandardCharsets.UTF_8) }.orEmpty()
            return OtaHttpResponse(code, body)
        } finally {
            connection.disconnect()
        }
    }
}

/** `OtaClient.fetch` 的结果。 */
internal sealed class OtaApiResult {
    data class Success(val record: OtaRecord) : OtaApiResult()

    /** @property ret 官方业务码（获得到时）；@property httpCode 外层 HTTP 状态（获得到时）。 */
    data class Failure(
        val message: String,
        val ret: Int? = null,
        val httpCode: Int? = null,
    ) : OtaApiResult()
}

/**
 * 真实接口调用 + 解析 + JWT 过期重试。
 *
 * @param transport 传输实现；单测注入 fake，生产使用 [UrlConnectionOtaTransport]。
 * @param log 日志回调（品牌/状态/ret/耗时）；生产由 Repository 接到 android.util.Log。
 */
internal class OtaClient(
    private val transport: OtaHttpTransport = UrlConnectionOtaTransport(),
    private val log: (String) -> Unit = {},
) {

    fun fetch(vin: String, brand: Brand): OtaApiResult {
        val endpoint = endpointFor(brand)
        var token: String? = null
        var tokenRefreshes = 0
        while (true) {
            if (token == null) {
                when (val tokenResult = requestToken(endpoint, brand, vin)) {
                    is TokenResult.Ok -> token = tokenResult.token
                    is TokenResult.Err -> return tokenResult.failure
                }
            }
            when (val infoResult = requestInfo(endpoint, brand, vin, token)) {
                is InfoResult.Ok -> return OtaApiResult.Success(infoResult.record)
                is InfoResult.Failure -> return infoResult.failure
                is InfoResult.TokenExpired -> {
                    token = null
                    if (tokenRefreshes >= OTA_MAX_TOKEN_REFRESHES) {
                        return OtaApiResult.Failure(
                            message = "多次重试后仍未通过官方签名校验：${infoResult.failure.message}",
                            ret = infoResult.failure.ret,
                            httpCode = infoResult.failure.httpCode,
                        )
                    }
                    tokenRefreshes++
                    log(
                        "ota token-invalid brand=$brand ret=${infoResult.failure.ret} " +
                            "refresh=$tokenRefreshes/$OTA_MAX_TOKEN_REFRESHES"
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------ steps

    private fun requestToken(endpoint: OtaEndpoint, brand: Brand, vin: String): TokenResult {
        val form = listOf("param" to vin)
        return when (val step = postForJson(endpoint, OTA_QUERY_ENCRYPT, brand, "encrypt", form)) {
            is HttpStep.Err -> TokenResult.Err(step.failure)
            is HttpStep.Ok -> {
                val json = step.json
                val ret = json.optInt("ret", Int.MIN_VALUE)
                if (ret != 200) {
                    return TokenResult.Err(
                        failureForRet("获取查询签名失败", ret, extractServerMessage(json), step.httpCode)
                    )
                }
                val data = json.optJSONObject("data")
                val code = data?.optInt("code", 0) ?: 0
                val token = data?.optJSONObject("data")?.stringOrEmpty("encryptData").orEmpty()
                if (code != 0 || token.isEmpty()) {
                    val msg = data?.let { extractServerMessage(it) }.orEmpty()
                    return TokenResult.Err(failureForRet("获取查询签名失败", code, msg, step.httpCode))
                }
                TokenResult.Ok(token)
            }
        }
    }

    private fun requestInfo(endpoint: OtaEndpoint, brand: Brand, vin: String, token: String): InfoResult {
        val form = listOf("vin" to vin, "encryptData" to token)
        return when (val step = postForJson(endpoint, OTA_QUERY_INFO, brand, "info", form)) {
            is HttpStep.Err -> InfoResult.Failure(step.failure)
            is HttpStep.Ok -> {
                val json = step.json
                val httpCode = step.httpCode
                val ret = json.optInt("ret", Int.MIN_VALUE)
                val msg = extractServerMessage(json)
                // 40015 = EXPIRED_SIGN（H5 错误码表）。实测 JWT 被篡改/VIN 不匹配时返回 ret=0 且 msg 为空，
                // 同样按签名失效处理：重新取加密串并重试。
                if (ret == 40015 || (ret == 0 && msg.isEmpty())) {
                    return InfoResult.TokenExpired(failureForRet("查询升级信息失败", ret, msg, httpCode))
                }
                if (ret != 200) {
                    return InfoResult.Failure(failureForRet("查询升级信息失败", ret, msg, httpCode))
                }
                val data = json.optJSONObject("data")
                    ?: return InfoResult.Failure(
                        OtaApiResult.Failure("官方返回缺少 data 字段。", ret = ret, httpCode = httpCode)
                    )
                if (!data.has("has_update") || data.isNull("has_update")) {
                    return InfoResult.Failure(
                        OtaApiResult.Failure("官方返回缺少 has_update 字段。", ret = ret, httpCode = httpCode)
                    )
                }
                val pushRaw = data.stringOrEmpty("push_time")
                val record = OtaRecord(
                    hasUpdate = data.optBoolean("has_update", false),
                    version = data.stringOrEmpty("version"),
                    pushTimeRaw = pushRaw,
                    pushTimeMillis = OtaEvaluator.parsePushTime(pushRaw),
                    title = data.stringOrEmpty("title"),
                    content = data.stringOrEmpty("content"),
                    contentOne = data.stringOrEmpty("content_one"),
                    brand = data.stringOrEmpty("brand"),
                    vin = data.stringOrEmpty("vin"),
                )
                InfoResult.Ok(record)
            }
        }
    }

    // ------------------------------------------------------------ transport + parsing helpers

    private fun postForJson(
        endpoint: OtaEndpoint,
        path: String,
        brand: Brand,
        step: String,
        form: List<Pair<String, String>>,
    ): HttpStep {
        val startedAt = System.nanoTime()
        val response: OtaHttpResponse = try {
            transport.postForm(endpoint.baseUrl + path, otaHeaders(endpoint), encodeForm(form))
        } catch (e: Exception) {
            log("ota $step io-error brand=$brand err=${e.javaClass.simpleName} elapsedMs=${elapsedMs(startedAt)}")
            return HttpStep.Err(networkFailure(e))
        }
        log("ota $step brand=$brand http=${response.httpCode} elapsedMs=${elapsedMs(startedAt)}")
        if (response.httpCode !in 200..299) {
            val detail = parseObject(response.body)?.let { extractServerMessage(it) }.orEmpty()
            return HttpStep.Err(httpFailure(response.httpCode, detail))
        }
        val json = parseObject(response.body)
            ?: return HttpStep.Err(
                OtaApiResult.Failure(
                    "官方接口返回了无法解析的内容（不是合法 JSON），稍后再试。",
                    httpCode = response.httpCode,
                )
            )
        return HttpStep.Ok(json, response.httpCode)
    }
}

// ------------------------------------------------------------ private outcomes

private sealed class TokenResult {
    data class Ok(val token: String) : TokenResult()
    data class Err(val failure: OtaApiResult.Failure) : TokenResult()
}

private sealed class InfoResult {
    data class Ok(val record: OtaRecord) : InfoResult()
    data class Failure(val failure: OtaApiResult.Failure) : InfoResult()
    data class TokenExpired(val failure: OtaApiResult.Failure) : InfoResult()
}

private sealed class HttpStep {
    data class Ok(val json: JSONObject, val httpCode: Int) : HttpStep()
    data class Err(val failure: OtaApiResult.Failure) : HttpStep()
}

// ------------------------------------------------------------ pure helpers

private fun elapsedMs(startedAtNanos: Long): Long = (System.nanoTime() - startedAtNanos) / 1_000_000L

private fun parseObject(body: String): JSONObject? {
    val trimmed = body.trim().removePrefix("\uFEFF")
    if (trimmed.isEmpty()) return null
    return try {
        JSONObject(trimmed)
    } catch (_: Throwable) {
        null
    }
}

private fun JSONObject.stringOrEmpty(name: String): String = if (isNull(name)) "" else optString(name, "")

/** 去掉多余空白、把疑似 VIN 的 17 位字母数字串脱敏、限制长度；永不把完整 VIN 写进错误文案。 */
private val VIN_LIKE = Regex("[A-Za-z0-9]{17}")

private fun sanitizeServerMessage(raw: String): String {
    val compact = raw.replace(Regex("\\s+"), " ").trim()
    if (compact.isEmpty()) return ""
    val masked = VIN_LIKE.replace(compact) { match -> VinValidator.mask(match.value) }
    return if (masked.length > 80) masked.take(80) + "…" else masked
}

private fun extractServerMessage(json: JSONObject): String {
    val own = json.stringOrEmpty("msg")
    if (own.isNotBlank()) return sanitizeServerMessage(own)
    val inner = json.optJSONObject("data")?.stringOrEmpty("msg").orEmpty()
    if (inner.isNotBlank()) return sanitizeServerMessage(inner)
    return ""
}

private fun failureForRet(action: String, ret: Int, serverMsg: String, httpCode: Int?): OtaApiResult.Failure {
    val label = when (ret) {
        40011 -> "请求非法（40011）"
        40013 -> "VIN 无效（40013）"
        40014 -> "官方查询服务异常（40014）"
        40015 -> "查询签名已过期（40015）"
        40016 -> "VIN 与签名不匹配（40016）"
        40000 -> "缺少参数（40000）"
        400 -> "请求缺少必要参数（400）"
        404 -> "接口服务不存在（404）"
        0 -> "查询签名校验失败（ret=0）"
        else -> "接口返回异常（ret=$ret）"
    }
    val suffix = if (serverMsg.isNotBlank()) "：$serverMsg" else ""
    return OtaApiResult.Failure(message = "$action：$label$suffix", ret = ret, httpCode = httpCode)
}

private fun httpFailure(code: Int, detail: String): OtaApiResult.Failure {
    val base = when (code) {
        401, 403 -> "官方接口拒绝了请求（HTTP $code）"
        404 -> "官方接口地址不可用（HTTP 404）"
        429 -> "官方接口请求过于频繁（HTTP 429）"
        in 500..599 -> "官方接口暂时不可用（HTTP $code）"
        else -> "官方接口 HTTP 错误（$code）"
    }
    val suffix = if (detail.isNotBlank()) "：$detail" else ""
    return OtaApiResult.Failure(message = "$base$suffix", httpCode = code)
}

private fun networkFailure(e: Exception): OtaApiResult.Failure = when (e) {
    is SocketTimeoutException -> OtaApiResult.Failure("网络请求超时（15 秒），请检查网络后再试。")
    is UnknownHostException -> OtaApiResult.Failure("网络不可用，连不上官方接口，请检查网络后再试。")
    is ConnectException -> OtaApiResult.Failure("连接官方接口失败，请检查网络后再试。")
    else -> OtaApiResult.Failure("网络请求失败（${e.javaClass.simpleName}），稍后再试。")
}
