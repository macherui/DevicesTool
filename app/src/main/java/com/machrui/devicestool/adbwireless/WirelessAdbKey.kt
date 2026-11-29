package com.machrui.devicestool.adbwireless

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.io.ByteArrayInputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import java.net.Socket
import java.security.Principal

/**
 * adb 私钥的持久化（本应用自己的 adb 身份）。
 *
 * 为什么必须持久化：设备在配对时把我们的**公钥**写进它的 adb_keys；私钥一换就等于
 * 换了一台主机，只能重新配对。所以私钥不能只放内存。
 *
 * 为什么不能明文：adb 私钥等价于「对这台设备的 shell 访问权」。这里用
 * AndroidKeyStore 里的 AES-256-GCM 密钥加密 PKCS#8 后再落盘（与 Shizuku 的做法一致）；
 * keystore 不可用时**直接失败**，不降级成明文 —— 见 [WirelessAdbError.KeystoreFailed]。
 */
interface WirelessAdbKeyStore {

    /** 写入密文。 */
    fun put(bytes: ByteArray)

    /** 读出密文；没有则 null。 */
    fun get(): ByteArray?
}

/** 只在内存里（单测 / 一次性会话：每次运行都要重新配对）。 */
class MemoryAdbKeyStore : WirelessAdbKeyStore {

    private var bytes: ByteArray? = null

    override fun put(bytes: ByteArray) {
        this.bytes = bytes
    }

    override fun get(): ByteArray? = bytes
}

/**
 * AndroidKeyStore 加密的 SharedPreferences 存储。
 *
 * 做法与 Shizuku 的 PreferenceAdbKeyStore 一致：密文 = IV(12) || ciphertext || tag(16)。
 */
@RequiresApi(Build.VERSION_CODES.M)
class KeystoreAdbKeyStore(
    private val preferences: SharedPreferences,
) : WirelessAdbKeyStore {

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "devicestool_adbkey_aes"
        const val PREF_KEY = "adb_key_pkcs8_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val AAD = "devicestool-adbkey".toByteArray(Charsets.US_ASCII)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun secretKey(): SecretKey {
        val store = keyStore()
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun put(bytes: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(AAD)
        val ciphertext = cipher.doFinal(bytes)
        val packed = cipher.iv + ciphertext
        preferences.edit().putString(PREF_KEY, Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    override fun get(): ByteArray? {
        val text = preferences.getString(PREF_KEY, null) ?: return null
        val packed = runCatching { Base64.decode(text, Base64.NO_WRAP) }.getOrNull() ?: return null
        if (packed.size <= IV_BYTES) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES),
            )
            cipher.updateAAD(AAD)
            cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
        }.getOrNull()
    }
}

/**
 * 本应用的 adb 身份（RSA 2048 + 自签证书 + TLS 1.3 客户端上下文）。
 *
 * 与 Shizuku 的 AdbKey 对应，区别只有两处：
 *  - 证书用自写的 DER 拼接（[SelfSignedCertificate]），不引 BouncyCastle；
 *  - 公钥编码走 [AndroidPubkey]（AOSP android_pubkey.c 的格式），可单测。
 */
class WirelessAdbKey(
    private val store: WirelessAdbKeyStore,
    /** 公钥注释里的主机名（写进 adb_keys 的可读名字，不含敏感信息）。 */
    private val name: String = "devicestool",
) {

    private val rsaPrivate: RSAPrivateKey
    private val rsaPublic: RSAPublicKey

    init {
        rsaPrivate = loadOrCreatePrivateKey()
        rsaPublic = KeyFactory.getInstance("RSA").generatePublic(
            java.security.spec.RSAPublicKeySpec(rsaPrivate.modulus, RSAKeyGenParameterSpec.F4),
        ) as RSAPublicKey
    }

    private fun loadOrCreatePrivateKey(): RSAPrivateKey {
        val stored = store.get()?.let { plain ->
            runCatching {
                KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(plain)) as RSAPrivateKey
            }.getOrNull()
        }
        if (stored != null) return stored

        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
        val pair = generator.generateKeyPair()
        store.put(pair.private.encoded)
        return pair.private as RSAPrivateKey
    }

    /** 公钥（RSA）。 */
    val publicKey: RSAPublicKey get() = rsaPublic

    /** 私钥（RSA）。 */
    val privateKey: RSAPrivateKey get() = rsaPrivate

    /** adb 形式的公钥行（base64 + 空格 + 名字 + 0），配对时作为 PeerInfo 的载荷。 */
    val adbPublicKey: ByteArray by lazy { AndroidPubkey.adbPublicKey(rsaPublic, name) }

    /** 自签证书（adbd 只取里面的公钥）。 */
    val certificate: X509Certificate by lazy {
        val der = SelfSignedCertificate.der(rsaPublic, rsaPrivate)
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    /** 对 adbd 的 A_AUTH token 签名。 */
    fun signToken(token: ByteArray): ByteArray =
        AdbSignature.sign(token, rsaPrivate, (rsaPrivate.modulus.bitLength() + 7) / 8)

    /** 用私钥做一次 SHA256withRSA 签名（自检用，单测 / 调试）。 */
    fun signSha256(data: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(rsaPrivate)
        signer.update(data)
        return signer.sign()
    }

    /**
     * TLS 1.3 客户端上下文（配对与连接都用它）。
     *
     * 两个自定义 manager：
     *  - KeyManager：把自签证书 + 私钥交给对端（adbd 从证书里取公钥比对 adb_keys）；
     *  - TrustManager：**全部信任**。adbd 用的是自签证书，没有可校验的信任链；
     *    真正的身份保证来自「只有配对过的公钥才能通过 A_CNXN 后的认证」。
     */
    val sslContext: SSLContext by lazy { sslContextFor(null) }

    /**
     * 用指定 provider 建 TLS 客户端上下文（[provider] = null 用平台默认实现）。
     *
     * exporter 的探测必须**配对**使用：平台 conscrypt 的 socket 只能被平台
     * `com.android.org.conscrypt.Conscrypt` 导出，独立 conscrypt 的 socket 只能被
     * `org.conscrypt.Conscrypt` 导出（见 [TlsExporter] 的路径清单）。
     */
    fun sslContextFor(provider: java.security.Provider?): SSLContext {
        val ssl = if (provider == null) {
            SSLContext.getInstance("TLSv1.3")
        } else {
            // 独立 conscrypt 2.5.2 的 Provider 只注册了 "TLS"，没有 "TLSv1.3" 别名；
            // 先试 1.3、失败退回 "TLS"，然后再在 socket 上把协议锁成 TLSv1.3。
            runCatching { SSLContext.getInstance("TLSv1.3", provider) }
                .getOrElse { SSLContext.getInstance("TLS", provider) }
        }
        ssl.init(arrayOf(ClientKeyManager(rsaPrivate, certificate)), arrayOf(TrustAllManager), SecureRandom())
        return ssl
    }

    private class ClientKeyManager(
        private val key: PrivateKey,
        private val chain: X509Certificate,
    ) : X509ExtendedKeyManager() {

        private val alias = "devicestool-adb"

        override fun chooseClientAlias(
            keyTypes: Array<out String>?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ): String? = if (keyTypes == null || keyTypes.any { it.contains("RSA", ignoreCase = true) }) alias else alias

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == this.alias) arrayOf(chain) else null

        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key else null

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            arrayOf(alias)

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        override fun chooseServerAlias(
            keyType: String?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ): String? = null
    }

    private object TrustAllManager : X509ExtendedTrustManager() {

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            socket: Socket?,
        ) = Unit

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            engine: SSLEngine?,
        ) = Unit

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            socket: Socket?,
        ) = Unit

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            engine: SSLEngine?,
        ) = Unit

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

/** 进程内唯一的 adb 身份（配对与连接必须用同一把钥匙）。 */
object WirelessAdbIdentity {

    @Volatile
    private var cached: WirelessAdbKey? = null

    /** 取（或创建）进程内身份；keystore 不可用时抛 [WirelessAdbError.KeystoreFailed]。 */
    fun get(context: Context): WirelessAdbKey {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val store = try {
                KeystoreAdbKeyStore(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
            } catch (t: Throwable) {
                throw WirelessAdbException(
                    WirelessAdbError.KeystoreFailed,
                    "AndroidKeyStore 不可用：" + (t.message ?: t.javaClass.simpleName),
                    t,
                )
            }
            val key = try {
                WirelessAdbKey(store)
            } catch (t: Throwable) {
                throw WirelessAdbException(
                    WirelessAdbError.KeystoreFailed,
                    "生成 / 读取 adb 私钥失败：" + (t.message ?: t.javaClass.simpleName),
                    t,
                )
            }
            cached = key
            return key
        }
    }

    /** 仅在单测里替换身份用。 */
    fun override(key: WirelessAdbKey?) {
        cached = key
    }

    private const val PREFS = "adbwireless"
}
