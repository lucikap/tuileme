package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * OtaClient 的纯 JVM 测试：用 fake transport 校验请求头/表单/域名、JSON 解析、错误码映射、
 * 40015 重新取串重试（最多 2 次）。**不访问真实网络**（真实接口由 lead 在设备上验证）。
 */
class OtaApiClientTest {

    // ------------------------------------------------------------ fake transport

    private data class Req(val url: String, val headers: Map<String, String>, val body: String)

    private class FakeTransport(
        private val responder: (Req, Int) -> OtaHttpResponse,
    ) : OtaHttpTransport {
        val requests = mutableListOf<Req>()

        override fun postForm(url: String, headers: Map<String, String>, formBody: String): OtaHttpResponse {
            val request = Req(url, headers.toMap(), formBody)
            requests += request
            return responder(request, requests.size)
        }
    }

    private fun client(responder: (Req, Int) -> OtaHttpResponse): Pair<OtaClient, FakeTransport> {
        val transport = FakeTransport(responder)
        return OtaClient(transport) to transport
    }

    private fun isToken(req: Req) = req.url.contains("getOtaEncryptStr")
    private fun isInfo(req: Req) = req.url.contains("getOtaUpdateInfo")

    private val okToken = OtaHttpResponse(200, TestFixtures.ENCRYPT_OK_JSON)
    private val okInfo = OtaHttpResponse(200, TestFixtures.OLD_VERSION_JSON)

    private fun tokenJson(token: String): String =
        """{"ret":200,"data":{"code":0,"msg":"success","data":{"encryptData":"$token"}},"msg":"","request_id":"t"}"""

    private fun infoJson(hasUpdate: Boolean, version: String, pushTime: String): String =
        """{"ret":200,"data":{"brand":"byd","vin":"${TestFixtures.TEST_VIN}","has_update":$hasUpdate,"title":"您的车辆可升级OTA","content":"本次车辆升级版本：$version","content_one":"预估推送时间：$pushTime,开始分批推送","version":"$version","push_time":"$pushTime"},"msg":"","request_id":"r"}"""

    // ------------------------------------------------------------ happy path

    @Test
    fun fetch_sendsH5CompatibleRequest_andParsesRealOldVersionResponse() {
        val (client, transport) = client { req, _ -> if (isToken(req)) okToken else okInfo }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)

        assertTrue("应成功解析真实旧版本响应: $result", result is OtaApiResult.Success)
        val record = (result as OtaApiResult.Success).record
        assertTrue(record.hasUpdate)
        assertEquals("V1.4.0", record.version)
        assertEquals("2026-10-19 00:00:00", record.pushTimeRaw)
        assertEquals(TestFixtures.shanghai(2026, 10, 19), record.pushTimeMillis)
        assertEquals("byd", record.brand)
        assertEquals(TestFixtures.TEST_VIN, record.vin)
        assertEquals("您的车辆可升级OTA", record.title)
        assertEquals("本次车辆升级版本：V1.4.0", record.content)
        assertEquals("预估推送时间：2026年10月19日,开始分批推送", record.contentOne)

        assertEquals(2, transport.requests.size)
        val tokenReq = transport.requests[0]
        val infoReq = transport.requests[1]
        assertEquals("https://csccim.byd.com/?s=Customer.SanFang.getOtaEncryptStr", tokenReq.url)
        assertEquals("param=${TestFixtures.TEST_VIN}", tokenReq.body)
        assertEquals("https://csccim.byd.com/?s=Customer.SanFang.getOtaUpdateInfo", infoReq.url)
        assertEquals("vin=${TestFixtures.TEST_VIN}&encryptData=header.payload.sig", infoReq.body)

        for (req in transport.requests) {
            assertEquals("application/x-www-form-urlencoded; charset=UTF-8", req.headers["Content-Type"])
            assertEquals("application/json, text/plain, */*", req.headers["Accept"])
            assertEquals("XMLHttpRequest", req.headers["X-Requested-With"])
            assertEquals("https://csccim.byd.com/H5/mobile/otaQuery", req.headers["Referer"])
            assertEquals("https://csccim.byd.com", req.headers["Origin"])
            assertEquals("identity", req.headers["Accept-Encoding"])
            assertNotNull(req.headers["User-Agent"])
            assertTrue(req.headers["User-Agent"]!!.contains("Android"))
            assertTrue(req.headers["User-Agent"]!!.contains("Chrome"))
            // VIN 只放表单，不放 URL（避免被访问日志记录）。
            assertFalse(req.url.contains(TestFixtures.TEST_VIN))
        }
        // 真实旧版本响应判定：V1.4.0@2026-10-19 对三批（含提前 10 天窗口）都必须是旧版本，不确认。
        for (model in listOf(TestFixtures.MODEL_BATCH1, TestFixtures.MODEL_BATCH2, TestFixtures.MODEL_BATCH3)) {
            val eval = OtaEvaluator.evaluate(record, model, TestFixtures.NOW)
            assertTrue("${model.fullName}: 真实旧版本应判 hasOldUpdate", eval.hasOldUpdate)
            assertFalse("${model.fullName}: 真实旧版本不得确认", eval.confirmed)
        }
    }

    @Test
    fun fetch_earlyPushWithinTenDays_parsesAndConfirms_butExactlyTenDaysIsOld() {
        // 第二批计划 2027-01-25；提前 5 天推送（2027-01-20）→ 新版本。
        val (earlyClient, _) = client { req, _ ->
            if (isToken(req)) okToken else OtaHttpResponse(200, infoJson(true, "V1.5.0", "2027-01-20 10:00:00"))
        }
        val earlyResult = earlyClient.fetch(TestFixtures.TEST_VIN, Brand.OCEAN)
        assertTrue(earlyResult is OtaApiResult.Success)
        val earlyRecord = (earlyResult as OtaApiResult.Success).record
        assertEquals(TestFixtures.shanghai(2027, 1, 20, 10, 0, 0), earlyRecord.pushTimeMillis)
        val earlyEval = OtaEvaluator.evaluate(earlyRecord, TestFixtures.MODEL_BATCH2, TestFixtures.NOW)
        assertTrue("提前不足 10 天的推送应确认", earlyEval.confirmed)
        assertEquals(WaitPhase.CONFIRMED, earlyEval.phase)
        assertEquals(100f, earlyEval.progressPercent, 0.0001f)
        assertFalse(earlyEval.hasOldUpdate)
        assertNotNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(TestFixtures.TEST_VIN, TestFixtures.MODEL_BATCH2.id, TestFixtures.NOW),
                TestFixtures.MODEL_BATCH2,
                earlyRecord,
            )
        )

        // 提前恰好 10 天（2027-01-15 00:00:00）→ 仍为旧版本，不确认。
        val (oldClient, _) = client { req, _ ->
            if (isToken(req)) okToken else OtaHttpResponse(200, infoJson(true, "V1.5.0", "2027-01-15 00:00:00"))
        }
        val oldRecord = ((oldClient.fetch(TestFixtures.TEST_VIN, Brand.OCEAN)) as OtaApiResult.Success).record
        val oldEval = OtaEvaluator.evaluate(oldRecord, TestFixtures.MODEL_BATCH2, TestFixtures.NOW)
        assertFalse(oldEval.confirmed)
        assertTrue(oldEval.hasOldUpdate)
        assertNull(
            OtaEvaluator.confirmKey(
                VehicleProfile(TestFixtures.TEST_VIN, TestFixtures.MODEL_BATCH2.id, TestFixtures.NOW),
                TestFixtures.MODEL_BATCH2,
                oldRecord,
            )
        )
    }

    @Test
    fun fetch_hasUpdateFalse_parsesNoUpdateRecord() {
        val (client, _) = client { req, _ -> if (isToken(req)) okToken else OtaHttpResponse(200, TestFixtures.NO_UPDATE_JSON) }
        val result = client.fetch(TestFixtures.NO_UPDATE_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Success)
        val record = (result as OtaApiResult.Success).record
        assertFalse(record.hasUpdate)
        assertEquals("", record.version)
        assertEquals("", record.pushTimeRaw)
        assertNull(record.pushTimeMillis)
        assertEquals("车辆不在本次升级范围", record.title)
        assertEquals("系统数据同步存在延迟，可持续关注官方OTA升级通知", record.content)
        // 官方无更新响应不含 vin/brand 字段 → 按空串保留（UI 展示用 profile 的 VIN）。
        assertEquals("", record.vin)
        assertEquals("", record.brand)
        assertFalse(OtaEvaluator.evaluate(record, TestFixtures.MODEL_BATCH1, TestFixtures.NOW).confirmed)
    }

    // ------------------------------------------------------------ 三个品牌域名

    @Test
    fun endpoints_matchAllThreeBrandDomains() {
        // 王朝网 / 海洋网共用比亚迪域名。
        val byd = endpointFor(Brand.DYNASTY)
        assertEquals("https://csccim.byd.com/", byd.baseUrl)
        assertEquals("https://csccim.byd.com", byd.origin)
        assertEquals("https://csccim.byd.com/H5/mobile/otaQuery", byd.referer)
        assertEquals(byd, endpointFor(Brand.OCEAN))

        val denza = endpointFor(Brand.DENZA)
        assertEquals("https://csccim.tengshiauto.com/", denza.baseUrl)
        assertEquals("https://csccim.tengshiauto.com", denza.origin)
        assertEquals("https://csccim.tengshiauto.com/H5/mobile/otaQuery", denza.referer)

        val fcb = endpointFor(Brand.FANGCHENGBAO)
        assertEquals("https://csccopen.fangchengbao.com/im/", fcb.baseUrl)
        assertEquals("https://csccopen.fangchengbao.com", fcb.origin)
        assertEquals("https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery", fcb.referer)
    }

    @Test
    fun fetch_usesBrandSpecificEndpointForDenzaAndFangchengbao() {
        val denza = Brand.DENZA
        val (denzaClient, denzaTransport) = client { req, _ -> if (isToken(req)) okToken else okInfo }
        assertTrue(denzaClient.fetch(TestFixtures.TEST_VIN, denza) is OtaApiResult.Success)
        assertEquals(
            "https://csccim.tengshiauto.com/?s=Customer.SanFang.getOtaEncryptStr",
            denzaTransport.requests[0].url,
        )
        assertEquals(
            "https://csccim.tengshiauto.com/?s=Customer.SanFang.getOtaUpdateInfo",
            denzaTransport.requests[1].url,
        )
        for (req in denzaTransport.requests) {
            assertEquals("https://csccim.tengshiauto.com", req.headers["Origin"])
            assertEquals("https://csccim.tengshiauto.com/H5/mobile/otaQuery", req.headers["Referer"])
        }

        val fcb = Brand.FANGCHENGBAO
        val (fcbClient, fcbTransport) = client { req, _ -> if (isToken(req)) okToken else okInfo }
        assertTrue(fcbClient.fetch(TestFixtures.TEST_VIN, fcb) is OtaApiResult.Success)
        assertEquals(
            "https://csccopen.fangchengbao.com/im/?s=Customer.SanFang.getOtaEncryptStr",
            fcbTransport.requests[0].url,
        )
        assertEquals(
            "https://csccopen.fangchengbao.com/im/?s=Customer.SanFang.getOtaUpdateInfo",
            fcbTransport.requests[1].url,
        )
        for (req in fcbTransport.requests) {
            assertEquals("https://csccopen.fangchengbao.com", req.headers["Origin"])
            assertEquals("https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery", req.headers["Referer"])
        }
    }

    // ------------------------------------------------------------ 40015 重试

    @Test
    fun ret40015_refreshesTokenAndRetries_thenSucceeds() {
        var tokenSerial = 0
        val infoTokens = mutableListOf<String>()
        val (client, transport) = client { req, _ ->
            if (isToken(req)) {
                tokenSerial++
                OtaHttpResponse(200, tokenJson("token-$tokenSerial"))
            } else {
                infoTokens += req.body.substringAfter("encryptData=")
                if (infoTokens.size == 1) {
                    OtaHttpResponse(200, """{"ret":40015,"data":{},"msg":"","request_id":"r1"}""")
                } else {
                    okInfo
                }
            }
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.OCEAN)
        assertTrue("40015 后重新取串重试应成功: $result", result is OtaApiResult.Success)
        assertEquals(4, transport.requests.size) // token1, info1(40015), token2, info2(ok)
        assertEquals(2, transport.requests.count { isToken(it) })
        assertEquals(2, transport.requests.count { isInfo(it) })
        assertEquals(listOf("token-1", "token-2"), infoTokens)
        assertEquals("param=${TestFixtures.TEST_VIN}", transport.requests[2].body)
    }

    @Test
    fun ret40015_retriesAtMostTwice_thenFails() {
        val expired = """{"ret":40015,"data":{},"msg":"","request_id":"r"}"""
        val (client, transport) = client { req, _ ->
            if (isToken(req)) okToken else OtaHttpResponse(200, expired)
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(40015, failure.ret)
        assertTrue("错误文案应含 40015 或 签名: ${failure.message}", failure.message.contains("40015"))
        // 初始 1 次 + 重试 2 次 = 3 次 info；每次 40015 都重新取串 = 3 次 token。
        assertEquals(3, transport.requests.count { isToken(it) })
        assertEquals(3, transport.requests.count { isInfo(it) })
        assertEquals(6, transport.requests.size)
    }

    @Test
    fun ret0WithEmptyMsg_isTreatedAsTokenInvalid_andRetried() {
        // 实测：JWT 被篡改/VIN 不匹配时官方返回 ret=0 且 msg 为空。
        var infoCalls = 0
        val (client, transport) = client { req, _ ->
            if (isToken(req)) {
                okToken
            } else {
                infoCalls++
                if (infoCalls == 1) {
                    OtaHttpResponse(200, """{"ret":0,"data":{},"msg":"","request_id":"r"}""")
                } else {
                    okInfo
                }
            }
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue("ret=0 空 msg 应按签名失效重试并成功: $result", result is OtaApiResult.Success)
        assertEquals(2, infoCalls)
        assertEquals(4, transport.requests.size)
        assertEquals(2, transport.requests.count { isToken(it) })
    }

    @Test
    fun ret40015_thenNonTokenError_returnsThatErrorWithoutFurtherRetry() {
        var infoCalls = 0
        val (client, transport) = client { req, _ ->
            if (isToken(req)) {
                okToken
            } else {
                infoCalls++
                if (infoCalls == 1) {
                    OtaHttpResponse(200, """{"ret":40015,"data":{},"msg":"","request_id":"r"}""")
                } else {
                    OtaHttpResponse(200, """{"ret":40013,"data":{},"msg":"无效VIN","request_id":"r"}""")
                }
            }
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(40013, failure.ret)
        assertTrue(failure.message.contains("40013"))
        assertEquals(4, transport.requests.size)
    }

    // ------------------------------------------------------------ 业务/HTTP/解析错误

    @Test
    fun businessError40013_failsWithoutRetry() {
        val (client, transport) = client { req, _ ->
            if (isToken(req)) okToken
            else OtaHttpResponse(200, """{"ret":40013,"data":{},"msg":"无效VIN","request_id":"r"}""")
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(40013, failure.ret)
        assertEquals(200, failure.httpCode)
        assertTrue("应映射 40013: ${failure.message}", failure.message.contains("40013"))
        assertTrue(failure.message.contains("VIN"))
        assertEquals(2, transport.requests.size)
        assertEquals(1, transport.requests.count { isToken(it) })
    }

    @Test
    fun businessErrors_mapKnownH5CodesToReadableMessages() {
        val codes = mapOf(
            40011 to "40011",
            40014 to "40014",
            40016 to "40016",
            40000 to "40000",
        )
        for ((code, label) in codes) {
            val (client, _) = client { req, _ ->
                if (isToken(req)) okToken
                else OtaHttpResponse(200, """{"ret":$code,"data":{},"msg":"","request_id":"r"}""")
            }
            val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
            assertTrue("ret=$code 应为 Failure", result is OtaApiResult.Failure)
            val failure = result as OtaApiResult.Failure
            assertEquals(code, failure.ret)
            assertTrue("ret=$code 文案应含错误码: ${failure.message}", failure.message.contains(label))
            assertFalse(failure.message.contains(TestFixtures.TEST_VIN))
        }
    }

    @Test
    fun httpErrorOnTokenEndpoint_failsWithHttpCode() {
        val (client, transport) = client { _, _ -> OtaHttpResponse(500, "server error") }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(500, failure.httpCode)
        assertTrue("应提示 HTTP 500: ${failure.message}", failure.message.contains("500"))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun httpErrorOnInfoEndpoint_fails() {
        val (client, transport) = client { req, _ ->
            if (isToken(req)) okToken else OtaHttpResponse(503, "unavailable")
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(503, failure.httpCode)
        assertTrue(failure.message.contains("503"))
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun nonJson200Body_failsGracefully() {
        val (client, transport) = client { req, _ ->
            if (isToken(req)) OtaHttpResponse(200, "<html>gateway page</html>") else okInfo
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertTrue("应提示无法解析: ${failure.message}", failure.message.contains("无法解析"))
        assertNull(failure.ret)
        assertEquals(200, failure.httpCode)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun encryptResponseWithDataCode40000_failsWithMessage() {
        val (client, transport) = client { _, _ ->
            OtaHttpResponse(
                200,
                """{"ret":200,"data":{"code":40000,"msg":"缺少参数","data":[]},"msg":"","request_id":"r"}""",
            )
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(40000, failure.ret)
        assertTrue("应含 缺少参数/40000: ${failure.message}", failure.message.contains("缺少参数") || failure.message.contains("40000"))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun encryptResponseWithoutToken_fails() {
        val (client, _) = client { _, _ ->
            OtaHttpResponse(200, """{"ret":200,"data":{"code":0,"msg":"success","data":{}},"msg":"","request_id":"r"}""")
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        assertTrue((result as OtaApiResult.Failure).message.contains("获取查询签名失败"))
    }

    @Test
    fun infoResponseMissingHasUpdate_failsGracefully() {
        val (client, _) = client { req, _ ->
            if (isToken(req)) okToken
            else OtaHttpResponse(200, """{"ret":200,"data":{"version":"V1.5.0"},"msg":"","request_id":"r"}""")
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertTrue("应提示缺少 has_update: ${failure.message}", failure.message.contains("has_update"))
        assertEquals(200, failure.ret)
    }

    @Test
    fun infoResponseMissingData_failsGracefully() {
        val (client, _) = client { req, _ ->
            if (isToken(req)) okToken
            else OtaHttpResponse(200, """{"ret":200,"data":{},"msg":"","request_id":"r"}""")
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        assertTrue((result as OtaApiResult.Failure).message.contains("has_update"))
    }

    // ------------------------------------------------------------ 网络异常 / 编码 / 隐私

    @Test
    fun socketTimeout_failsWithReadableMessage_noRetry() {
        val (client, transport) = client { _, _ -> throw SocketTimeoutException("read timed out") }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertTrue("应提示超时: ${failure.message}", failure.message.contains("超时"))
        assertNull(failure.ret)
        assertNull(failure.httpCode)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun ioException_failsWithoutLeakingVinOrUrl() {
        val (client, _) = client { _, _ -> throw java.io.IOException("boom for ${TestFixtures.TEST_VIN}") }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertFalse("异常 message 不应直接透传（可能含 VIN）", failure.message.contains(TestFixtures.TEST_VIN))
        assertTrue(failure.message.contains("网络请求失败"))
    }

    @Test
    fun jwtWithSpecialChars_isFormEncodedInInfoBody() {
        val (client, transport) = client { req, _ ->
            if (isToken(req)) {
                OtaHttpResponse(200, tokenJson("a+b/c=d&e f"))
            } else {
                okInfo
            }
        }
        assertTrue(client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY) is OtaApiResult.Success)
        val infoBody = transport.requests[1].body
        assertEquals("vin=${TestFixtures.TEST_VIN}&encryptData=a%2Bb%2Fc%3Dd%26e+f", infoBody)
    }

    @Test
    fun encodeForm_encodesKeysAndValues() {
        assertEquals("param=LC0TEST0000000001", encodeForm(listOf("param" to "LC0TEST0000000001")))
        assertEquals("a=1&b=x+y%26z", encodeForm(listOf("a" to "1", "b" to "x y&z")))
        // 表单编码里空格是 '+'（不是 %20），加号本身编码为 %2B。
        assertEquals("k+ey=v%2B", encodeForm(listOf("k ey" to "v+")))
    }

    @Test
    fun serverMessageEchoingVin_isMaskedInFailure() {
        val (client, _) = client { req, _ ->
            if (isToken(req)) okToken
            else OtaHttpResponse(
                200,
                """{"ret":40016,"data":{},"msg":"VIN ${TestFixtures.TEST_VIN} 与签名不匹配","request_id":"r"}""",
            )
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Failure)
        val failure = result as OtaApiResult.Failure
        assertEquals(40016, failure.ret)
        assertFalse("错误文案不得含完整 VIN", failure.message.contains(TestFixtures.TEST_VIN))
        assertTrue("应保留脱敏后的片段: ${failure.message}", failure.message.contains("LC0TE"))
        assertTrue(failure.message.contains("不匹配"))
    }

    @Test
    fun infoResponse_hasUpdateTrueWithWeirdDate_keepsRawAndNullMillis() {
        val (client, _) = client { req, _ ->
            if (isToken(req)) okToken
            else OtaHttpResponse(
                200,
                """{"ret":200,"data":{"has_update":true,"version":"V1.5.0","push_time":"待定","title":"t","content":"c","content_one":"co","brand":"byd","vin":"${TestFixtures.TEST_VIN}"},"msg":"","request_id":"r"}""",
            )
        }
        val result = client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY)
        assertTrue(result is OtaApiResult.Success)
        val record = (result as OtaApiResult.Success).record
        assertTrue(record.hasUpdate)
        assertEquals("待定", record.pushTimeRaw)
        assertNull(record.pushTimeMillis)
        val eval = OtaEvaluator.evaluate(record, TestFixtures.MODEL_BATCH1, TestFixtures.NOW)
        assertTrue(eval.hasUnverifiableUpdate)
        assertFalse(eval.confirmed)
    }

    @Test
    fun logCallback_doesNotReceiveFullVin() {
        val logs = mutableListOf<String>()
        val transport = FakeTransport { req, _ -> if (isToken(req)) okToken else okInfo }
        val client = OtaClient(transport) { logs += it }
        assertTrue(client.fetch(TestFixtures.TEST_VIN, Brand.DYNASTY) is OtaApiResult.Success)
        val joined = logs.joinToString("\n")
        assertFalse("日志不得包含完整 VIN:\n$joined", joined.contains(TestFixtures.TEST_VIN))
        assertFalse("日志不得包含 JWT:\n$joined", joined.contains("header.payload.sig"))
        assertTrue(logs.any { it.contains("brand=DYNASTY") || it.contains("brand=") })
        assertTrue(logs.any { it.contains("http=200") })
        assertTrue(logs.any { it.contains("elapsedMs=") })
    }
}
