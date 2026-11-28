package com.machrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * passport `serviceLoginAuth2` 的参数与响应判定回归测试（**纯 JVM，不联网**）。
 *
 * 这一组用例钉住三件在真机上极难复现、又最容易悄悄写错的事：
 *
 *  1. `hash` 到底是哪一种摘要：必须是 **MD5(密码的 UTF-8 字节) 的大写十六进制**，
 *     不是 SHA-1、不是二次 MD5、不是 Base64；含非 ASCII 字符时编码必须写死 UTF-8；
 *  2. 表单字段的**顺序与内容**（sid / hash / user / _json / _locale / captCode），
 *     以及「application/x-www-form-urlencoded + UTF-8」的编码方式；
 *  3. 服务端返回的 `code` / `result` / `desc` / `tips` 如何分类——密码错 / 需要图形验证码 /
 *     账号被锁 / 两步验证 / 其它拒绝，且**服务端原话必须原样保留**，不能被改写成「密码不正确」。
 *
 * 期望值来源：Python `hashlib.md5(p.encode("utf-8")).hexdigest().upper()` 独立算出的参考向量，
 * 与 Android 端 `MessageDigest` 是两套实现（互相对照，不是自己证自己）。
 */
class RomPassportTest {

    // ———— 1. hash：MD5 大写十六进制、UTF-8 ————

    @Test
    fun md5HexUpper_matchesReferenceVectors() {
        // 最常见的弱口令，参考向量 E10ADC39...F20F883E
        assertEquals("E10ADC3949BA59ABBE56E057F20F883E", RomPassport.md5HexUpper("123456"))
        assertEquals("D41D8CD98F00B204E9800998ECF8427E", RomPassport.md5HexUpper(""))
        assertEquals("42F749ADE7F9E195BF475F37A44CAFCB", RomPassport.md5HexUpper("Password123"))
        assertEquals("BBA788449D29DF0D49846669DA4C7BD5", RomPassport.md5HexUpper("p@ss/word+1"))
    }

    @Test
    fun md5HexUpper_hashesNonAsciiPasswordAsUtf8() {
        // 「密码123」的 UTF-8 字节是 E5 AF 86 E7 A0 81 31 32 33。
        // 若改用 UTF-16 / GBK 编码（或先做了别的转换），结果会完全不同——这条用例就是拦它的。
        assertEquals("D18902DD4CC8DF459A9E769DC749888D", RomPassport.md5HexUpper("密码123"))
        assertFalse(
            "UTF-8 的结果不能和 UTF-16 的结果撞在一起",
            RomPassport.md5HexUpper("密码123") ==
                RomPassport.md5HexUpper(String("密码123".toByteArray(Charsets.UTF_16))),
        )
    }

    @Test
    fun md5HexUpper_is32UppercaseHexChars() {
        val hash = RomPassport.md5HexUpper("Secret-密码")
        assertEquals("必须是 32 个字符（MD5 = 128 bit）", 32, hash.length)
        assertTrue("必须整串都是大写十六进制（服务端不接受小写）", hash.matches(Regex("[0-9A-F]{32}")))
        assertFalse("不能混进小写字母", hash.matches(Regex(".*[a-f].*")))
        assertFalse("不是 Base64（不该出现 + / = 或大小写混排）", hash.contains("=") || hash.contains("/") || hash.contains("+"))
    }

    // ———— 2. 表单字段与编码 ————

    @Test
    fun auth2Form_hasUpstreamFieldOrderAndValues() {
        val form = RomPassport.auth2Form("13800138000", "123456", global = false)
        assertEquals(
            listOf("sid", "hash", "user", "_json", "_locale"),
            form.map { it.first },
        )
        assertEquals("miuiromota", form[0].second)
        assertEquals("E10ADC3949BA59ABBE56E057F20F883E", form[1].second)
        assertEquals("13800138000", form[2].second)
        assertEquals("true", form[3].second)
        assertEquals("zh_CN", form[4].second)
    }

    @Test
    fun auth2Form_globalUsesIntlSidAndEnglishLocale() {
        val form = RomPassport.auth2Form("someone@example.com", "p@ss", global = true)
        assertEquals("miuiota_intl", form[0].second)
        assertEquals("en_US", form[4].second)
        // 邮箱原样进 user：passport 自己按内容判类型，不需要额外的 email 字段
        assertEquals("someone@example.com", form[2].second)
    }

    @Test
    fun auth2Form_appendsCaptchaOnlyWhenProvided() {
        assertEquals(5, RomPassport.auth2Form("a", "b", false).size)
        val withCaptcha = RomPassport.auth2Form("a", "b", false, captcha = "abcd")
        assertEquals(6, withCaptcha.size)
        assertEquals("captCode", withCaptcha.last().first)
        assertEquals("abcd", withCaptcha.last().second)
    }

    @Test
    fun sidAndLocale_matchTheirQueryDomains() {
        // 国行 sid 只对 update.miui.com 那套服务有效，国际版只对 update.intl.miui.com 有效
        assertEquals("miuiromota", RomPassport.SID_CN)
        assertEquals("miuiota_intl", RomPassport.SID_GLOBAL)
        assertEquals("miuiromota", RomPassport.sidFor(global = false))
        assertEquals("miuiota_intl", RomPassport.sidFor(global = true))
        assertEquals("zh_CN", RomPassport.localeFor(global = false))
        assertEquals("en_US", RomPassport.localeFor(global = true))
    }

    @Test
    fun encodeForm_matchesFormUrlEncodedUtf8() {
        val body = RomPassport.encodeForm(RomPassport.auth2Form("13800138000", "123456", global = false))
        assertEquals(
            "sid=miuiromota&hash=E10ADC3949BA59ABBE56E057F20F883E" +
                "&user=13800138000&_json=true&_locale=zh_CN",
            body,
        )
        // 邮箱里的 @、以及中文都要百分号编码（UTF-8）
        assertEquals("user=a%40b.com", RomPassport.encodeForm(listOf("user" to "a@b.com")))
        assertEquals("user=%E5%AF%86%E7%A0%81", RomPassport.encodeForm(listOf("user" to "密码")))
        assertFalse("表单正文必须是纯 ASCII 的百分号编码", body.any { it.code > 127 })
    }

    // ———— 3. 响应分类 ————

    @Test
    fun parseAuth2_successCarriesSessionFields() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"ssecurity\":\"9K3jBnU0AAAA\",\"nonce\":1234567890,\"location\":" +
                "\"https://account.xiaomi.com/pass/serviceLogin?callback=cb\",\"passToken\":\"V1:pt\"," +
                "\"userId\":1234567890,\"cUserId\":\"cuid\",\"code\":0,\"result\":\"ok\"}",
        )
        assertEquals(RomAuth2Kind.Success, verdict.kind)
        assertEquals("9K3jBnU0AAAA", verdict.ssecurity)
        assertEquals("https://account.xiaomi.com/pass/serviceLogin?callback=cb", verdict.location)
        assertEquals("V1:pt", verdict.passToken)
        // 数字形式的 nonce / userId 不能带 ".0" 尾巴（clientSign 与查询参数都要原样）
        assertEquals("1234567890", verdict.nonce)
        assertEquals("1234567890", verdict.userId)
    }

    @Test
    fun parseAuth2_wrongPasswordKeepsServerDescription() {
        val desc = "登录失败，请检查您的用户名或密码是否正确"
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70016,\"desc\":\"$desc\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.WrongPassword, verdict.kind)
        assertEquals(70016, verdict.code)
        assertEquals(desc, verdict.desc)
        // 服务端原话必须原样带到 UI
        assertEquals(desc, verdict.serverMessage)
    }

    @Test
    fun parseAuth2_captchaIsNotReportedAsWrongPassword() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70022,\"desc\":\"请完成安全验证\",\"result\":\"captcha\"," +
                "\"captchaUrl\":\"https://account.xiaomi.com/pass/getCode?icodeType=login\"}",
        )
        assertEquals(RomAuth2Kind.CaptchaRequired, verdict.kind)
        assertTrue("必须带上验证码地址，UI 才能提示用户去验证", verdict.captchaUrl.contains("getCode"))
        assertEquals("请完成安全验证", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_captchaKeywordWithoutCodeStillClassifiedAsCaptcha() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"desc\":\"请先输入图形验证码\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.CaptchaRequired, verdict.kind)
    }

    @Test
    fun parseAuth2_lockedAccountIsItsOwnClass() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70003,\"desc\":\"您的账号已被锁定，请稍后再试\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.AccountLocked, verdict.kind)
        assertEquals("您的账号已被锁定，请稍后再试", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_twoFactorIsDetectedByNotificationUrl() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"notificationUrl\":\"https://account.xiaomi.com/fe/service/identity/authStart?context=abc\"," +
                "\"result\":\"ok\"}",
        )
        assertEquals(RomAuth2Kind.TwoFactor, verdict.kind)
    }

    @Test
    fun parseAuth2_verificationCodeErrorIsNotCaptcha() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70014,\"desc\":\"验证码错误\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.VerificationCode, verdict.kind)
    }

    @Test
    fun parseAuth2_unknownRejectionKeepsRawTextAndCode() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":87008,\"desc\":\"该账号暂不支持此服务\",\"tips\":\"可稍后再试\"}",
        )
        assertEquals(RomAuth2Kind.ServerError, verdict.kind)
        assertEquals(87008, verdict.code)
        // desc + tips 原样拼出来，不做任何「翻译成密码错」的改写
        assertEquals("该账号暂不支持此服务 (可稍后再试)", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_garbageBodyDoesNotCrash() {
        assertEquals(RomAuth2Kind.ServerError, RomPassport.parseAuth2("").kind)
        assertEquals(RomAuth2Kind.ServerError, RomPassport.parseAuth2("<html>502</html>").kind)
        assertEquals(RomAuth2Kind.ServerError, RomPassport.parseAuth2("&&&START&&&{}").kind)
    }

    @Test
    fun parseAuth2_missingSsecurityIsSecurityError() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":0,\"result\":\"ok\",\"location\":\"https://account.xiaomi.com/x\"}",
        )
        assertEquals(RomAuth2Kind.SecurityError, verdict.kind)
    }

    @Test
    fun parseTwoFactorOptions_readsPhoneAndEmailOptions() {
        val sms = RomPassport.parseTwoFactorOptions(
            "&&&START&&&{\"twoFactorAuth\":false,\"options\":[4,8]}",
        )
        assertEquals(listOf(4, 8), sms.options)
        assertFalse(sms.authenticator)

        val authenticator = RomPassport.parseTwoFactorOptions(
            "&&&START&&&{\"twoFactorAuth\":true,\"options\":[]}",
        )
        assertTrue(authenticator.authenticator)
        assertTrue(authenticator.options.isEmpty())
    }

    // ———— 4. 「服务端拒绝了这次登录」这一类：必须说到点子上，而不是一句空话 ————

    @Test
    fun parseAuth2_accountNotFoundIsItsOwnClass() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":87008,\"desc\":\"该手机号未注册\",\"result\":\"error\"}",
        )
        assertEquals(RomAuth2Kind.AccountNotFound, verdict.kind)
        assertEquals("该手机号未注册", verdict.serverMessage)
    }

    @Test
    fun parseAuth2_rateLimitedIsItsOwnClass() {
        val verdict = RomPassport.parseAuth2(
            "&&&START&&&{\"code\":70022,\"desc\":\"操作太频繁，请稍后再试\"}",
        )
        // 注意：70022 是「需要图形验证码」的码，但文案明确是限流——
        // 分类顺序让验证码优先，这里用纯文案的响应验证限流分支
        val rate = RomPassport.parseAuth2("&&&START&&&{\"desc\":\"操作太频繁，请稍后再试\"}")
        assertEquals(RomAuth2Kind.RateLimited, rate.kind)
        assertEquals("操作太频繁，请稍后再试", rate.serverMessage)
        assertTrue("含验证码码值时仍按验证码处理", verdict.kind == RomAuth2Kind.CaptchaRequired)
    }

    @Test
    fun parseAuth2_serverBusyIsItsOwnClass() {
        val verdict = RomPassport.parseAuth2("&&&START&&&{\"desc\":\"系统繁忙，请稍后重试\"}")
        assertEquals(RomAuth2Kind.ServerBusy, verdict.kind)
    }

    @Test
    fun parseAuth2_htmlChallengePageIsCaptchaNotPasswordError() {
        val verdict = RomPassport.parseAuth2(
            "<html><head><title>验证</title></head><body>请输入图形验证码 captcha</body></html>",
        )
        assertEquals(RomAuth2Kind.CaptchaRequired, verdict.kind)
        assertTrue("原文要保留，UI 才能显示线索", verdict.raw.contains("captcha"))
    }

    @Test
    fun parseAuth2_unknownResponseStillCarriesRawSnippet() {
        // 既没有 desc/tips，码也不认识：serverMessage 必须退化成原文片段，不能是空字符串
        val verdict = RomPassport.parseAuth2("&&&START&&&{\"code\":99999,\"result\":\"error\"}")
        assertEquals(RomAuth2Kind.ServerError, verdict.kind)
        assertEquals("code=99999 result=error", verdict.serverMessage)

        val blank = RomPassport.parseAuth2("&&&START&&&{}")
        assertEquals(RomAuth2Kind.ServerError, blank.kind)
        assertTrue("空响应也要给出一句可读的话，不能显示空提示", blank.serverMessage.isNotEmpty())
        assertTrue(blank.serverMessage.contains("{}"))
    }
}
