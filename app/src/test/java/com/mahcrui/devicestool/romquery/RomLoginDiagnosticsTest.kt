package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

/**
 * 「登录失败但没有任何原因」这条链路的纯 JVM 回归测试（**不联网、不碰 android.jar**）。
 *
 * 真机上看到的兜底文案是 `ServerRejected(null, "")` → 「服务端拒绝了这次登录，但没有返回原因」。
 * 要走到那一句，必须 `serverMessage` 是空串，而它只有在**正文彻底读不出来**时才会空：
 *
 *  1. 正文一律按 UTF-8 解 → passport 的 GBK 网关页变乱码 → JSON 解析失败、desc/tips 全空；
 *  2. gzip / deflate 解压失败被 `runCatching{}.getOrDefault(raw)` 静默吞掉；
 *  3. 非 2xx / 重定向的正文被丢掉 → 分类器拿到空串；
 *  4. `&&&START&&&` 前后有 BOM / 空白 / `&&&END&&&` 时剥不干净 → 不是 JSON；
 *  5. 一个字段都拿不到时消息直接拼成空串（没有 HTTP 状态兜底）。
 *
 * 这一组用例把每一条都钉住：解码、回退、空响应文案、片段截断、诊断串脱敏。
 */
class RomLoginDiagnosticsTest {

    // ———— 1. 字符集：GBK / GB18030 / 缺省 UTF-8 ————

    @Test
    fun gbkBodyIsDecodedByDeclaredCharset() {
        // 服务端（网关风控页）真实可能返回的字节：GBK 编码的中文 HTML
        val html = "<html><body>系统繁忙，请稍后重试</body></html>"
        val bytes = html.toByteArray(charset("GBK"))

        // 旧路径（一律 UTF-8）会把它解成乱码——这就是「服务端说了话、我们一句没拿到」的起点
        val asUtf8 = String(bytes, Charsets.UTF_8)
        assertNotEquals("GBK 字节按 UTF-8 解一定不是原文", html, asUtf8)
        assertTrue("UTF-8 硬解应当出现替换字符（说明数据已经不可用）", asUtf8.contains('\uFFFD'))

        // 新路径：从 Content-Type 取 charset
        val decoded = RomPassport.decodeBody(bytes, "text/html; charset=GBK", null)
        assertEquals(html, decoded.text)
        assertEquals("GBK", decoded.charset)
        assertTrue("解码备注应当写明用的是 GBK：${decoded.note}", decoded.note.contains("GBK"))
    }

    @Test
    fun gbkHtmlErrorPageStillProducesRealReason() {
        val html = "<html><body>系统繁忙，请稍后重试</body></html>"
        val bytes = html.toByteArray(charset("GBK"))
        val decoded = RomPassport.decodeBody(bytes, "text/html;charset=GBK", null)

        val verdict = RomPassport.parseAuth2(decoded.text, meta(200, "text/html;charset=GBK", bytes.size))
        // 不是 JSON 的网关页 → 归类为「其它服务端拒绝」，但原话必须是人话（旧实现这里是乱码）
        assertEquals(RomAuth2Kind.ServerError, verdict.kind)
        // 原文没有空白字符：collapse 之后应当逐字符等于原文（不是乱码）
        assertEquals("<html><body>系统繁忙，请稍后重试</body></html>", verdict.serverMessage)
        assertTrue("原文片段要保留：${verdict.rawSnippet}", verdict.rawSnippet.contains("系统繁忙"))
        assertFalse("不能是乱码：${verdict.serverMessage}", verdict.serverMessage.contains('\uFFFD'))
    }

    @Test
    fun missingCharsetDefaultsToUtf8() {
        val text = "{\"code\":70016,\"desc\":\"用户名或密码不正确\"}"
        val decoded = RomPassport.decodeBody(text.toByteArray(Charsets.UTF_8), "application/json", null)
        assertEquals(text, decoded.text)
        assertEquals("UTF-8", decoded.charset)
        assertTrue("备注应当说明按缺省 UTF-8 解码：${decoded.note}", decoded.note.contains("UTF-8"))
    }

    @Test
    fun missingCharsetFallsBackToGb18030Once() {
        // 没有 charset、又不是合法 UTF-8：必须退回 GB18030 再试一次，而不是交一串乱码
        val html = "<html><body>验证码已发送，请查收</body></html>"
        val bytes = html.toByteArray(charset("GBK"))
        val decoded = RomPassport.decodeBody(bytes, "text/html", null)
        assertEquals(html, decoded.text)
        assertEquals("GB18030", decoded.charset)
        assertTrue("备注应当写明回退原因：${decoded.note}", decoded.note.contains("GB18030"))
    }

    @Test
    fun charsetParserAcceptsCommonHeaderShapes() {
        assertEquals("GBK", RomPassport.charsetOf("text/html; charset=GBK"))
        assertEquals("GBK", RomPassport.charsetOf("text/html;charset=\"GBK\""))
        assertEquals("gb18030", RomPassport.charsetOf("text/plain; charset= gb18030 ; x=1"))
        assertEquals("UTF-8", RomPassport.charsetOf("application/json; charset=UTF-8"))
        assertEquals(null, RomPassport.charsetOf("application/json"))
        assertEquals(null, RomPassport.charsetOf(null))
    }

    // ———— 2. gzip / deflate：解压失败要留原因，不能吞 ————

    @Test
    fun gzipBodyIsInflated() {
        val json = "&&&START&&&{\"code\":70016,\"desc\":\"账号或密码错误\"}"
        val bytes = gzip(json.toByteArray(Charsets.UTF_8))
        val decoded = RomPassport.decodeBody(bytes, "application/json; charset=UTF-8", "gzip")
        assertEquals(json, decoded.text)
        assertTrue("备注要记下解压：${decoded.note}", decoded.note.contains("gzip"))
    }

    @Test
    fun deflateBodyIsInflated() {
        val json = "&&&START&&&{\"result\":\"ok\",\"code\":0}"
        val bytes = deflate(json.toByteArray(Charsets.UTF_8))
        val decoded = RomPassport.decodeBody(bytes, "application/json", "deflate")
        assertEquals(json, decoded.text)
    }

    @Test
    fun brokenGzipIsReportedInsteadOfSilentlySwallowed() {
        // 声称 gzip、实际是明文：解压一定失败，但原因必须出现在备注里
        val text = "<html><body>502 Bad Gateway</body></html>"
        val decoded = RomPassport.decodeBody(text.toByteArray(Charsets.UTF_8), "text/html", "gzip")
        assertTrue("必须记录「解压失败」：${decoded.note}", decoded.note.contains("解压失败"))
        // 正文仍然按明文解出来（旧实现会把压缩标志忽略掉，这里至少不漏）
        assertTrue(decoded.text.contains("502"))
    }

    // ———— 3. 空响应：必须明确写出 HTTP 状态 ————

    @Test
    fun emptyBodyYieldsExplicitHttpStatusMessage() {
        val meta = meta(200, "text/html; charset=GBK", 0)
        val verdict = RomPassport.parseAuth2("", meta)
        assertEquals(RomAuth2Kind.ServerError, verdict.kind)
        // 关键：不再返回空串，而是「HTTP 200 · Content-Type · empty body」
        assertTrue("空 body 必须给出带状态码的原因：${verdict.serverMessage}", verdict.serverMessage.startsWith("HTTP 200"))
        assertTrue(verdict.serverMessage.contains("text/html; charset=GBK"))
        assertTrue("必须说明正文为空：${verdict.serverMessage}", verdict.serverMessage.contains("empty body"))
    }

    @Test
    fun blankBodyIsReportedAsBlankWithByteCount() {
        val meta = meta(200, "text/html", 5, blank = true)
        val verdict = RomPassport.parseAuth2("   \n ", meta)
        assertTrue("只有空白也要说清楚：${verdict.serverMessage}", verdict.serverMessage.contains("blank body (5 B)"))
    }

    @Test
    fun non2xxEmptyBodyKeepsStatusInMessage() {
        // 网关 502 且没有正文：旧实现只会得到 ServerRejected(null, "")，现在必须带状态码
        val verdict = RomPassport.parseAuth2("", meta(502, "text/html", 0))
        assertTrue(verdict.serverMessage.contains("HTTP 502"))
    }

    @Test
    fun non2xxBodyIsClassifiedNotDropped() {
        val html = "<html><body>请求被拒绝</body></html>"
        val bytes = html.toByteArray(charset("GBK"))
        val decoded = RomPassport.decodeBody(bytes, "text/html; charset=GBK", null)
        val meta = meta(403, "text/html; charset=GBK", bytes.size)
        val verdict = RomPassport.parseAuth2(decoded.text, meta)
        assertTrue("正文被交给了分类器：${verdict.serverMessage}", verdict.serverMessage.contains("请求被拒绝"))
        // Server said 那一行固定以 HTTP 现场开头
        assertTrue(verdict.serverSaid.startsWith("HTTP 403 · text/html; charset=GBK · "))
        assertTrue(verdict.serverSaid.contains("请求被拒绝"))
    }

    // ———— 4. 前缀 / 后缀：BOM、空白、&&&END&&& ————

    @Test
    fun stripPrefixToleratesBomWhitespaceAndEndMarker() {
        val body = "\uFEFF  \n&&&START&&&  {\"code\":0,\"result\":\"ok\",\"ssecurity\":\"s\",\"nonce\":1}&&&END&&&  \n"
        val raw = RomPassport.stripPrefix(body)
        assertTrue("前缀与后缀都要剥掉：${raw.take(40)}", raw.startsWith("{"))
        assertTrue("后缀 &&&END&&& 也要剥掉：${raw.takeLast(20)}", raw.endsWith("}"))
        assertEquals(RomAuth2Kind.Success, RomPassport.parseAuth2(body).kind)
    }

    @Test
    fun prefixOnlyBodyIsReportedAsMissingPayload() {
        val meta = meta(200, "text/html", 11)
        val verdict = RomPassport.parseAuth2("&&&START&&&", meta)
        assertTrue("只有前缀没有 JSON 也要说清楚：${verdict.serverMessage}", verdict.serverMessage.contains("&&&START&&&"))
    }

    // ———— 5. 消息拼装：优先级 + 原文片段 + 截断 ————

    @Test
    fun messageOrderPrefersDescThenTipsThenDescriptionThenMessageThenCode() {
        val meta = meta(200, "application/json", 10)
        assertEquals("d", RomPassport.parseAuth2("&&&START&&&{\"desc\":\"d\"}", meta).serverMessage)
        assertEquals("t", RomPassport.parseAuth2("&&&START&&&{\"tips\":\"t\"}", meta).serverMessage)
        assertEquals("dd (m)", RomPassport.parseAuth2("&&&START&&&{\"description\":\"dd\",\"message\":\"m\"}", meta).serverMessage)
        assertEquals("code=70016", RomPassport.parseAuth2("&&&START&&&{\"code\":70016}", meta).serverMessage)
        // 有 desc 时 HTTP 现场不抢主文案
        val withDesc = RomPassport.parseAuth2("&&&START&&&{\"desc\":\"服务端原话\"}", meta)
        assertEquals("服务端原话", withDesc.serverMessage)
    }

    @Test
    fun htmlSnippetIsCollapsedToSingleLineAndTruncated() {
        val filler = "x".repeat(400)
        val html = "<html>\n<head>\n  <title>网关</title>\n</head>\n<body>\n $filler \n</body></html>"
        val meta = meta(200, "text/html", html.length)
        val verdict = RomPassport.parseAuth2(html, meta)
        val snippet = verdict.rawSnippet
        assertEquals("原文片段必须截到 220 字符：${snippet.length}", 220, snippet.length)
        assertFalse("片段里不能留换行", snippet.contains('\n'))
        assertTrue("片段应当保留开头的 <html>", snippet.startsWith("<html>"))
        // serverSaid 里也是同一份片段（不会突然把整段 HTML 塞进一行）
        assertTrue(verdict.serverSaid.length <= 220 + 64)
    }

    @Test
    fun serverSaidStartsWithHttpStatusForEveryKind() {
        val meta = meta(200, "text/html; charset=GBK", 40)
        val wrong = RomPassport.parseAuth2("&&&START&&&{\"code\":70016,\"desc\":\"用户名或密码不正确\"}", meta)
        assertEquals(RomAuth2Kind.WrongPassword, wrong.kind)
        assertTrue(wrong.serverSaid.startsWith("HTTP 200 · text/html; charset=GBK · "))
        assertTrue(wrong.serverSaid.contains("用户名或密码不正确"))
    }

    // ———— 6. 诊断报告：脱敏 ————

    @Test
    fun diagReportIsRedactedAndCarriesTheFacts() {
        val account = "13800138000"
        val password = "Hunter2-Secret"
        val hash = RomPassport.md5HexUpper(password)
        val body = "<html><body>系统繁忙，请稍后重试</body></html>"
        val meta = RomPassport.RomHttpMeta(
            url = "https://account.xiaomi.com/pass/serviceLoginAuth2",
            status = 200,
            contentType = "text/html; charset=GBK",
            contentEncoding = "identity",
            bodyBytes = body.length,
            bodyLooksEmpty = false,
            redirects = 2,
            decodeNote = "charset=GBK 解码成功",
            requestFields = RomPassport.auth2Form(account, password, global = false).map { it.first },
        )
        val report = RomPassport.buildDiagReport(
            url = "https://account.xiaomi.com/pass/serviceLoginAuth2",
            requestFields = RomPassport.auth2Form(account, password, global = false).map { it.first },
            account = account,
            meta = meta,
            rawBody = body,
        )

        // 该有的现场
        assertTrue(report.contains("url: https://account.xiaomi.com/pass/serviceLoginAuth2"))
        assertTrue(report.contains("status: 200"))
        assertTrue(report.contains("content-type: text/html; charset=GBK"))
        assertTrue(report.contains("body-bytes: "))
        assertTrue(report.contains("body[0..1024]:"))
        assertTrue("报告要带上服务端的原话片段", report.contains("系统繁忙"))

        // 该被脱敏的：密码 / hash / cookie / token / 完整账号
        assertFalse("报告里不能出现明文密码", report.contains(password))
        assertFalse("报告里不能出现 hash 值", report.contains(hash))
        assertFalse("报告里不能出现 hash 字段名", report.contains("hash"))
        assertFalse("报告里不能出现 password 字样", report.contains("password", ignoreCase = true))
        // cookie 只列**名**：值（name=value 形态）一个都不能出现
        assertFalse("报告里不能出现 cookie 的值", report.contains("identity_session="))
        assertFalse("报告里不能出现 cookie 的值", report.contains("serviceToken="))
        assertFalse("报告里不能出现 token", report.contains("token", ignoreCase = true))
        assertFalse("报告里不能出现完整账号", report.contains(account))
        // 账号只留后 4 位
        assertTrue("账号应当掩码到后 4 位：$report", report.contains("****8000"))
        // 请求字段名还在（但只有名字，没有值）
        assertTrue(report.contains("sid"))
        assertTrue(report.contains("_locale"))
    }

    @Test
    fun maskAccountKeepsOnlyLastFourDigits() {
        assertEquals("****8000", RomPassport.maskAccount("13800138000"))
        assertEquals("****", RomPassport.maskAccount("abc"))
        assertEquals("****", RomPassport.maskAccount(""))
        assertEquals("****.com", RomPassport.maskAccount("someone@example.com"))
    }

    @Test
    fun diagReportWorksWithoutMetaAndNeverLeaksTransportSecrets() {
        val report = RomPassport.buildDiagReport(
            url = "https://account.xiaomi.com/pass/serviceLoginAuth2",
            requestFields = listOf("sid", "hash", "user", "_json", "_locale"),
            account = "13800138000",
            meta = null,
            rawBody = "",
            extra = "transport: SocketTimeoutException: timeout",
        )
        assertTrue(report.contains("transport: SocketTimeoutException"))
        assertTrue(report.contains("status: 0"))
        assertFalse(report.contains("hash"))
    }

    // ———— 7. 两步验证：authStart 没下发 identity_session 时的兜底 ————

    @Test
    fun extractIdentitySessionFindsEveryEmbeddedShape() {
        // 表单隐藏字段
        assertEquals(
            "AbCdEf1234567890xyz",
            RomPassport.extractIdentitySession(
                "<input type=\"hidden\" name=\"identity_session\" value=\"AbCdEf1234567890xyz\">",
            ),
        )
        // query / JS 字符串
        assertEquals("Zx9_session_Value", RomPassport.extractIdentitySession("var s = \"identity_session=Zx9_session_Value\";"))
        // JSON
        assertEquals("Cam3lCase_Value1", RomPassport.extractIdentitySession("\"identity_session\":\"Cam3lCase_Value1\""))
        // 驼峰 JS 变量
        assertEquals("Camel_Value_123", RomPassport.extractIdentitySession("identitySession = 'Camel_Value_123'"))
        // 没有就是没有，不能瞎猜
        assertEquals(null, RomPassport.extractIdentitySession("<html><body>请登录</body></html>"))
        assertEquals(null, RomPassport.extractIdentitySession(""))
    }

    @Test
    fun describePageClassifiesWhatTheServerReturned() {
        assertTrue(RomPassport.describePage("").startsWith("empty page"))
        assertTrue(RomPassport.describePage("{\"code\":0,\"result\":\"ok\"}").startsWith("json"))
        assertTrue(
            RomPassport.describePage(
                "<html><title>两步验证</title><form action=\"/identity/auth/verifyPhone\"></form></html>",
            ).startsWith("2FA page"),
        )
        assertTrue(
            RomPassport.describePage(
                "<html><title>登录小米账号</title><form action=\"/pass/serviceLogin\"></form></html>",
            ).startsWith("login page"),
        )
        assertTrue(
            RomPassport.describePage("<html><body>请输入图形验证码</body></html>").startsWith("challenge page"),
        )
        // 片段里的长 token 必须打码
        val long = "A".repeat(80)
        val described = RomPassport.describePage("<html><body>identity_session=$long</body></html>")
        assertFalse(described.contains(long))
        assertTrue(described.contains("<redacted>"))
    }

    @Test
    fun redactLongTokensMasksOnlyLongRuns() {
        val long = "Yw9".repeat(20)
        assertEquals(
            "context=<redacted>&_locale=zh_CN",
            RomPassport.redactLongTokens("context=$long&_locale=zh_CN"),
        )
        // 短词、中文、JSON 键、HTML 标签都不动
        val short = "{\"code\":70016,\"desc\":\"用户名或密码不正确\"}"
        assertEquals(short, RomPassport.redactLongTokens(short))
        assertEquals("", RomPassport.redactLongTokens(""))
    }

    @Test
    fun diagReportListsCookieNamesButNeverValues() {
        val report = RomPassport.buildDiagReport(
            url = "https://account.xiaomi.com/fe/service/identity/authStart",
            requestFields = emptyList(),
            account = "",
            meta = RomPassport.RomHttpMeta(status = 200, contentType = "text/html", bodyBytes = 2048),
            rawBody = "<html></html>",
            cookieNames = listOf("identity_session", "serviceToken"),
        )
        // 名字必须列出来：真机排障第一个要看的就是「服务端到底下发了哪些 cookie」
        assertTrue("必须列出 cookie 名：$report", report.contains("cookie-names: identity_session, serviceToken"))
        // 但绝不能是 name=value
        assertFalse(report.contains("identity_session="))
        assertFalse(report.contains("serviceToken="))
    }

    @Test
    fun diagReportRedactsLongTokensInBodyPreview() {
        val long = "context" + "Q".repeat(60)
        val report = RomPassport.buildDiagReport(
            url = "https://account.xiaomi.com/fe/service/identity/authStart",
            requestFields = emptyList(),
            account = "",
            meta = RomPassport.RomHttpMeta(status = 200, contentType = "text/html", bodyBytes = 900),
            rawBody = "<html><body><a href=\"$long\">下一步</a></body></html>",
        )
        assertFalse("正文预览里不能带出会话 token：$report", report.contains("Q".repeat(30)))
        assertTrue(report.contains("<redacted>"))
        assertTrue("中文照旧保留", report.contains("下一步"))
    }

    // ———— 8. 两步验证通过之后：直接用 verify 响应里的 location 换 token ————

    @Test
    fun verifyResponseCarriesEverythingNeededToFinishLogin() {
        val json = "{\"code\":0," +
            "\"location\":\"https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota\"," +
            "\"nonce\":\"1700000000\",\"ssecurity\":\"9K3jBnU0AAAA\",\"passToken\":\"V1:pt\"," +
            "\"userId\":1234567890,\"cUserId\":\"cuid\"}"
        val verdict = RomPassport.parseAuth2(json, meta(200, "application/json;charset=UTF-8", json.length))
        assertEquals(0, verdict.code)
        assertEquals("https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota", verdict.location)
        assertEquals("1700000000", verdict.nonce)
        assertEquals("9K3jBnU0AAAA", verdict.ssecurity)
        assertEquals("V1:pt", verdict.passToken)
        assertEquals("1234567890", verdict.userId)
        // 换 token 的 URL 必须带 clientSign 与 _userIdNeedEncrypt（与 rna 逐字节一致）
        val url = RomPassport.signedLocation(verdict.location, verdict.nonce, verdict.ssecurity)
        assertTrue(url.contains("&clientSign="))
        assertTrue(url.endsWith("&_userIdNeedEncrypt=true"))
    }

    @Test
    fun verifyResponseWithoutLocationStillHasReadableReason() {
        // verify 只回 {"code":0} 时换不到 token：此时也必须有一句能看懂的话，不能是空串
        val json = "{\"code\":0}"
        val verdict = RomPassport.parseAuth2(json, meta(200, "application/json", json.length))
        assertTrue("缺 location 时也要能说出原因：${verdict.serverMessage}", verdict.serverMessage.isNotBlank())
        assertTrue(verdict.serverSaid.startsWith("HTTP 200 · application/json · "))
    }

    // ———— 9. 最后一跳：token 可能只在正文 / 前端跳转页 / callback 里 ————

    @Test
    fun extractServiceTokenFromBodyShapes() {
        assertEquals(
            "V1:abcdefghijklmnop==",
            RomPassport.extractServiceToken("{\"code\":0,\"serviceToken\":\"V1:abcdefghijklmnop==\"}"),
        )
        assertEquals(
            "AbC1234567890xyzAbC",
            RomPassport.extractServiceToken("https://a/x?serviceToken=AbC1234567890xyzAbC"),
        )
        assertEquals(
            "AbCdEf1234567890123456",
            RomPassport.extractServiceToken("var serviceToken = \"AbCdEf1234567890123456\";"),
        )
        assertEquals(
            "Zz9_token_value_1234",
            RomPassport.extractServiceToken("{\"service_token\":\"Zz9_token_value_1234\"}"),
        )
        assertEquals(null, RomPassport.extractServiceToken("<html><body>没有 token</body></html>"))
        assertEquals(null, RomPassport.extractServiceToken(""))
    }

    @Test
    fun extractRedirectTargetFromHtmlRedirectPages() {
        assertEquals(
            "https://api.account.xiaomi.com/sts?sid=miuiromota&x=1",
            RomPassport.extractRedirectTarget(
                "<meta http-equiv=\"refresh\" content=\"0;url=https://api.account.xiaomi.com/sts?sid=miuiromota&amp;x=1\">",
            ),
        )
        assertEquals(
            "/pass/serviceLogin?callback=cb",
            RomPassport.extractRedirectTarget(
                "<script>window.location.href = \"/pass/serviceLogin?callback=cb\";</script>",
            ),
        )
        assertEquals(
            "https://account.xiaomi.com/x",
            RomPassport.extractRedirectTarget("<script>location.replace('https://account.xiaomi.com/x')</script>"),
        )
        // 普通链接不算跳转：登录页上全是 <a href>，跟错了更糟
        assertEquals(null, RomPassport.extractRedirectTarget("<html><a href=\"https://example.com\">x</a></html>"))
    }

    @Test
    fun decodeQueryParamDecodesCallback() {
        val location = "https://account.xiaomi.com/pass/serviceLoginAuth2/end?userId=1&sid=miuiromota" +
            "&callback=https%3A%2F%2Fapi.account.xiaomi.com%2Fsts%3Fsid%3Dmiuiromota"
        assertEquals(
            "https://api.account.xiaomi.com/sts?sid=miuiromota",
            RomPassport.decodeQueryParam(location, "callback"),
        )
        assertEquals(null, RomPassport.decodeQueryParam(location, "nonce"))
        assertEquals(null, RomPassport.decodeQueryParam("https://a/", "callback"))
    }

    // ———— 工具 ————

    private fun meta(
        status: Int,
        contentType: String,
        bodyBytes: Int,
        blank: Boolean = false,
    ) = RomPassport.RomHttpMeta(
        url = "https://account.xiaomi.com/pass/serviceLoginAuth2",
        status = status,
        contentType = contentType,
        contentEncoding = "identity",
        bodyBytes = bodyBytes,
        bodyLooksEmpty = bodyBytes == 0 || blank,
    )

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }
}
