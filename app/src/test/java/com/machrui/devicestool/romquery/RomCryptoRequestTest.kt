package com.machrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求体 `q` 的加密回归测试（纯 JVM，不联网、不 Robolectric）。
 *
 * RNA `_xiaomi_request()` 的 docstring 已经把这条协议写死了：
 * 「构造并发送一次 miotaV3 查询。请求体 JSON 经 AES-CBC 加密后 Base64URL 提交, 回包同样解密还原。
 * **已登录时改用账号 ssecurity 作为密钥、s=2 + Cookie 走登录态查询**。」
 *
 * 所以：
 *  - 匿名（`s=1`）→ AES-CBC/PKCS#7，key=`miuiotavalided11`，iv=`0102030405060708`（**与旧行为逐字节一致**）；
 *  - 登录态（`s=2`）→ 同样的模式/IV，但 **key = ssecurity**（UTF-8 字节截断 / 补零到 16 字节）；
 *  - 登录态但 ssecurity 为空 → 退回匿名密钥，并且`keySource` 要能看出来（RomApi 据此打 warn）。
 *
 * 下面两条参考向量由一份**独立实现**（JDK 的 javax.crypto + java.util.Base64.urlEncoder）算出：
 * 换密钥 / 换 IV / 加 `=` 填充 / 换成标准字母表，任何一处都会让这两条用例变红。
 */
class RomCryptoRequestTest {

    /** 登录态请求体（`security` 字段就是 ssecurity，与 RomApi.buildRequestJson 的顺序无关，只要字节固定）。 */
    private val payload =
        "{\"b\":\"F\",\"c\":\"13.0\",\"d\":\"fuxi\",\"id\":\"12345\"," +
            "\"security\":\"Fh8bPq2yWl0=\",\"token\":\"abc\",\"v\":\"MIUI-V14.0.5.0.TMCCNXM\"}"

    /** 与服务端下发形态一致的短 ssecurity（12 字符、带 `=`）。 */
    private val ssecurity = "Fh8bPq2yWl0="

    @Test
    fun anonymousRequest_keepsPublicKeyAndReferenceVector() {
        assertEquals(KEY_SOURCE_ANON_EXPECTED, RomCrypto.KEY_SOURCE_ANON)
        assertEquals(ANON_CIPHERTEXT, RomCrypto.encryptRequest(payload))
        val request = RomCrypto.encryptRequestFor(payload, ssecurity = null, loggedIn = false)
        assertEquals(RomCrypto.KEY_SOURCE_ANON, request.keySource)
        assertEquals("匿名分支不能因为加了登录态支持而改变：$request", ANON_CIPHERTEXT, request.q)
    }

    @Test
    fun loggedInRequest_usesSsecurityAsAesKey() {
        val request = RomCrypto.encryptRequestFor(payload, ssecurity, loggedIn = true)
        assertEquals(RomCrypto.KEY_SOURCE_LOGIN, request.keySource)
        assertEquals("AES 密钥必须是 16 字节", 16, request.keySize)
        // 登录态走**官方形态**：URL-Safe Base64 且带 `=` 填充（Kotlin Base64.UrlSafe = PaddingOption.PRESENT）
        assertEquals(
            "登录态 q 必须用 ssecurity 当密钥（AES-CBC/PKCS7 + 固定 IV）：$request",
            LOGIN_CIPHERTEXT_PADDED,
            request.q,
        )
        assertEquals(0, request.q.length % 4)
        assertFalse("字母表必须仍是 URL-Safe（不能出现 + /）", request.q.contains('+') || request.q.contains('/'))
        assertFalse("登录态不能退回匿名密文", request.q == ANON_CIPHERTEXT_PADDED)
        // 兜底形态：同一段密文的无填充编码（解不开时重发用）
        assertEquals(LOGIN_CIPHERTEXT, request.qFallback)
    }

    @Test
    fun loggedInCiphertext_decodesWithTheSameSsecurityKey() {
        // 请求侧与响应侧必须是同一把钥匙：把 q 当成「回包密文」喂给候选表，本该命中候选 #6
        // （AES/CBC/PKCS5 key=ssecurity iv=0102030405060708），说明服务端用 ssecurity 解 q 之后
        // 再用同一把钥匙加密回包，我们也解得开。
        val q = RomCrypto.encryptRequestFor(payload, ssecurity, loggedIn = true).q
        val decoded = RomCrypto.decodeLoggedInResponse(q, ssecurity)
        assertNotNull("登录态密文用 ssecurity 必须能解回来：q=$q", decoded)
        assertEquals(payload, decoded!!.plain)
        assertEquals(6, decoded.candidateId)
    }

    @Test
    fun ssecurityKey_isTruncatedOrZeroPaddedToSixteenBytes() {
        val key = RomCrypto.loginKeyBytes(ssecurity)
        assertNotNull(key)
        assertEquals(16, key!!.size)
        // 12 个 ASCII 字符 + 4 个 0x00 补足 16 字节
        assertEquals("Fh8bPq2yWl0=", String(key, 0, 12, Charsets.US_ASCII))
        for (index in 12 until 16) assertEquals("补零位置 " + index, 0, key[index].toInt())
        assertEquals(LOGIN_CIPHERTEXT, RomCrypto.encryptRequestWithLoginKey(payload, key))
        // 超长 ssecurity 只留前 16 字节（多的部分丢掉，不参与 AES）
        assertEquals(
            "0123456789abcdef",
            String(RomCrypto.loginKeyBytes("0123456789abcdefXYZ")!!, Charsets.US_ASCII),
        )
    }

    @Test
    fun loggedInWithoutSsecurity_fallsBackToAnonymousKey() {
        val request = RomCrypto.encryptRequestFor(payload, ssecurity = null, loggedIn = true)
        assertEquals(RomCrypto.KEY_SOURCE_LOGIN_FALLBACK, request.keySource)
        assertEquals("拿不到 ssecurity 时退回现有行为（匿名密钥）", ANON_CIPHERTEXT, request.q)
        // 全是空白也等同于「没有」
        val blank = RomCrypto.encryptRequestFor(payload, ssecurity = "   ", loggedIn = true)
        assertEquals(RomCrypto.KEY_SOURCE_LOGIN_FALLBACK, blank.keySource)
        assertEquals(ANON_CIPHERTEXT, blank.q)
    }

    @Test
    fun anonymousAndLoginUseDifferentBase64PaddingOnPurpose() {
        // 匿名：**历史形态（无填充）**，真机实测可用，谁都不许动（宁可让登录态迁就官方）
        val anon = RomCrypto.encryptRequestFor(payload, ssecurity = null, loggedIn = false)
        assertEquals(RomCrypto.KEY_SOURCE_ANON, anon.keySource)
        assertEquals(ANON_CIPHERTEXT, anon.q)
        assertFalse("匿名主用形态必须无填充", anon.q.contains('='))
        assertEquals("匿名的兜底形态才是带填充", ANON_CIPHERTEXT_PADDED, anon.qFallback)

        // 登录态：**官方形态（带填充）**，兜底才是无填充；两种编码只差末尾的 `=`，密文完全相同
        val login = RomCrypto.encryptRequestFor(payload, ssecurity, loggedIn = true)
        assertTrue("登录态主用形态带 `=` 填充", login.q.endsWith("="))
        assertEquals(0, login.q.length % 4)
        assertEquals(login.q.trimEnd('='), login.qFallback)
    }

    @Test
    fun officialSsecurityKeyIsBase64DerivedAndOfficialDecodeHitsFirst() {
        // 真实账号的 ssecurity 是 24 字符 Base64（解码 16 字节）——官方就按它派生 AES 密钥
        val official = java.util.Base64.getEncoder().encodeToString(ByteArray(16) { it.toByte() })
        assertEquals(24, official.length)
        assertTrue("24 字符 Base64 必须按官方规则派生", RomCrypto.usesOfficialKey(official))
        val key = RomCrypto.officialLoginKeyBytes(official)!!
        assertEquals(16, key.size)

        val request = RomCrypto.encryptRequestFor(payload, official, loggedIn = true)
        assertEquals(RomCrypto.KEY_SOURCE_LOGIN, request.keySource)
        assertEquals("走官方派生时日志要写明 base64", RomCrypto.KEY_NOTE_BASE64, request.keyNote)
        assertEquals(16, request.keySize)
        assertEquals(
            "官方派生密钥 + 带填充编码",
            RomCrypto.encryptRequestWithLoginKey(payload, key) + "=",
            request.q,
        )

        // 回包：官方路径优先命中（candidateId = 0，label 写明官方 ssecurity），不走候选表兜底
        val decoded = RomCrypto.decodeResponse(request.q, official)
        assertNotNull(decoded)
        assertEquals(payload, decoded!!.plain)
        assertEquals(0, decoded.candidateId)
        assertTrue("日志要说明走的是官方路径：${decoded.label}", decoded.label.contains("官方 ssecurity"))
    }

    @Test
    fun keySourceLabelsAreDistinctAndSelfExplanatory() {
        val sources = listOf(
            RomCrypto.KEY_SOURCE_ANON,
            RomCrypto.KEY_SOURCE_LOGIN,
            RomCrypto.KEY_SOURCE_LOGIN_FALLBACK,
        )
        assertEquals("三个 keySet 文案必须互不相同：$sources", 3, sources.toSet().size)
        assertTrue("匿名要写明用的是哪把钥匙", RomCrypto.KEY_SOURCE_ANON.contains("miuiotavalided11"))
        assertTrue("登录态要写明用的是 ssecurity", RomCrypto.KEY_SOURCE_LOGIN.contains("ssecurity"))
        assertTrue("回退路径要能一眼看出来", RomCrypto.KEY_SOURCE_LOGIN_FALLBACK.contains("缺 ssecurity"))
    }

    private companion object {
        const val KEY_SOURCE_ANON_EXPECTED = "anon:miuiotavalided11"

        /** 匿名：key=`miuiotavalided11`、iv=`0102030405060708`。 */
        const val ANON_CIPHERTEXT =
            "MBupFiv_nRLxVdtxbtFm9X4QdJCdVOe8BORvM_Zxs557SAE2jyRAIA-WbynnimZOgvn4FC6BfkXbp0KrzOkKJ9iN7rf0xNE7XAC9hh2EF9kTYS2vJTCBU1EUc8PKqfV03LWWSEX9rm1TWbR472CkCwN9Woq1fUf_N3UwhIJv48A"

        /** 登录态：key=`Fh8bPq2yWl0=` + 4 个 0x00、iv=`0102030405060708`。 */
        const val LOGIN_CIPHERTEXT =
            "gH3vCO2ukaZjS8K7g_AMv-7fxpK7cf1qHlqNhFLsl1ywi6yGdeyvqPFTVv52iaLwkqZ81OVr7_KIrYG27HLKsGBHwiU8RYUpjZe5P7-SItCgWFLs18BAZSYDDiyR-gPfJUef_jF0GUWo5OQjNdQVHTKTseu12HhVT3E3wQlECMo"

        /** 同一段密文的**官方形态**（URL-Safe Base64 + `=` 填充；密文长度 % 3 == 2，所以只多一个 `=`）。 */
        const val ANON_CIPHERTEXT_PADDED =
            "MBupFiv_nRLxVdtxbtFm9X4QdJCdVOe8BORvM_Zxs557SAE2jyRAIA-WbynnimZOgvn4FC6BfkXbp0KrzOkKJ9iN7rf0xNE7XAC9hh2EF9kTYS2vJTCBU1EUc8PKqfV03LWWSEX9rm1TWbR472CkCwN9Woq1fUf_N3UwhIJv48A="

        const val LOGIN_CIPHERTEXT_PADDED =
            "gH3vCO2ukaZjS8K7g_AMv-7fxpK7cf1qHlqNhFLsl1ywi6yGdeyvqPFTVv52iaLwkqZ81OVr7_KIrYG27HLKsGBHwiU8RYUpjZe5P7-SItCgWFLs18BAZSYDDiyR-gPfJUef_jF0GUWo5OQjNdQVHTKTseu12HhVT3E3wQlECMo="
    }
}
