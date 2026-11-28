package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 响应解码的多策略容错（纯 JVM，不需要 Robolectric，也不联网）。
 *
 * 背景（线上真实故障）：登录态（表单带 s=2 与 serviceToken）下 miotaV3 直接回**明文 JSON**
 * （Content-Type: application/json），旧实现无脑 Base64 + AES 解密，Cipher.doFinal 抛
 * BadPaddingException → OPENSSL_internal:BAD_DECRYPT，查询被误报成「接口可能已改版」。
 *
 * 这里按策略顺序把五种响应形态都钉住：
 *  1. 明文 JSON 直通；
 *  2. &&&START&&& 前缀（+ BOM / &&&END&&& 后缀）明文；
 *  3. 纯 Base64 的明文 JSON；
 *  4. 真密文（RomCryptoTest 的参考向量）仍然走 AES 解密；
 *  5. 全都解不出来时返回 null，错误文案里必须带上「试过哪些策略 + 响应前 120 字符」。
 */
class RomCryptoStrategyTest {

    /** 与 RomCryptoTest 同一份参考向量：验证过的明文 → 密文（独立实现的 Python 对过）。 */
    private val referencePlaintext =
        "{\"b\":\"F\",\"c\":\"13.0\",\"d\":\"fuxi\",\"f\":\"1\",\"id\":\"\",\"l\":\"zh_CN\"," +
            "\"ov\":\"V14.0.5.0.TMCCNXM\",\"p\":\"fuxi\",\"pn\":\"fuxi\",\"r\":\"CN\",\"security\":\"\"," +
            "\"token\":\"\",\"unlock\":\"0\",\"v\":\"MIUI-V14.0.5.0.TMCCNXM\"}"

    private val json = "{\"LatestRom\":{\"version\":\"OS2.0.1.0.VNCCNXM\",\"md5\":\"d41d8cd9\"}}"

    @Test
    fun plainJson_passesThroughUnchanged() {
        val decoded = RomCrypto.decodeResponse(json)
        assertNotNull("明文 JSON 必须直通", decoded)
        assertEquals(RomCrypto.DecodeStrategy.PlainJson, decoded!!.strategy)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun plainJsonWithStartMark_isStrippedNotDecrypted() {
        val raw = "\uFEFF  &&&START&&&" + json + "&&&END&&&  \n"
        val decoded = RomCrypto.decodeResponse(raw)
        assertNotNull("带防劫持前缀的明文也要能解析", decoded)
        assertEquals(RomCrypto.DecodeStrategy.PlainWithStartMark, decoded!!.strategy)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun base64PlainJson_isDecodedOnce() {
        // MIME Base64（标准字母表 + 换行 + 填充）：服务端把明文 JSON 再套一层 Base64 的形态
        val raw = Base64.getMimeEncoder(24, "\n".toByteArray()).encodeToString(json.toByteArray(Charsets.UTF_8))
        val decoded = RomCrypto.decodeResponse(raw)
        assertNotNull("Base64 明文也要能解", decoded)
        assertEquals(RomCrypto.DecodeStrategy.Base64Plain, decoded!!.strategy)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun realCiphertext_stillDecryptsWithAes() {
        val decoded = RomCrypto.decodeResponse(REFERENCE_CIPHERTEXT)
        assertNotNull("真密文不能因为新增容错策略而解不出来", decoded)
        assertEquals(RomCrypto.DecodeStrategy.AesCbc, decoded!!.strategy)
        assertEquals(referencePlaintext, decoded.plain)
    }

    @Test
    fun mimeCiphertext_withLineBreaks_stillDecrypts() {
        // 服务端回的是 MIME Base64（标准字母表、可能带换行），不是 URL-Safe
        val bytes = RomCrypto.base64MimeDecode(REFERENCE_CIPHERTEXT)
        val mime = Base64.getMimeEncoder(30, "\n".toByteArray()).encodeToString(bytes)
        val decoded = RomCrypto.decodeResponse(mime)
        assertEquals(RomCrypto.DecodeStrategy.AesCbc, decoded!!.strategy)
        assertEquals(referencePlaintext, decoded.plain)
    }

    @Test
    fun allStrategiesFail_returnsNull() {
        assertNull(RomCrypto.decodeResponse("<html><body>502 Bad Gateway</body></html>"))
        assertNull(RomCrypto.decodeResponse("   "))
        assertNull(RomCrypto.decodeResponse(""))
    }

    @Test
    fun failureMessage_listsStrategiesAndShowsRedactedPreview() {
        // 长 token（>= 24 位字母数字）会被 AppLog 脱敏，不能出现在错误文案里
        val secret = "abcdefghijklmnopqrstuvwxyz0123456789"
        val raw = "<html><body>serviceToken=" + secret + " bad gateway</body></html>"
        val message = RomCrypto.describeDecodeFailure(raw)

        assertTrue("文案里要有试过的策略：$message", message.contains("AES/CBC/PKCS5"))
        assertTrue("文案里要有试过的策略：$message", message.contains("明文 JSON"))
        assertTrue("文案里要有试过的策略：$message", message.contains("Base64"))
        assertTrue("文案里要有响应预览：$message", message.contains("响应前 120 字符"))
        assertTrue("预览要带上响应原文：$message", message.contains("<html>"))
        assertFalse("长 token 必须脱敏：$message", message.contains(secret))
    }

    private companion object {
        const val REFERENCE_CIPHERTEXT =
            "MBupFiv_nRLxVdtxbtFm9X4QdJCdVOe8BORvM_Zxs56JuWrOXRZhYEoFiRpyb9yGRWnDQb8a3uMSHugsq_FGkO7nkVfoGLRZtb_" +
                "CbbJKIJvMEXP0y0Fn2hMr6KJV9s2W5Vrk8lz1X3FePGkK4A_x8ghASFEG_NlW_dBCE0zYXLqVLPo1lw-OaOXv7uf4VIlZtKh3BQ" +
                "ys6vieNU-mxPRL79lGLyBGeqZObUtgaPVkdSP-1rd6pVkczCw8qnYGLCEG"
    }
}
