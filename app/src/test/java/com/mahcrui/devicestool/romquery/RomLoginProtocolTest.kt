package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小米 passport **两步登录协议**的纯 JVM 回归测试（不联网、不碰 android.util.Base64）。
 *
 * 钉住四件从 rna.bin 逆向出来的事实（证据见 out/scan_login_out.txt 的字符串窗口）：
 *
 *  1. 第一步 POST /pass/serviceLoginAuth2 的表单就是 sid / hash / user / _json / _locale 五个字段，
 *     没有任何 _sign / qs / callback / _userIdNeedEncrypt（RomPassport.auth2Form 已钉住字段与顺序，
 *     这里补一条「整串 body 逐字节相等」的断言）；
 *  2. 第二步 clientSign = Base64(SHA-1("nonce=<nonce>&<ssecurity>"))，
 *     参考值由 Python 独立算出（hashlib.sha1 + base64.b64encode），不是自己证自己；
 *  3. 第二步的 URL 必须以 &_userIdNeedEncrypt=true 结尾（rna 的
 *     "{}{}{}&_userIdNeedEncrypt=true".format(location, "&clientSign=", quote(sign))）；
 *  4. 服务端错误文案有两套字段：desc/tips 与 description/message，
 *     两套都必须原样透传，不能被折叠成一句「密码不正确」。
 */
class RomLoginProtocolTest {

    // ———— 1. 第一步：表单与线格式 ————
    
    @Test
    fun auth2Body_isExactWireFormForCn() {
        val body = RomPassport.encodeForm(
            RomPassport.auth2Form("13800138000", "123456", global = false),
        )
        assertEquals(
            "sid=miuiromota&hash=E10ADC3949BA59ABBE56E057F20F883E" +
                "&user=13800138000&_json=true&_locale=zh_CN",
            body,
        )
        // 第一步不带 captCode（除非服务端已要求），也不带 _sign / qs / callback
        assertFalse(body.contains("captCode"))
        assertFalse(body.contains("_sign"))
        assertFalse(body.contains("qs="))
        assertFalse(body.contains("callback"))
        assertFalse(body.contains("_userIdNeedEncrypt"))
    }

    @Test
    fun auth2Body_globalUsesIntlSidAndEncodesEmail() {
        val body = RomPassport.encodeForm(
            RomPassport.auth2Form("someone@example.com", "p@ss", global = true),
        )
        assertEquals(
            "sid=miuiota_intl&hash=" + RomPassport.md5HexUpper("p@ss") +
                "&user=someone%40example.com&_json=true&_locale=en_US",
            body,
        )
    }

    @Test
    fun auth2Form_passwordIsHashedNotSentInClear() {
        val body = RomPassport.encodeForm(
            RomPassport.auth2Form("u", "PlainSecret123", global = false),
        )
        // 明文密码绝不能出现在请求体里；出现的只能是它的大写 MD5
        assertFalse(body.contains("PlainSecret123"))
        assertTrue(body.contains(RomPassport.md5HexUpper("PlainSecret123")))
        // 且只编码一次：hash 是纯十六进制，不该再出现 % 转义
        assertFalse(body.contains("%25"))
    }

    // ———— 2. Base64（自实现，供 clientSign 使用） ————

    @Test
    fun base64_matchesRfc4648Vectors() {
        fun of(text: String) = RomPassport.base64(text.toByteArray(Charsets.US_ASCII))
        assertEquals("", of(""))
        assertEquals("Zg==", of("f"))
        assertEquals("Zm8=", of("fo"))
        assertEquals("Zm9v", of("foo"))
        assertEquals("Zm9vYg==", of("foob"))
        assertEquals("Zm9vYmE=", of("fooba"))
        assertEquals("Zm9vYmFy", of("foobar"))
        // 高位字节必须按无符号处理，否则会拼出 "%2F" 以外的垃圾
        assertEquals("/w==", RomPassport.base64(byteArrayOf(0xFF.toByte())))
        assertEquals("AA==", RomPassport.base64(byteArrayOf(0x00)))
        assertEquals("w6k=", RomPassport.base64("é".toByteArray(Charsets.UTF_8)))
    }

    // ———— 3. clientSign：SHA-1 后 Base64 ————

    @Test
    fun clientSign_matchesIndependentRnaVectors() {
        // Python: base64.b64encode(hashlib.sha1(b"nonce=0&abc").digest())
        assertEquals("w+u/by7gPJRQvB0mErt2W3Izl6s=", RomPassport.clientSign("0", "abc"))
        // Python: base64.b64encode(hashlib.sha1(b"nonce=abc123&SECRET/ss+ec==").digest())
        assertEquals(
            "5haONs/I8d+7thbl0z1DAX8CzCs=",
            RomPassport.clientSign("abc123", "SECRET/ss+ec=="),
        )
    }

    @Test
    fun clientSign_isNotHmacAndNotMd5AndHasNoPaddingLoss() {
        val sign = RomPassport.clientSign("1700000000", "9K3jBnU0AAAA")
        // SHA-1 = 20 字节 → 标准 Base64 恰好 28 个字符、以 = 结尾
        assertEquals(28, sign.length)
        assertTrue(sign.endsWith("="))
        assertTrue(sign.matches(Regex("[A-Za-z0-9+/]{27}=")))
        // 与 MD5 版本（32 位 hex）不可能相等——防止有人把算法换成 MD5
        assertEquals(32, RomPassport.md5HexUpper("nonce=1700000000&9K3jBnU0AAAA").length)
        assertFalse(sign == RomPassport.md5HexUpper("nonce=1700000000&9K3jBnU0AAAA"))
    }

    // ———— 4. 第二步的 URL ————

    @Test
    fun signedLocation_pinsClientSignAndUserNeedEncrypt() {
        val location = "https://account.xiaomi.com/pass/serviceLogin?callback=cb&sid=miuiromota"
        val url = RomPassport.signedLocation(location, "0", "abc")
        assertEquals(
            location +
                "&clientSign=w%2Bu%2Fby7gPJRQvB0mErt2W3Izl6s%3D" +
                "&_userIdNeedEncrypt=true",
            url,
        )
        // clientSign 的值必须经过百分号编码（原值里的 + / = 不能裸着进 query）
        assertTrue(url.contains("clientSign=w%2Bu%2F"))
        assertFalse(url.contains("clientSign=w+u/"))
    }

    @Test
    fun signedLocation_keepsUserIdNeedEncryptEvenWithoutSignature() {
        val location = "https://account.xiaomi.com/pass/serviceLogin?sid=miuiromota"
        assertEquals(
            location + "&_userIdNeedEncrypt=true",
            RomPassport.signedLocation(location, "", ""),
        )
        // 只有 nonce 没有 ssecurity（或反之）时同样不发半截签名
        assertEquals(
            location + "&_userIdNeedEncrypt=true",
            RomPassport.signedLocation(location, "1700000000", ""),
        )
    }

    // ———— 5. 响应分类：两套错误字段都要透传 ————

    @Test
    fun parseAuth2_readsDescriptionAndMessagePair() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{" +
                "\"code\":70016," +
                "\"description\":\"用户名或密码不正确\"," +
                "\"message\":\"请检查您的用户名或密码是否正确\"," +
                "\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.WrongPassword, verdict.kind)
        assertEquals("用户名或密码不正确", verdict.description)
        assertEquals("请检查您的用户名或密码是否正确", verdict.message)
        // desc/tips 缺位时，description/message 必须顶上，且原样不改写
        assertEquals(
            "用户名或密码不正确 (请检查您的用户名或密码是否正确)",
            verdict.serverMessage,
        )
    }

    @Test
    fun parseAuth2_descriptionAloneIsKeptVerbatim() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":87008,\"description\":\"该账号暂不支持此服务\"}",
        )
        assertEquals("该账号暂不支持此服务", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_captchaInDescriptionIsNotPasswordError() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"description\":\"请先完成图形验证码\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.CaptchaRequired, verdict.kind)
    }

    @Test
    fun parseAuth2_descStillWinsOverDescription() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70016,\"desc\":\"desc 优先\",\"description\":\"description 兜底\"}",
        )
        assertEquals("desc 优先", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_prefixAndWhitespaceAreTolerated() {
        val verdict = RomPassport.parseAuth2(
            "\n  &&&START&&&{\"code\":0,\"result\":\"ok\",\"ssecurity\":\"s\"," +
                "\"location\":\"https://account.xiaomi.com/x\",\"nonce\":1}",
        )
        assertEquals(RomAuth2Kind.Success, verdict.kind)
    }
}
