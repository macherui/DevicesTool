package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 登录态（`s=2`）响应「候选解密」的回归测试（纯 JVM，不联网、不 Robolectric）。
 *
 * 背景：真机日志里登录态响应是 256 字符 Base64（= 192 字节 = 12 个合法 AES 块）、`text/plain`，
 * 但用匿名那对 KEY/IV 解 BAD_DECRYPT、Base64 后也不是明文 JSON ⇒ 它是「另一套 AES 参数」的密文。
 * RNA 的 `_xiaomi_request()` docstring 写明「已登录时改用账号 ssecurity 作为密钥」，所以候选表里
 * #6/#7/#8 用 ssecurity 当密钥；其余候选覆盖 IV / 模式 / 填充 / 角色互换 / 压缩兜底。
 *
 * 这里钉住五件事：
 *  1. **候选表的顺序与数量**（#1..#12，顺序变了日志里的「候选 #N」就没意义）；
 *  2. **每个候选都能命中自己的向量**（自造向量：改 IV / 改 mode / 改填充 / 换 key / 压缩兜底）；
 *  3. **真实密文样本（匿名分支的参考向量）仍然命中候选 #1**，且明文逐字节不变；
 *  4. 没有 ssecurity 时跳过 #6/#7/#8，候选列表与失败文案的「已尝试 N 个候选」跟着变；
 *  5. 命中项必须写进 AppLog（Info）。
 */
class RomCryptoLoginCandidateTest {

    private val keyAnon = "miuiotavalided11".toByteArray(Charsets.US_ASCII)
    private val ivAnon = "0102030405060708".toByteArray(Charsets.US_ASCII)
    private val zeroIv = ByteArray(16)

    /** 模拟服务端下发的 ssecurity（12 字符、带 = 填充，和真机抓到的形态一致）。 */
    private val ssecurity = "Fh8bPq2yWl0="

    /** 一份「长得像 miotaV3 响应」的明文 JSON。 */
    private val json =
        "{\"AuthResult\":0,\"LatestRom\":{\"version\":\"OS2.0.1.0.VNCCNXM\",\"md5\":\"d41d8cd9\"}}"

    @Before
    fun setUp() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
    }

    @After
    fun tearDown() {
        AppLog.clear()
    }

    // ———— 1. 候选表本身 ————

    @Test
    fun candidateTable_isOrderedOneToTwelve() {
        // 顺序 = 尝试顺序 = 日志里的「候选 #N」；数量变了错误文案与日志口径都要跟着改
        assertEquals((1..12).toList(), RomCrypto.Candidate.entries.map { it.id })
    }

    @Test
    fun candidateTable_coversRnaEvidence() {
        val labels = RomCrypto.Candidate.entries.joinToString(" | ") { it.label }
        assertTrue("要覆盖 RNA 的第一颗常量：$labels", labels.contains("miuiotavalided11"))
        assertTrue("要覆盖 RNA 的第二颗常量：$labels", labels.contains("0102030405060708"))
        assertTrue("要覆盖 RNA 说的登录态密钥 ssecurity：$labels", labels.contains("key=ssecurity"))
        assertTrue("要有 ECB 变体：$labels", labels.contains("ECB"))
        assertTrue("要有 NoPadding 变体：$labels", labels.contains("NoPadding"))
    }

    @Test
    fun ssecurityCandidates_needLoginKey() {
        // 匿名（没有 ssecurity）时跳过 #6/#7/#8，其余照试
        assertEquals(listOf(1, 2, 3, 4, 5, 9, 10, 11, 12), RomCrypto.candidatesToTry(null).map { it.id })
        assertEquals((1..12).toList(), RomCrypto.candidatesToTry(ssecurity).map { it.id })
        // 空白 ssecurity 等同于「没有登录态」
        assertEquals(listOf(1, 2, 3, 4, 5, 9, 10, 11, 12), RomCrypto.candidatesToTry("  ").map { it.id })
    }

    @Test
    fun loginKeyBytes_truncatesAndZeroPadsTo16() {
        assertEquals(16, RomCrypto.loginKeyBytes(ssecurity)!!.size)
        assertEquals(
            "Fh8bPq2yWl0=" + "\u0000\u0000\u0000\u0000",
            String(RomCrypto.loginKeyBytes(ssecurity)!!, Charsets.US_ASCII),
        )
        assertArrayEquals(
            "0123456789abcdef".toByteArray(Charsets.US_ASCII),
            RomCrypto.loginKeyBytes("0123456789abcdefXYZ"),
        )
        assertNull(RomCrypto.loginKeyBytes(null))
        assertNull(RomCrypto.loginKeyBytes(""))
    }

    // ———— 2. 真实样本：匿名分支的参考向量 = 候选 #1 ————

    @Test
    fun realReferenceCiphertext_hitsCandidate1() {
        val decoded = RomCrypto.decodeLoggedInResponse(REFERENCE_CIPHERTEXT)
        assertNotNull("参考向量（URL-Safe Base64）必须命中", decoded)
        assertEquals(1, decoded!!.candidateId)
        assertEquals(RomCrypto.Candidate.AesCbcAnonKey, decoded.candidate)
        assertEquals(RomCrypto.DecodeStrategy.AesCbc, decoded.strategy)
        assertEquals(REFERENCE_PLAINTEXT, decoded.plain)
    }

    @Test
    fun mimeReencodedReference_stillHitsCandidate1() {
        // 服务端回的是 MIME Base64（标准字母表 + 换行 + 填充）
        // 参考向量是 URL-Safe 无填充的：先按容错解码取回密文字节，再按 MIME 字母表 + 换行编码回去
        val raw = mime(RomCrypto.base64MimeDecode(REFERENCE_CIPHERTEXT))
        val decoded = RomCrypto.decodeLoggedInResponse(raw)
        assertNotNull("MIME Base64 也必须命中候选 #1", decoded)
        assertEquals(1, decoded!!.candidateId)
        assertEquals(REFERENCE_PLAINTEXT, decoded.plain)
    }

    // ———— 3. 自造向量：逐个候选 ————

    @Test
    fun zeroIvVector_hitsCandidate2() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, keyAnon, zeroIv)))
        assertNotNull("全零 IV 的向量要命中候选 #2", decoded)
        assertEquals(2, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun zeroIvVector_asUrlSafeBase64_hitsCandidate2() {
        // 两种 Base64 字母表都要试
        val raw = RomCrypto.base64UrlSafeNoPadding(encrypt(CBC_PKCS5, keyAnon, zeroIv))
        val decoded = RomCrypto.decodeLoggedInResponse(raw)
        assertNotNull("URL-Safe Base64 也要能命中", decoded)
        assertEquals(2, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun ecbVector_hitsCandidate3() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(ECB_PKCS5, keyAnon, null)))
        assertNotNull("ECB 向量要命中候选 #3", decoded)
        assertEquals(3, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun cbcNoPaddingVector_hitsCandidate4() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encryptNoPad(CBC_NO_PAD, keyAnon, ivAnon)))
        assertNotNull("CBC/NoPadding 向量要命中候选 #4", decoded)
        assertEquals(4, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun cbcNoPaddingZeroIvVector_hitsCandidate5() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encryptNoPad(CBC_NO_PAD, keyAnon, zeroIv)))
        assertNotNull("CBC/NoPadding + 全零 IV 要命中候选 #5", decoded)
        assertEquals(5, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    // ———— 4. RNA 说的登录态密钥：ssecurity ————

    @Test
    fun ssecurityCbcVector_hitsCandidate6() {
        val key = RomCrypto.loginKeyBytes(ssecurity)!!
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, key, ivAnon)), ssecurity)
        assertNotNull("ssecurity 当密钥（CBC + 固定 IV）要命中候选 #6", decoded)
        assertEquals(6, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun ssecurityCbcZeroIvVector_hitsCandidate7() {
        val key = RomCrypto.loginKeyBytes(ssecurity)!!
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, key, zeroIv)), ssecurity)
        assertNotNull("ssecurity + 全零 IV 要命中候选 #7", decoded)
        assertEquals(7, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun ssecurityEcbVector_hitsCandidate8() {
        val key = RomCrypto.loginKeyBytes(ssecurity)!!
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(ECB_PKCS5, key, null)), ssecurity)
        assertNotNull("ssecurity + ECB 要命中候选 #8", decoded)
        assertEquals(8, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun ssecurityVectors_areSkippedWithoutLoginKey() {
        // 没有 ssecurity 时既不该崩，也不该假装命中
        val key = RomCrypto.loginKeyBytes(ssecurity)!!
        val raw = mime(encrypt(CBC_PKCS5, key, ivAnon))
        assertNull(RomCrypto.decodeLoggedInResponse(raw))
        assertNull(RomCrypto.decodeLoggedInResponse(raw, null))
    }

    // ———— 5. 剩下的候选 ————

    @Test
    fun swappedKeyIvVector_hitsCandidate9() {
        // RNA 报告把 0102030405060708 读成 KEY、miuiotavalided11 读成 IV：照这个读法造向量
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, ivAnon, keyAnon)))
        assertNotNull("角色互换的向量要命中候选 #9", decoded)
        assertEquals(9, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun ecbAltKeyVector_hitsCandidate10() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(encrypt(ECB_PKCS5, ivAnon, null)))
        assertNotNull("另一颗常量 + ECB 要命中候选 #10", decoded)
        assertEquals(10, decoded!!.candidateId)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun zlibVector_hitsCandidate11() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(deflate(json.toByteArray(Charsets.UTF_8))))
        assertNotNull("zlib 压缩的明文 JSON 要命中候选 #11", decoded)
        assertEquals(11, decoded!!.candidateId)
        assertEquals(RomCrypto.DecodeStrategy.Base64Inflated, decoded.strategy)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun gzipVector_hitsCandidate12() {
        val decoded = RomCrypto.decodeLoggedInResponse(mime(gzip(json.toByteArray(Charsets.UTF_8))))
        assertNotNull("gzip 压缩的明文 JSON 要命中候选 #12", decoded)
        assertEquals(12, decoded!!.candidateId)
        assertEquals(RomCrypto.DecodeStrategy.Base64Inflated, decoded.strategy)
        assertEquals(json, decoded.plain)
    }

    @Test
    fun candidateHit_isAlsoVisibleThroughDecodeResponse() {
        // 候选表命中后，decodeResponse 的返回必须与 decodeLoggedInResponse 一致（策略 + 候选编号）
        val decoded = RomCrypto.decodeResponse(mime(encrypt(CBC_PKCS5, keyAnon, zeroIv)))
        assertNotNull(decoded)
        assertEquals(2, decoded!!.candidateId)
        assertTrue("日志名字要带候选编号：${decoded.label}", decoded.label.contains("候选 #2"))
    }

    // ———— 6. 老分支不能被候选表破坏 ————

    @Test
    fun plainAndBase64Plain_branchStillHasNoCandidate() {
        val plain = RomCrypto.decodeResponse("{\"AuthResult\":0}")
        assertNotNull(plain)
        assertEquals(RomCrypto.DecodeStrategy.PlainJson, plain!!.strategy)
        assertEquals(0, plain.candidateId)

        val base64 = mime("{\"AuthResult\":0}".toByteArray(Charsets.UTF_8))
        val decoded = RomCrypto.decodeResponse(base64)
        assertNotNull(decoded)
        assertEquals(RomCrypto.DecodeStrategy.Base64Plain, decoded!!.strategy)
        assertEquals(0, decoded.candidateId)
    }

    // ———— 7. 日志与失败文案 ————

    @Test
    fun hitIsLoggedAtInfoWithCandidateNumber() {
        // 真机排查全靠这一行：AppLog 里必须能看到「命中候选 #N」
        RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, keyAnon, zeroIv)))
        val hit = AppLog.snapshot().firstOrNull { it.message.contains("命中候选 #2") }
        assertNotNull("命中候选必须写进 AppLog：${AppLog.dump()}", hit)
        assertEquals(LogLevel.Info, hit!!.level)
        assertEquals("romquery", hit.tag)
        assertTrue("日志里要带候选参数：${hit.message}", hit.message.contains("AES/CBC/PKCS5"))
    }

    @Test
    fun ssecurityHit_isLoggedWithItsOwnNumber() {
        val key = RomCrypto.loginKeyBytes(ssecurity)!!
        RomCrypto.decodeLoggedInResponse(mime(encrypt(CBC_PKCS5, key, ivAnon)), ssecurity)
        val hit = AppLog.snapshot().firstOrNull { it.message.contains("命中候选 #6") }
        assertNotNull("ssecurity 命中也要写日志：${AppLog.dump()}", hit)
        assertTrue("日志里要说明用的是 ssecurity：${hit!!.message}", hit.message.contains("key=ssecurity"))
    }

    @Test
    fun allCandidatesFail_reportsCountAndIds() {
        assertNull("HTML 错误页不可能被任何候选解出来", RomCrypto.decodeLoggedInResponse("<html>502 Bad Gateway</html>"))
        assertNull(RomCrypto.decodeResponse("<html>502 Bad Gateway</html>"))

        val anonymous = RomCrypto.describeDecodeFailure("<html>502 Bad Gateway</html>")
        assertTrue("匿名分支跳过 ssecurity 候选：$anonymous", anonymous.contains("已尝试 9 个候选"))
        assertTrue("要列出候选编号：$anonymous", anonymous.contains("编号 1,2,3,4,5,9,10,11,12"))

        val loggedIn = RomCrypto.describeDecodeFailure("<html>502 Bad Gateway</html>", ssecurity)
        assertTrue("登录态 12 个候选全试：$loggedIn", loggedIn.contains("已尝试 12 个候选"))
        assertTrue("要列出候选编号：$loggedIn", loggedIn.contains("编号 1,2,3,4,5,6,7,8,9,10,11,12"))

        // 原有格式不能变
        assertTrue(loggedIn.contains("响应解码失败（已尝试："))
        assertTrue(loggedIn.contains("响应前 120 字符"))
    }

    @Test
    fun failureMessage_stillRedactsLongTokens() {
        val secret = "abcdefghijklmnopqrstuvwxyz0123456789"
        val message = RomCrypto.describeDecodeFailure("<html>serviceToken=" + secret + "</html>")
        assertTrue("要有候选数量：$message", message.contains("已尝试 9 个候选"))
        assertTrue("长 token 必须脱敏：$message", !message.contains(secret))
    }

    // ———— 造向量的小工具（独立实现，不复用 RomCrypto 的私有方法）————

    private fun encrypt(mode: String, key: ByteArray, iv: ByteArray?): ByteArray {
        val cipher = Cipher.getInstance(mode)
        val spec = SecretKeySpec(key, "AES")
        if (iv == null) {
            cipher.init(Cipher.ENCRYPT_MODE, spec)
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(iv))
        }
        return cipher.doFinal(json.toByteArray(Charsets.UTF_8))
    }

    /** NoPadding：先手工补零到 16 的整数倍（服务端「自己补零、客户端自己剥」的写法）。 */
    private fun encryptNoPad(mode: String, key: ByteArray, iv: ByteArray): ByteArray {
        val plain = json.toByteArray(Charsets.UTF_8)
        val pad = (BLOCK - plain.size % BLOCK) % BLOCK
        val padded = plain + ByteArray(pad)
        val cipher = Cipher.getInstance(mode)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(padded)
    }

    private fun mime(bytes: ByteArray): String =
        Base64.getMimeEncoder(24, "\n".toByteArray()).encodeToString(bytes)

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater()
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(bytes.size)
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                if (n <= 0) break
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private companion object {
        const val CBC_PKCS5 = "AES/CBC/PKCS5Padding"
        const val CBC_NO_PAD = "AES/CBC/NoPadding"
        const val ECB_PKCS5 = "AES/ECB/PKCS5Padding"
        const val BLOCK = 16

        /** 与 RomCryptoTest 同一份参考向量（独立 Python 实现与小米服务器真实通信成功过）。 */
        const val REFERENCE_PLAINTEXT =
            "{\"b\":\"F\",\"c\":\"13.0\",\"d\":\"fuxi\",\"f\":\"1\",\"id\":\"\",\"l\":\"zh_CN\"," +
                "\"ov\":\"V14.0.5.0.TMCCNXM\",\"p\":\"fuxi\",\"pn\":\"fuxi\",\"r\":\"CN\",\"security\":\"\"," +
                "\"token\":\"\",\"unlock\":\"0\",\"v\":\"MIUI-V14.0.5.0.TMCCNXM\"}"

        const val REFERENCE_CIPHERTEXT =
            "MBupFiv_nRLxVdtxbtFm9X4QdJCdVOe8BORvM_Zxs56JuWrOXRZhYEoFiRpyb9yGRWnDQb8a3uMSHugsq_FGkO7nkVfoGLRZtb_" +
                "CbbJKIJvMEXP0y0Fn2hMr6KJV9s2W5Vrk8lz1X3FePGkK4A_x8ghASFEG_NlW_dBCE0zYXLqVLPo1lw-OaOXv7uf4VIlZtKh3BQ" +
                "ys6vieNU-mxPRL79lGLyBGeqZObUtgaPVkdSP-1rd6pVkczCw8qnYGLCEG"
    }
}
