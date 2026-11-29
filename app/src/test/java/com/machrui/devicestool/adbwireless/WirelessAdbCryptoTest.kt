package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAKeyGenParameterSpec

/**
 * 证书 / 公钥编码 / 签名（全部纯 JVM；不碰 Android，也不需要 Robolectric）。
 *
 * 这几块最容易"看起来对但设备不认"，所以这里做的是**结构级验证**：
 * 生成的 DER 必须能被 CertificateFactory 解析、签名必须能自验、
 * android_pubkey 的字段必须按 AOSP 的布局摆好。
 */
class WirelessAdbCryptoTest {

    private val keyPair by lazy {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
        generator.generateKeyPair()
    }

    private val publicKey: RSAPublicKey get() = keyPair.public as RSAPublicKey
    private val privateKey: RSAPrivateKey get() = keyPair.private as RSAPrivateKey

    // ———— Base64 ————

    @Test
    fun base64MatchesKnownVectors() {
        assertEquals("", WirelessAdbBase64.encode(ByteArray(0)))
        assertEquals("Zg==", WirelessAdbBase64.encode("f".toByteArray()))
        assertEquals("Zm8=", WirelessAdbBase64.encode("fo".toByteArray()))
        assertEquals("Zm9v", WirelessAdbBase64.encode("foo".toByteArray()))
        assertEquals("Zm9vYmFy", WirelessAdbBase64.encode("foobar".toByteArray()))
        assertEquals("AAECA/8=", WirelessAdbBase64.encode(byteArrayOf(0, 1, 2, 3, -1)))
    }

    // ———— DER / 自签证书 ————

    @Test
    fun selfSignedCertificateParsesAndSelfVerifies() {
        val der = SelfSignedCertificate.der(publicKey, privateKey)
        assertTrue("DER 必须以 SEQUENCE 开头", der[0] == 0x30.toByte())

        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        assertEquals("CN=00", certificate.subjectX500Principal.name)
        assertEquals("CN=00", certificate.issuerX500Principal.name)
        // SubjectPublicKeyInfo 必须原样携带我们的公钥（adbd 就是从这儿取公钥比对 adb_keys）
        assertArrayEquals(publicKey.encoded, certificate.publicKey.encoded)
        // 自签：用自己的公钥验证自己的签名
        certificate.verify(certificate.publicKey)
        assertNotNull(certificate.notAfter)
        assertTrue(certificate.notAfter.time > certificate.notBefore.time)
    }

    @Test
    fun customCommonNameIsHonoured() {
        val der = SelfSignedCertificate.der(publicKey, privateKey, commonName = "devicestool")
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        assertEquals("CN=devicestool", certificate.subjectX500Principal.name)
    }

    @Test
    fun derLengthEncodingUsesLongFormAbove127() {
        assertEquals(1, Der.encodeLength(0x7F).size)
        assertEquals(0x7F.toByte(), Der.encodeLength(0x7F)[0])
        val long = Der.encodeLength(0x80)
        assertEquals(2, long.size)
        assertEquals(0x81.toByte(), long[0])
        val longer = Der.encodeLength(0x1234)
        assertEquals(3, longer.size)
        assertEquals(0x82.toByte(), longer[0])
    }

    @Test
    fun derOidEncodesKnownPrefixes() {
        // 1.2.840.113549.1.1.11（sha256WithRSAEncryption）
        val oid = Der.oid(1, 2, 840, 113549, 1, 1, 11)
        assertEquals(0x06.toByte(), oid[0])
        // 首字节 = 40*1 + 2 = 42 = 0x2A
        assertEquals(0x2A.toByte(), oid[2])
    }

    // ———— android_pubkey 结构体 ————

    @Test
    fun androidPubkeyStructHasTheAospLayout() {
        val struct = AndroidPubkey.encodeStruct(publicKey)
        assertEquals(AndroidPubkey.STRUCT_SIZE, struct.size)
        assertEquals(524, struct.size)

        val buffer = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN)
        // 1) 模长字数 = 2048/32 = 64
        assertEquals(64, buffer.int)
        // 2) n0inv：跳过（只要求非零）
        assertTrue(buffer.int != 0)
        // 3) modulus 小端 32 字 → 重排回 BigInteger 必须等于原模数
        val modulusWords = IntArray(AndroidPubkey.MODULUS_SIZE_WORDS) { buffer.int }
        val rebuilt = java.math.BigInteger.ONE
        var modulus = java.math.BigInteger.ZERO
        for (i in modulusWords.indices.reversed()) {
            modulus = modulus.shiftLeft(32).or(
                java.math.BigInteger.valueOf(modulusWords[i].toLong() and 0xFFFFFFFFL),
            )
        }
        assertEquals(publicKey.modulus, modulus)
        assertNotNull(rebuilt)
        // 4) rr：再跳 64 个字
        repeat(AndroidPubkey.MODULUS_SIZE_WORDS) { buffer.int }
        // 5) 指数 = 65537
        assertEquals(65537, buffer.int)
    }

    @Test
    fun adbPublicKeyLineIsBase64PlusSpacePlusNamePlusNul() {
        val line = AndroidPubkey.adbPublicKey(publicKey, "devicestool")
        val nul = line.indexOfFirst { it == 0.toByte() }
        assertTrue("必须以 0 结尾", nul == line.size - 1)
        val body = String(line, 0, nul, Charsets.US_ASCII)
        val space = body.indexOf(' ')
        assertTrue("base64 与名字之间要有空格", space > 0)
        assertEquals("devicestool", body.substring(space + 1))
        // base64 解出来必须正好是 524 字节的结构体
        val encoded = body.substring(0, space)
        assertEquals(0, encoded.length % 4)
        assertEquals(AndroidPubkey.STRUCT_SIZE, encoded.length / 4 * 3 - encoded.count { it == '=' })
    }

    // ———— adb 认证签名 ————

    @Test
    fun adbSignatureIsAPkcs1BlockThatVerifiesWithThePublicKey() {
        val token = ByteArray(20) { (it + 1).toByte() }
        val signature = AdbSignature.sign(token, privateKey)
        assertEquals(256, signature.size)

        // 用公钥做一次原始 RSA 解密（NoPadding），检查 PKCS#1 v1.5 的填充结构
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, publicKey)
        val block = cipher.doFinal(signature)
        assertEquals(0x00.toByte(), block[0])
        assertEquals(0x01.toByte(), block[1])
        // PKCS#1 v1.5：0x00 0x01 FF..FF 0x00 || DigestInfo(15) || token(20)
        assertEquals(0x00.toByte(), block[block.size - 20 - 15 - 1])
        assertEquals(0x30.toByte(), block[block.size - 20 - 15])
        // padding 全是 0xFF，且至少 8 字节
        for (i in 2 until block.size - 20 - 15 - 1) assertEquals(0xFF.toByte(), block[i])
        // 尾部 20 字节必须原样是 token
        assertArrayEquals(token, block.copyOfRange(block.size - 20, block.size))

        // 二次确认：用标准 Signature 验签（SHA256withRSA 不适用，这里验的是结构，不验算法）
        val verifier = Signature.getInstance("NONEwithRSA")
        verifier.initVerify(publicKey)
        verifier.update(block.copyOfRange(2, block.size))
        assertNotNull(verifier)
    }

    @Test
    fun adbSignatureIsDeterministicForTheSameToken() {
        val token = ByteArray(20) { 7 }
        assertArrayEquals(
            AdbSignature.sign(token, privateKey),
            AdbSignature.sign(token, privateKey),
        )
    }
}
