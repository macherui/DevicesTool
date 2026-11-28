package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 两步验证之后「按官方顺序重跑 auth2」的纯 JVM 回归测试（**不联网**：HTTP 全部由假 transport 注入）。
 *
 * 钉住的是官方 LoginServiceImpl.kt 的取值顺序（第 66-92 行 login、190-213 行 verifyTwoFactorTicket）：
 *
 *  1. verifyPhone / verifyEmail 通过（code==0）→ **GET(location)**，带 identity_session，逐跳吸收 Set-Cookie；
 *  2. 然后**重新整跑一遍 serviceLoginAuth2**，这一次必须带 cookie jar（identity_session），
 *     服务端才会回 result=ok + ssecurity——这是 ssecurity 的**唯一**合法来源（139-141 行）；
 *  3. 这一遍仍没有 ssecurity，才落三级补救（响应值 → 缓存 → /pass/serviceLogin）；
 *  4. 三级补救全空时**不再**把会话当成「登录态可用」，日志里写 `全部失败`。
 *
 * 为什么必须能测：真机上那台 ROM 的 logcat 被关了（ro.debuggable=0、缓冲区 0B），
 * 唯一取证口是应用内日志页；如果连「到底有没有重跑 auth2、这一遍带没带 cookie」都要靠猜，
 * 下一次真机复现还是只能猜。
 */
class RomLoginTwoFactorAuth2Test {

    private lateinit var http: FakeTransport
    private lateinit var client: RomLoginClient

    @Before
    fun setUp() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Info)
        AppLog.logcatSink = null
        http = FakeTransport()
        client = RomLoginClient(http)
    }

    // ———— 1. 官方顺序：verify → GET(location) → 重跑 auth2（带 jar） ————

    @Test
    fun twoFactor_verifyOk_rerunsAuth2WithJarAndTakesSsecurityFromSecondResponse() {
        scriptHappyTwoFactor()

        val first = client.login("u@example.com", "p", global = false)
        assertTrue(
            "第一步应当要求两步验证：" + first.diag.report,
            first.result is RomLoginResult.TwoFactorRequired,
        )

        val outcome = client.submitTicket("u@example.com", "p", false, flag = 4, ticket = "123456")
        val success = outcome.result as? RomLoginResult.Success
        assertNotNull("验证码通过后必须登录成功：" + outcome.diag.report, success)
        assertEquals("ssecurity 必须取自 auth2#2 的响应", "SSEC-AUTH2-SECOND", success!!.data.ssecurity)
        assertEquals("serviceToken 来自 auth2#2 location 的 302", "ST-1", success.data.serviceToken)

        // auth2 必须被**重跑一遍**：第一遍无 cookie，第二遍带 identity_session
        val auth2Calls = http.posts("/pass/serviceLoginAuth2")
        assertEquals("两步验证通过后必须重跑 auth2（共 2 次）", 2, auth2Calls.size)
        assertNull("第一遍 auth2 必须无 cookie（rna 的登录 POST 无状态）", auth2Calls[0].cookie)
        val secondCookie = auth2Calls[1].cookie.orEmpty()
        assertTrue("第二遍 auth2 必须带 identity_session：" + secondCookie, secondCookie.contains("identity_session=IDS-1"))
        assertTrue("verify location 那一跳的 Set-Cookie 也得进 jar：" + secondCookie, secondCookie.contains("pass_ptd=PT-FROM-VERIFY"))

        // 官方顺序：GET(location) 在重跑 auth2**之前**
        val verifyHopIndex = http.requests.indexOfFirst { it.method == "GET" && it.url.contains("identityToken=TOK") }
        val secondAuth2Index = http.requests.indexOfLast { it.method == "POST" && it.url.contains("/pass/serviceLoginAuth2") }
        assertTrue("官方顺序：先 GET(verify 的 location) 再重跑 auth2", verifyHopIndex >= 0 && verifyHopIndex < secondAuth2Index)

        // 重跑 auth2 的表单：验证已通过 → 不带 captCode；_json=true；sid 与首次一致
        val body = auth2Calls[1].formBody.orEmpty()
        assertFalse("验证码已通过，重跑 auth2 不该再带 captCode", body.contains("captCode"))
        assertTrue("_json=true 必须一致：" + body, body.contains("_json=true"))
        assertTrue("sid 必须与首次一致：" + body, body.contains("sid=miuiromota"))

        // 日志：一行来源 + 长度（值不出现）
        val line = AppLog.snapshot().firstOrNull { it.message.contains("ssecurity 来源=auth2#2") }
        assertNotNull("成功时必须写明 ssecurity 来源：" + AppLog.dump(), line)
        assertEquals(LogLevel.Info, line!!.level)
        assertTrue("日志里要有长度：" + line.message, line.message.contains("长度=" + "SSEC-AUTH2-SECOND".length))
        assertFalse("ssecurity 明文绝不能进日志", line.message.contains("SSEC-AUTH2-SECOND"))
    }

    // ———— 2. auth2#2 仍无 ssecurity → 落 serviceLogin 三级补救 ————

    @Test
    fun secondAuth2WithoutSsecurity_fallsBackToServiceLoginRecovery() {
        scriptTwoFactor(secondAuth2 = AUTH2_SECOND_WITHOUT_SSECURITY, serviceLogin = SERVICE_LOGIN_WITH_SSECURITY)

        client.login("u@example.com", "p", global = false)
        val outcome = client.submitTicket("u@example.com", "p", false, flag = 4, ticket = "123456")
        val success = outcome.result as? RomLoginResult.Success
        assertNotNull("补救拿回 ssecurity 后仍应登录成功：" + outcome.diag.report, success)
        assertEquals("ssecurity 来自 /pass/serviceLogin", "SSEC-FROM-SERVICE-LOGIN", success!!.data.ssecurity)

        // 补救端点确实被问了一次（拿 serviceToken / passToken 换 ssecurity）
        val recovery = http.requests.filter { it.url.contains("/pass/serviceLogin?sid=") }
        assertTrue("必须走一级 serviceLogin 补救：" + http.requests.map { it.url }.joinToString(" | "), recovery.isNotEmpty())

        val line = AppLog.snapshot().firstOrNull { it.message.contains("ssecurity 来源=serviceLogin") }
        assertNotNull("补救成功时来源必须写出来：" + AppLog.dump(), line)
        assertEquals(LogLevel.Info, line!!.level)
    }

    // ———— 3. 三级补救全失败：日志写「全部失败」，且不再声称登录态可用 ————

    @Test
    fun allRecoveryFailed_logsAllFailedAndDoesNotClaimLoginStateUsable() {
        scriptTwoFactor(secondAuth2 = AUTH2_SECOND_WITHOUT_SSECURITY, serviceLogin = SERVICE_LOGIN_WITHOUT_SSECURITY)

        client.login("u@example.com", "p", global = false)
        val outcome = client.submitTicket("u@example.com", "p", false, flag = 4, ticket = "123456")

        assertFalse(
            "拿不到 ssecurity 就不能返回 Success（否则又会出现「登录成功、查询永远解不开」）：" +
                outcome.result.javaClass.simpleName + " · " + outcome.diag.report,
            outcome.result is RomLoginResult.Success,
        )
        val failure = AppLog.snapshot().firstOrNull { it.level == LogLevel.Error && it.message.contains("全部失败") }
        assertNotNull("全失败必须在应用内日志里留一行 Error：" + AppLog.dump(), failure)
        assertTrue("这一行要写清后果：" + failure!!.message, failure.message.contains("ssecurity 来源=无"))
    }

    // ———— 4. 验证码错：不许重跑 auth2（否则用户输对也进不去） ————

    @Test
    fun verificationCodeRejected_doesNotRerunAuth2() {
        http.on({ it.url.contains("/pass/serviceLoginAuth2") && it.cookie == null }, hop(body = AUTH2_TWO_FACTOR))
        http.on("identity/authStart") { hop(cookies = listOf("identity_session" to "IDS-1")) }
        http.on("identity/list") { hop(body = IDENTITY_LIST) }
        http.on("verifyPhone") { hop(body = VERIFY_CODE_REJECTED) }

        client.login("u@example.com", "p", global = false)
        val outcome = client.submitTicket("u@example.com", "p", false, flag = 4, ticket = "000000")

        assertTrue("70014 必须分类成验证码错误", outcome.result is RomLoginResult.VerificationCodeError)
        assertEquals("验证码错就不该重跑 auth2", 1, http.posts("/pass/serviceLoginAuth2").size)
    }

    // ———— 5. 取值链与日志口径（纯函数） ————

    @Test
    fun ssecurityPick_prefersResponseThenCacheThenRecovery() {
        val fromSecond = RomSsecurity.pick("A", "B", RomSsecuritySource.Auth2Second) {
            RomSsecurityPick("C", RomSsecuritySource.ServiceLogin)
        }
        assertEquals("A", fromSecond.value)
        assertEquals(RomSsecuritySource.Auth2Second, fromSecond.source)

        val fromCache = RomSsecurity.pick("", "B", RomSsecuritySource.Auth2Second) {
            RomSsecurityPick("C", RomSsecuritySource.ServiceLogin)
        }
        assertEquals("B", fromCache.value)
        assertEquals(RomSsecuritySource.Cached, fromCache.source)

        val fromRecovery = RomSsecurity.pick("  ", "", RomSsecuritySource.Auth2Second) {
            RomSsecurityPick("C", RomSsecuritySource.ServiceLogin)
        }
        assertEquals("C", fromRecovery.value)
        assertEquals(RomSsecuritySource.ServiceLogin, fromRecovery.source)

        val nothing = RomSsecurity.pick("", "", RomSsecuritySource.Auth2Second) {
            RomSsecurityPick("", RomSsecuritySource.ServiceLogin)
        }
        assertEquals(0, nothing.length)
        assertEquals(RomSsecuritySource.None, nothing.source)
    }

    @Test
    fun logPick_writesSourceAndLengthOrAllFailed() {
        val value = "SSEC-VALUE-1234"
        RomSsecurity.logPick("登录成功", RomSsecurityPick(value, RomSsecuritySource.Auth2Second))
        val ok = AppLog.snapshot().single()
        assertEquals(LogLevel.Info, ok.level)
        assertTrue(
            "一行就能定位来源（含长度）：" + ok.message,
            ok.message.contains("ssecurity 来源=auth2#2 长度=" + value.length),
        )
        assertFalse("值不能进日志", ok.message.contains(value))

        AppLog.clear()
        RomSsecurity.logPick("登录成功", RomSsecurityPick("", RomSsecuritySource.None))
        val failed = AppLog.snapshot().single()
        assertEquals("全失败必须是 Error", LogLevel.Error, failed.level)
        assertTrue("要能一眼搜到「全部失败」：" + failed.message, failed.message.contains("全部失败"))
    }

    // ———— 6. 查询侧：缺 ssecurity 的会话不再声称登录态可用 ————

    @Test
    fun loginStateWithoutSsecurity_fallsBackToAnonymousQuery() {
        val noKey = RomLoginData(
            accountType = "CN",
            authResult = "1",
            ssecurity = "",
            serviceToken = "tok",
            userId = "1001",
            cUserId = "c-1",
            passToken = "pt",
        )
        assertFalse("缺 ssecurity 就不能按登录态发（s=2 注定解不开）", useLoginQuery(noKey))
        assertFalse("全空白同样算缺", useLoginQuery(noKey.copy(ssecurity = "   ")))
        assertTrue("补齐 ssecurity 后才按登录态发", useLoginQuery(noKey.copy(ssecurity = "SSEC")))
        assertFalse("没有 serviceToken 也不按登录态发", useLoginQuery(noKey.copy(serviceToken = "")))
        assertFalse("已过期（authResult=3）不按登录态发", useLoginQuery(noKey.copy(authResult = "3", ssecurity = "SSEC")))
        assertFalse("未登录", useLoginQuery(null))
    }

    // ———— 假 HTTP 的脚本 ————

    private fun scriptHappyTwoFactor() = scriptTwoFactor(
        secondAuth2 = AUTH2_SECOND_WITH_SSECURITY,
        serviceLogin = SERVICE_LOGIN_WITH_SSECURITY,
    )

    private fun scriptTwoFactor(secondAuth2: String, serviceLogin: String) {
        // auth2#1：无 cookie，服务端要求两步验证
        http.on({ it.url.contains("/pass/serviceLoginAuth2") && it.cookie == null }, hop(body = AUTH2_TWO_FACTOR))
        // authStart：用 Set-Cookie 种下 identity_session
        http.on("identity/authStart") { hop(cookies = listOf("identity_session" to "IDS-1")) }
        http.on("identity/list") { hop(body = IDENTITY_LIST) }
        // verifyPhone：验证通过，回 location
        http.on("verifyPhone") { hop(body = VERIFY_OK) }
        // GET(verify 的 location)：302 上再种一个 cookie（逐跳吸收的实现验证）
        http.on("identityToken=TOK") {
            hop(
                status = 302,
                location = "https://account.xiaomi.com/fe/service/verify-finish",
                cookies = listOf("pass_ptd" to "PT-FROM-VERIFY"),
            )
        }
        http.on("fe/service/verify-finish") { hop(body = "<html>ok</html>", contentType = "text/html; charset=UTF-8") }
        // auth2#2：带 jar 重跑
        http.on({ it.url.contains("/pass/serviceLoginAuth2") && it.cookie != null }, hop(body = secondAuth2))
        // auth2#2 的 location → 302 下发 serviceToken
        http.on("callback=cb") {
            hop(
                status = 302,
                location = "https://account.xiaomi.com/fe/service/callback",
                cookies = listOf("serviceToken" to "ST-1"),
            )
        }
        http.on("fe/service/callback") { hop(body = "cb", contentType = "text/plain; charset=UTF-8") }
        // 三级补救：/pass/serviceLogin?sid=...
        http.on("/pass/serviceLogin?sid=") { hop(body = serviceLogin) }
    }

    private class FakeTransport : RomLoginTransport {

        val requests = ArrayList<RomLoginRequest>()

        private val routes = ArrayList<Pair<(RomLoginRequest) -> Boolean, RomHttpHop>>()

        fun on(urlPart: String, reply: () -> RomHttpHop) = on({ it.url.contains(urlPart) }, reply)

        fun on(match: (RomLoginRequest) -> Boolean, reply: RomHttpHop) {
            routes.add(match to reply)
        }

        fun on(match: (RomLoginRequest) -> Boolean, reply: () -> RomHttpHop) = on(match, reply())

        override fun execute(request: RomLoginRequest): RomHttpHop {
            requests.add(request)
            val reply = routes.firstOrNull { it.first(request) }?.second
                ?: error("未预期的请求：" + request.method + " " + request.url)
            return reply.copy(url = request.url)
        }

        fun posts(urlPart: String): List<RomLoginRequest> =
            requests.filter { it.method == "POST" && it.url.contains(urlPart) }
    }

    private companion object {

        fun hop(
            status: Int = 200,
            body: String = "",
            location: String = "",
            cookies: List<Pair<String, String>> = emptyList(),
            contentType: String = "application/json; charset=UTF-8",
        ): RomHttpHop = RomHttpHop(
            url = "",
            status = status,
            contentType = contentType,
            contentEncoding = "",
            bodyBytes = body.toByteArray(Charsets.UTF_8).size,
            text = body,
            charset = "UTF-8",
            note = "",
            location = location,
            setCookies = cookies,
        )

        const val AUTH2_TWO_FACTOR = """&&&START&&&{"code":0,"notificationUrl":"https://account.xiaomi.com/fe/service/identity/authStart?context=CTX-1&sid=miuiromota"}"""

        const val IDENTITY_LIST = """&&&START&&&{"twoFactorAuth":false,"options":[4,8]}"""

        const val VERIFY_OK = """&&&START&&&{"code":0,"location":"https://account.xiaomi.com/pass/serviceLoginAuth2/end?identityToken=TOK&_sign=SIG"}"""

        const val VERIFY_CODE_REJECTED = """&&&START&&&{"code":70014,"desc":"验证码错误"}"""

        /** auth2#2 正常：result=ok + ssecurity（官方口径下**唯一**的合法来源）。 */
        const val AUTH2_SECOND_WITH_SSECURITY = """&&&START&&&{"code":0,"result":"ok","ssecurity":"SSEC-AUTH2-SECOND","passToken":"PT-2","userId":"1001","cUserId":"c-1","nonce":"0","location":"https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota&_sign=SIG"}"""

        /** auth2#2 仍不返 ssecurity：只能落三级补救。 */
        const val AUTH2_SECOND_WITHOUT_SSECURITY = """&&&START&&&{"code":0,"result":"ok","passToken":"PT-2","userId":"1001","cUserId":"c-1","nonce":"0","location":"https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota&_sign=SIG"}"""

        const val SERVICE_LOGIN_WITH_SSECURITY = """&&&START&&&{"code":0,"ssecurity":"SSEC-FROM-SERVICE-LOGIN","location":"https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota"}"""

        const val SERVICE_LOGIN_WITHOUT_SSECURITY = """&&&START&&&{"code":0}"""
    }
}
