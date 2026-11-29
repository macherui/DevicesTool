package com.machrui.devicestool.adbwireless

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 标准 Base64 编码（带填充、不换行）。
 *
 * 为什么不用 android.util.Base64 / java.util.Base64：
 *  - android.util.Base64 在纯 JVM 单测里不可用（会返回 null），而这里的编码要在单测里逐字节核对；
 *  - java.util.Base64 要求 API 26，本应用 minSdk 24。
 *
 * 自己写 30 行换来的好处：ADB 公钥的字节布局（AOSP android_pubkey.c）能在 JVM 上直接验。
 */
internal object WirelessAdbBase64 {

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** 标准 Base64 编码。 */
    fun encode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < bytes.size) {
            val n = ((bytes[i].toInt() and 0xFF) shl 16) or
                ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                (bytes[i + 2].toInt() and 0xFF)
            out.append(ALPHABET[(n ushr 18) and 0x3F])
            out.append(ALPHABET[(n ushr 12) and 0x3F])
            out.append(ALPHABET[(n ushr 6) and 0x3F])
            out.append(ALPHABET[n and 0x3F])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val n = (bytes[i].toInt() and 0xFF) shl 16
                out.append(ALPHABET[(n ushr 18) and 0x3F])
                out.append(ALPHABET[(n ushr 12) and 0x3F])
                out.append('=')
                out.append('=')
            }

            2 -> {
                val n = ((bytes[i].toInt() and 0xFF) shl 16) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
                out.append(ALPHABET[(n ushr 18) and 0x3F])
                out.append(ALPHABET[(n ushr 12) and 0x3F])
                out.append(ALPHABET[(n ushr 6) and 0x3F])
                out.append('=')
            }
        }
        return out.toString()
    }
}

/**
 * 最小 DER 编码器（只实现自签证书需要的几种类型）。
 *
 * 为什么不引 BouncyCastle：Shizuku 用 bcpkix-jdk18on 只为了
 * X509v3CertificateBuilder + JcaContentSignerBuilder 两件事，而这两件事在
 * 一份 120 行的 DER 拼接里就够了 —— 换来的是**不新增任何运行时依赖**
 * （bcprov + bcpkix 加起来约 8 MB，对 2.5 MB 的 APK 是不可接受的代价）。
 *
 * 正确性由单测保证：生成的证书会被 java.security.cert.CertificateFactory 解析，
 * 并用 cert.verify(cert.publicKey) 自验签名（见 WirelessAdbCryptoTest）。
 */
internal object Der {

    /** 通用 TLV。tag 只有一个字节（本文件用到的都是单字节 tag）。 */
    fun tlv(tag: Int, content: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + encodeLength(content.size) + content

    /** DER 长度（短格式 / 长格式）。 */
    fun encodeLength(length: Int): ByteArray {
        if (length < 0x80) return byteArrayOf(length.toByte())
        var n = length
        val bytes = mutableListOf<Byte>()
        while (n > 0) {
            bytes.add(0, (n and 0xFF).toByte())
            n = n ushr 8
        }
        return byteArrayOf((0x80 or bytes.size).toByte()) + bytes.toByteArray()
    }

    /** SEQUENCE。 */
    fun sequence(vararg parts: ByteArray): ByteArray = tlv(0x30, parts.reduceOrNull { a, b -> a + b } ?: ByteArray(0))

    /** SET。 */
    fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, parts.reduceOrNull { a, b -> a + b } ?: ByteArray(0))

    /** INTEGER（正数，最短补码表示）。 */
    fun integer(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return tlv(0x02, raw)
    }

    /** NULL。 */
    fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)

    /** OBJECT IDENTIFIER。 */
    fun oid(vararg arcs: Int): ByteArray {
        require(arcs.size >= 2) { "OID 至少两段" }
        val body = mutableListOf<Byte>()
        body.add((arcs[0] * 40 + arcs[1]).toByte())
        for (i in 2 until arcs.size) {
            var value = arcs[i]
            val chunk = mutableListOf<Byte>()
            chunk.add((value and 0x7F).toByte())
            value = value ushr 7
            while (value > 0) {
                chunk.add(0, ((value and 0x7F) or 0x80).toByte())
                value = value ushr 7
            }
            body.addAll(chunk)
        }
        return tlv(0x06, body.toByteArray())
    }

    /** UTF8String。 */
    fun utf8String(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

    /** UTCTime（YYMMDDHHMMSSZ）。 */
    fun utcTime(timeMillis: Long): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss", Locale.ROOT)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, (format.format(Date(timeMillis)) + "Z").toByteArray(Charsets.US_ASCII))
    }

    /** BIT STRING（unusedBits 一般是 0）。 */
    fun bitString(bytes: ByteArray, unusedBits: Int = 0): ByteArray =
        tlv(0x03, byteArrayOf(unusedBits.toByte()) + bytes)

    /** 显式标签 [n]（EXPLICIT）。 */
    fun explicit(tagNumber: Int, content: ByteArray): ByteArray = tlv(0xA0 or tagNumber, content)
}

/**
 * 自签 X.509 证书（adbd 只认证书里的**公钥**，不校验证书链）。
 *
 * 为什么需要它：TLS 客户端认证必须给一个带公钥的证书；而 adbd 校验的是
 * 「对端证书里的 RSA 公钥」是否在它的 adb_keys 里（配对时登记的正是这把公钥）。
 * 所以证书本身可以是自签、名字随意、有效期随意 —— Shizuku 用的也是自签
 * （subject 就是 CN=00，有效期 1970..2048）。
 */
internal object SelfSignedCertificate {

    /** SHA256withRSA 的 AlgorithmIdentifier（1.2.840.113549.1.1.11 + NULL 参数）。 */
    private val SHA256_WITH_RSA: ByteArray = Der.sequence(
        Der.oid(1, 2, 840, 113549, 1, 1, 11),
        Der.nullValue(),
    )

    /** 证书有效期起点：2020-01-01T00:00:00Z（UTCTime 只能编码 1950..2049）。 */
    private const val NOT_BEFORE_MS: Long = 1577836800000L

    /** 证书有效期终点：2049-12-31T23:59:59Z。 */
    private const val NOT_AFTER_MS: Long = 2524607999000L

    /**
     * 生成 DER 编码的自签证书。
     *
     * @param publicKey 待签名的公钥（会取它的 X.509 SubjectPublicKeyInfo）
     * @param privateKey 签名用的私钥（必须与 [publicKey] 是一对）
     * @param commonName 证书 subject / issuer 的 CN（默认 CN=00，与 Shizuku 一致）
     */
    fun der(
        publicKey: PublicKey,
        privateKey: PrivateKey,
        commonName: String = "00",
    ): ByteArray {
        val name = Der.sequence(
            Der.set(
                Der.sequence(
                    Der.oid(2, 5, 4, 3),
                    Der.utf8String(commonName),
                ),
            ),
        )
        val tbs = Der.sequence(
            Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // v3
            Der.integer(BigInteger.ONE),
            SHA256_WITH_RSA,
            name,
            Der.sequence(
                Der.utcTime(NOT_BEFORE_MS),
                Der.utcTime(NOT_AFTER_MS),
            ),
            name,
            publicKey.encoded,
        )
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(privateKey)
        signer.update(tbs)
        val signature = signer.sign()
        return Der.sequence(tbs, SHA256_WITH_RSA, Der.bitString(signature))
    }
}

/**
 * AOSP 的 ADB 公钥格式（system/core/libcrypto_utils/android_pubkey.c）。
 *
 * 设备端 adb_keys 里存的就是这个结构（base64 + 空格 + 名字 + 0），
 * 所以配对时发给设备的 PeerInfo 也必须是它 —— 格式错一位，配对会"成功"但
 * 之后 adb connect 一定被拒（设备认不出我们的公钥）。
 *
 * 布局（小端，共 524 字节）：
 *  - uint32 modulus_size_words：模长按 32 位字数（2048/32 = 64）
 *  - uint32 n0inv：-1/N[0] mod 2^32（Montgomery 用）
 *  - uint8[256] modulus：模数，小端
 *  - uint8[256] rr：(2^2048)^2 mod N，小端
 *  - uint32 exponent：公钥指数（65537）
 */
internal object AndroidPubkey {

    /** 模长的字节数（2048 位）。 */
    const val MODULUS_SIZE: Int = 2048 / 8

    /** 模长的 32 位字数。 */
    const val MODULUS_SIZE_WORDS: Int = MODULUS_SIZE / 4

    /** 结构总长度（4 + 4 + 256 + 256 + 4）。 */
    const val STRUCT_SIZE: Int = 524

    private val E32: BigInteger = BigInteger.ZERO.setBit(32)

    /** BigInteger → 32 位小端字数组（末尾补零）。 */
    private fun words(value: BigInteger): IntArray {
        val out = IntArray(MODULUS_SIZE_WORDS)
        var tmp = value
        for (i in 0 until MODULUS_SIZE_WORDS) {
            val divRem = tmp.divideAndRemainder(E32)
            tmp = divRem[0]
            out[i] = divRem[1].toInt()
        }
        return out
    }

    /** 编码成 524 字节的结构体。 */
    fun encodeStruct(publicKey: RSAPublicKey): ByteArray {
        val modulus = publicKey.modulus
        val n0inv = modulus.remainder(E32).modInverse(E32).negate()
        val r = BigInteger.ZERO.setBit(MODULUS_SIZE * 8)
        val rr = r.modPow(BigInteger.valueOf(2), modulus)

        val buffer = ByteBuffer.allocate(STRUCT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(MODULUS_SIZE_WORDS)
        buffer.putInt(n0inv.toInt())
        words(modulus).forEach { buffer.putInt(it) }
        words(rr).forEach { buffer.putInt(it) }
        buffer.putInt(publicKey.publicExponent.toInt())
        return buffer.array()
    }

    /** adb 形式的公钥行：base64(结构体) + 空格 + 名字 + 0。 */
    fun adbPublicKey(publicKey: RSAPublicKey, name: String): ByteArray {
        val encoded = WirelessAdbBase64.encode(encodeStruct(publicKey)).toByteArray(Charsets.US_ASCII)
        return encoded + (" " + name).toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
    }
}

/** adb 认证用的 RSA 签名（RSA/ECB/NoPadding + PKCS#1 v1.5 手工填充）。 */
internal object AdbSignature {

    /**
     * PKCS#1 v1.5 的 DigestInfo 前缀（SHA-1 空摘要头，AOSP 的 ADB_AUTH_SIGNATURE 同款）。
     *
     * adbd 校验的是「用你的公钥解密 20 字节 token 的签名」，所以填充必须是
     * 00 01 FF..FF 00 || DigestInfo(SHA1) || 20 字节 token。
     */
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00,
        0x04, 0x14,
    )

    /**
     * 对 adbd 给的 token 签名。
     *
     * @param keySizeBytes 模长字节数（2048 位 = 256）
     */
    fun sign(token: ByteArray, privateKey: RSAPrivateKey, keySizeBytes: Int = 256): ByteArray {
        val digestInfo = SHA1_DIGEST_INFO + token
        val paddingLength = keySizeBytes - digestInfo.size - 3
        require(paddingLength >= 8) { "RSA 密钥太短，放不下 PKCS#1 v1.5 填充" }
        val block = ByteArray(keySizeBytes)
        block[0] = 0x00
        block[1] = 0x01
        for (i in 0 until paddingLength) block[2 + i] = 0xFF.toByte()
        block[2 + paddingLength] = 0x00
        digestInfo.copyInto(block, 3 + paddingLength)

        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, privateKey as PrivateKey)
        return cipher.doFinal(block)
    }
}
