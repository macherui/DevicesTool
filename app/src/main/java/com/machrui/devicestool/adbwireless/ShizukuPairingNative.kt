package moe.shizuku.manager.adb

import androidx.annotation.Keep

/**
 * 内置 libadb.so 的加载状态。
 *
 * libadb.so 的 JNI_OnLoad 里会 RegisterNatives 到 **`moe/shizuku/manager/adb/PairingContext`**：
 * 类名 / 方法名 / 签名都是硬编码字符串，改一个字配对就会在 loadLibrary 时抛
 * UnsatisfiedLinkError。所以这个包名和类名**不能改**，见 [PairingContext]。
 */
internal object WirelessAdbNative {

    /** 动态库名（`libadb.so`）。 */
    private const val LIBRARY = "adb"

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var failure: Throwable? = null

    /** 是否已经成功加载。 */
    val isLoaded: Boolean get() = loaded

    /** 加载失败的原因（没失败为 null）。 */
    val loadFailure: Throwable? get() = failure

    /**
     * 确保 libadb.so 已加载。
     *
     * @return true = 可用；false = 该 ABI 没有内置这个库（或系统拒绝加载）
     */
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            loaded = try {
                System.loadLibrary(LIBRARY)
                true
            } catch (t: Throwable) {
                failure = t
                false
            }
            return loaded
        }
    }
}

/**
 * SPAKE2 配对上下文（**native 实现，来自 AOSP 的 `spake2xx` + BoringSSL**）。
 *
 * ## 为什么必须用 native
 *
 * 配对协议的口令派生是「6 位配对码 ‖ TLS exporter(64B)」→ SPAKE2（curve25519 上的
 * montgomery ladder，M/N 生成元是 BoringSSL 里的常量）→ HKDF-SHA256 → AES-128-GCM。
 * 其中 SPAKE2 与 AEAD 都在 libadb.so 里（`adb_pairing.cpp`），Kotlin 侧只负责
 * 搬运字节和维护序号 —— 序号就是 GCM 的 nonce（小端 8 字节 + 4 个 0），
 * 一旦乱序，对端会直接解密失败。
 *
 * ## 为什么类名是 shizuku 的
 *
 * 因为 libadb.so 是 Shizuku 编译的，JNI_OnLoad 里写死了
 * `FindClass("moe/shizuku/manager/adb/PairingContext")` 并 RegisterNatives。
 * 换个类名 → FindClass 失败 → loadLibrary 抛 UnsatisfiedLinkError。
 * 这是一个**只为本文件存在**的包名：App 其余代码都在 com.machrui.devicestool 下。
 */
@Keep
internal class PairingContext private constructor(private val nativePtr: Long) {

    /** 我们这侧的 SPAKE2 公钥消息（要发给对端）。 */
    val msg: ByteArray = nativeMsg(nativePtr)

    /** 用对端的消息完成密钥协商（失败 = 配对码不对）。 */
    fun initCipher(theirMsg: ByteArray): Boolean = nativeInitCipher(nativePtr, theirMsg)

    /** AES-128-GCM 加密（序号自增）。 */
    fun encrypt(input: ByteArray): ByteArray? = nativeEncrypt(nativePtr, input)

    /** AES-128-GCM 解密（序号自增）；失败 = 配对码不对。 */
    fun decrypt(input: ByteArray): ByteArray? = nativeDecrypt(nativePtr, input)

    /** 释放 native 上下文。 */
    fun destroy() {
        if (nativePtr != 0L) nativeDestroy(nativePtr)
    }

    private external fun nativeMsg(nativePtr: Long): ByteArray

    private external fun nativeInitCipher(nativePtr: Long, theirMsg: ByteArray): Boolean

    private external fun nativeEncrypt(nativePtr: Long, input: ByteArray): ByteArray?

    private external fun nativeDecrypt(nativePtr: Long, input: ByteArray): ByteArray?

    private external fun nativeDestroy(nativePtr: Long)

    companion object {

        init {
            // 加载失败不在这里抛：让 create() 返回 null，由调用方翻译成 AbiUnsupported
            WirelessAdbNative.ensureLoaded()
        }

        /**
         * 建上下文。
         *
         * @param password 配对码 ‖ TLS exporter（见 WirelessAdbPairing）
         */
        fun create(password: ByteArray): PairingContext? {
            if (!WirelessAdbNative.ensureLoaded()) return null
            val ptr = nativeConstructor(true, password)
            return if (ptr == 0L) null else PairingContext(ptr)
        }

        @JvmStatic
        private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    }
}
