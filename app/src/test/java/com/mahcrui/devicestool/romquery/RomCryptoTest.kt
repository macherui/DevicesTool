package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * miotaV3 报文加解密回归测试。
 *
 * 参考向量来自一份**独立实现**（Python：与小米服务器真实通信成功过的同一套
 * AES-128-CBC / PKCS#7 / URL-Safe Base64），因此这条用例同时钉住三件事：
 * 密钥、IV（"0102030405060708" 这 16 个 ASCII 字节，不是 0x01..0x08）、
 * 以及「URL-Safe 且不带 = 填充」的编码方式。任一改动（比如把填充加上）都会红。
 */
class RomCryptoTest {

    private val plaintext =
        "{\"b\":\"F\",\"c\":\"13.0\",\"d\":\"fuxi\",\"f\":\"1\",\"id\":\"\",\"l\":\"zh_CN\"," +
            "\"ov\":\"V14.0.5.0.TMCCNXM\",\"p\":\"fuxi\",\"pn\":\"fuxi\",\"r\":\"CN\",\"security\":\"\"," +
            "\"token\":\"\",\"unlock\":\"0\",\"v\":\"MIUI-V14.0.5.0.TMCCNXM\"}"

    @Test
    fun encryptRequest_matchesReferenceVector() {
        assertEquals(REFERENCE_CIPHERTEXT, RomCrypto.encryptRequest(plaintext))
    }

    @Test
    fun decryptResponse_roundTrips() {
        val cipher = RomCrypto.encryptRequest(plaintext)
        assertEquals(plaintext, RomCrypto.decryptResponse(cipher))
    }

    @Test
    fun encryptRequest_usesUrlSafeAlphabetWithoutPadding() {
        val cipher = RomCrypto.encryptRequest(plaintext)
        assertFalse("不能带 = 填充", cipher.contains("="))
        assertFalse("必须是 URL-Safe 字母表", cipher.contains("+") || cipher.contains("/"))
        assertTrue("32 字节分组 → 192 字节密文 → 256 个字符", cipher.length == 256)
    }

    @Test
    fun base64_decodesBothAlphabetsAndIgnoresLineBreaks() {
        val bytes = ByteArray(40) { (it * 7 + 3).toByte() }
        val urlSafe = RomCrypto.base64UrlSafeNoPadding(bytes)
        assertArrayEquals(bytes, RomCrypto.base64MimeDecode(urlSafe))
        // 服务端回的是 MIME Base64（标准字母表，可能带换行 / 填充）
        val mime = java.util.Base64.getMimeEncoder().encodeToString(bytes)
        assertArrayEquals(bytes, RomCrypto.base64MimeDecode(mime))
    }

    private companion object {
        const val REFERENCE_CIPHERTEXT =
            "MBupFiv_nRLxVdtxbtFm9X4QdJCdVOe8BORvM_Zxs56JuWrOXRZhYEoFiRpyb9yGRWnDQb8a3uMSHugsq_FGkO7nkVfoGLRZtb_" +
                "CbbJKIJvMEXP0y0Fn2hMr6KJV9s2W5Vrk8lz1X3FePGkK4A_x8ghASFEG_NlW_dBCE0zYXLqVLPo1lw-OaOXv7uf4VIlZtKh3BQ" +
                "ys6vieNU-mxPRL79lGLyBGeqZObUtgaPVkdSP-1rd6pVkczCw8qnYGLCEG"
    }
}
