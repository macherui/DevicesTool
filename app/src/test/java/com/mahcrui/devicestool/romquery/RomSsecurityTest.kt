package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 登录态 `ssecurity` 取值链的回归测试（纯 JVM，不联网、不 Robolectric）。
 *
 * 真机现场（本文件要守住的那条故障）：登录成功、查询却报
 * `响应解码失败…；已尝试 9 个候选（编号 1,2,3,4,5,9,10,11,12）`——
 * 候选 #6/#7/#8（key=ssecurity）被整组跳过，等价于 `loginKey` 为空。
 * 断链就在「两步验证路径的响应没有 ssecurity，而旧实现直接把空串存进会话」。
 */
class RomSsecurityTest {

    private val ssecurity = "9K3jBnU0AAAA"

    @Before
    fun setUp() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
        AppLog.logcatSink = null
    }

    @After
    fun tearDown() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
        AppLog.logcatSink = null
    }

    // ———— 1. 取值链 ————

    @Test
    fun resolve_prefersPrimaryAndSkipsRecovery() {
        var recovered = false
        val value = RomSsecurity.resolve(ssecurity, null) {
            recovered = true
            "不该被调用"
        }
        assertEquals(ssecurity, value)
        assertFalse("主值非空时不能白花一次网络往复", recovered)
    }

    @Test
    fun resolve_recoversWhenVerifyResponseHasNoSsecurity() {
        // 两步验证路径（verifyPhone / verifyEmail）的响应只有 location / passToken
        var recoverCalls = 0
        val value = RomSsecurity.resolve("", null) {
            recoverCalls++
            ssecurity
        }
        assertEquals("验证码路径必须靠现场补救拿到 ssecurity", ssecurity, value)
        assertEquals(1, recoverCalls)
    }

    @Test
    fun resolve_keepsCachedValueBeforeRecovering() {
        // 复用缓存登录态：刷新响应偶尔不带 ssecurity，绝不能把会话里已有的那份洗成空
        var recovered = false
        val value = RomSsecurity.resolve("", ssecurity) {
            recovered = true
            ""
        }
        assertEquals(ssecurity, value)
        assertFalse(recovered)
    }

    @Test
    fun resolve_returnsEmptyWhenNothingIsAvailable() {
        assertEquals("", RomSsecurity.resolve(null, null) { "" })
        assertEquals("", RomSsecurity.resolve("  ", "   ") { "  " })
        assertEquals(0, RomSsecurity.lengthOf("   "))
        assertEquals(0, RomSsecurity.lengthOf(null))
        assertEquals(ssecurity.length, RomSsecurity.lengthOf(ssecurity))
    }

    // ———— 2. 从 passport 响应里取 ssecurity ————

    @Test
    fun fromResponse_recognisesEveryShapeWeHaveSeenOnDevice() {
        assertEquals(
            ssecurity,
            RomSsecurity.fromResponse("\uFEFF &&&START&&&{\"code\":0,\"ssecurity\":\"" + ssecurity + "\",\"nonce\":1}&&&END&&& "),
        )
        assertEquals(ssecurity, RomSsecurity.fromResponse("{\"ssecurity\":\"" + ssecurity + "\"}"))
        assertEquals(
            ssecurity,
            RomSsecurity.fromResponse("https://x/pass/serviceLogin?callback=cb&ssecurity=" + ssecurity + "&sid=miuiromota"),
        )
        assertEquals("HTML / 空响应不能编出值", "", RomSsecurity.fromResponse("<html>502</html>"))
        assertEquals("", RomSsecurity.fromResponse(""))
        assertEquals("", RomSsecurity.fromResponse(null))
        assertEquals("", RomSsecurity.fromResponse("{\"ssecurity\":\"\"}"))
    }

    // ———— 3. 登录成功一定带 ssecurity ————

    @Test
    fun verifyPathLogin_alwaysCarriesNonEmptySsecurity() {
        // 与 RomLoginClient.finishServiceLogin 完全同一个装配函数
        val data = assembleLoginData(
            global = false,
            serviceToken = "token-abc",
            userId = "12345",
            cUserId = "c-1",
            passToken = "V1:pt",
            verdictSsecurity = "",
            recover = { ssecurity },
        )
        assertEquals("登录成功后 ssecurity 必定非空", ssecurity, data.ssecurity)
        assertTrue("会话必须可用于查询", data.usableForQuery)
        assertEquals("1", data.authResult)
        assertEquals("CN", data.accountType)
    }

    @Test
    fun directAuth2Path_usesVerdictSsecurityWithoutExtraRequest() {
        var recovered = false
        val data = assembleLoginData(
            global = true,
            serviceToken = "token-abc",
            userId = "12345",
            cUserId = "c-1",
            passToken = "V1:pt",
            verdictSsecurity = ssecurity,
            recover = {
                recovered = true
                ""
            },
        )
        assertEquals(ssecurity, data.ssecurity)
        assertEquals("GL", data.accountType)
        assertFalse("auth2 直接给了 ssecurity 就不该再打一次网络", recovered)
    }

    @Test
    fun recoveryFailure_leavesEmptySsecurityButNeverCrashes() {
        val data = assembleLoginData(
            global = false,
            serviceToken = "token-abc",
            userId = "12345",
            cUserId = "c-1",
            passToken = "V1:pt",
            verdictSsecurity = "",
            recover = { "" },
        )
        assertEquals("", data.ssecurity)
        assertEquals(0, RomSsecurity.lengthOf(data.ssecurity))
    }

    // ———— 4. ssecurity 直接决定「能试几个候选」 ————

    @Test
    fun ssecurityUnlocksLoginCandidates_andItsAbsenceReproducesTheBug() {
        val data = assembleLoginData(
            global = false,
            serviceToken = "token-abc",
            userId = "12345",
            cUserId = "c-1",
            passToken = "V1:pt",
            verdictSsecurity = "",
            recover = { ssecurity },
        )
        val tried = RomCrypto.candidatesToTry(data.ssecurity).map { it.id }
        assertEquals("有 ssecurity 时 12 个候选全试", (1..12).toList(), tried)
        assertTrue("必须覆盖 key=ssecurity 的 #6/#7/#8", tried.containsAll(listOf(6, 7, 8)))

        // 复现真机那行日志：ssecurity 丢了 → 9 个候选、#6/#7/#8 被跳过
        assertEquals(
            listOf(1, 2, 3, 4, 5, 9, 10, 11, 12),
            RomCrypto.candidatesToTry(null).map { it.id },
        )
    }

    @Test
    fun recoveredSsecurityActuallyDecryptsALoginResponse() {
        val data = assembleLoginData(
            global = false,
            serviceToken = "token-abc",
            userId = "12345",
            cUserId = "c-1",
            passToken = "V1:pt",
            verdictSsecurity = "",
            recover = { ssecurity },
        )
        val json = "{\"AuthResult\":1,\"LatestRom\":{\"version\":\"OS2.0.1.0.VOBCNXM\"}}"
        val cipher = RomCrypto.encryptRequestWithLoginKey(json, RomCrypto.loginKeyBytes(data.ssecurity)!!)
        val decoded = RomCrypto.decodeLoggedInResponse(cipher, data.ssecurity)
        assertNotNull("补救回来的 ssecurity 必须真能解开来：${AppLog.dump()}", decoded)
        assertEquals(json, decoded!!.plain)
        assertEquals(6, decoded.candidateId)
    }

    // ———— 5. 日志：只留长度、0 要 Error ————

    @Test
    fun log_keepsOnlyTheLengthAndNeverTheValue() {
        AppLog.setLevel(LogLevel.Info)
        RomSsecurity.log("登录成功", ssecurity)
        val entry = AppLog.snapshot().single()
        assertEquals(LogLevel.Info, entry.level)
        assertEquals("romquery", entry.tag)
        assertEquals("登录成功：登录态 ssecurity 长度=12", entry.message)
        assertFalse("值绝不能进日志：" + entry.message, entry.message.contains(ssecurity))
    }

    @Test
    fun log_emptySsecurityIsAnExplicitErrorThatExplainsTheConsequence() {
        AppLog.setLevel(LogLevel.Info)
        RomSsecurity.log("查询", null)
        val entry = AppLog.snapshot().single()
        assertEquals("长度为 0 必须是 Error 级", LogLevel.Error, entry.level)
        assertTrue("要带长度：" + entry.message, entry.message.contains("登录态 ssecurity 长度=0"))
        assertTrue("要说明候选 #6/#7/#8 会被跳过：" + entry.message, entry.message.contains("#6/#7/#8"))
    }

    @Test
    fun log_lineSurvivesAppLogRedaction() {
        // 「登录态 ssecurity 长度=12」不能被键值脱敏吃掉（ssecurity 是敏感键名）
        AppLog.setLevel(LogLevel.Info)
        RomSsecurity.log("缓存登录态", ssecurity)
        val message = AppLog.snapshot().single().message
        assertTrue("长度必须留着：" + message, message.contains("长度=12"))
        assertFalse("不能出现 <隐藏> 把长度糊掉：" + message, message.contains("<隐藏"))
    }
}
