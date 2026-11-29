package com.machrui.devicestool.adbwireless

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket
import moe.shizuku.manager.adb.PairingContext

/**
 * adb 无线调试的配对客户端（协议实现对齐 Shizuku 的 AdbPairingClient）。
 *
 * ## 协议（三段，缺一不可）
 *
 * 1. **TLS 1.3 握手**：连 `127.0.0.1:<配对端口>`，用自签证书做客户端认证。
 *    配对端口只在「使用配对码配对设备」弹窗打开期间存在，关掉弹窗就没了。
 * 2. **SPAKE2 交换**：口令 = `6 位配对码 ‖ TLS exporter("adb-label\0", 64B)`。
 *    两端各发一条 `PairingPacketHeader(version=1, type=0 SPAKE2_MSG, len)` + 消息；
 *    谁能算出相同的会话密钥，谁的配对码就是对的。配对码错时**这一步不会报错**，
 *    而是等第 3 段解密失败（所以 UI 要把"配对码错"归到解密失败上）。
 * 3. **PeerInfo 交换**：把 `[type=0][8191 字节]`（前 524 字节是 adb 公钥结构体）
 *    用 SPAKE2 派生的 AES-128-GCM 加密后发出去，读回对端的同结构并解密。
 *    设备把我们的公钥写进 adb_keys —— 这才是"配对成功"的实质。
 *
 * ## 与 Shizuku 实现的差异
 *
 *  - 不引 BouncyCastle：证书由 [SelfSignedCertificate] 拼 DER（见该文件 KDoc）；
 *  - 不引 hiddenapi-stub 的第三方库：exporter 走 [TlsExporter] 的多路径探测（独立 conscrypt 优先，
 *    平台隐藏 API 直调 / 反射兜底）；
 *  - 配对码只在本类的局部变量里存在，绝不进日志（日志走 [WirelessAdbRedaction]）。
 */
@RequiresApi(Build.VERSION_CODES.R)
internal class WirelessAdbPairingClient(
    private val host: String,
    private val port: Int,
    /** 6 位配对码（一次性，不落盘）。 */
    private val pairingCode: String,
    private val key: WirelessAdbKey,
    /** 逐行日志（调用方负责脱敏）。 */
    private val log: (String) -> Unit = {},
) : Closeable {

    /** 报文头长度：version(1) + type(1) + payload(4)。 */
    private val headerSize = 6

    /** PeerInfo 的总长（type 1 字节 + 数据 8191 字节）。 */
    private val peerInfoSize = 8192

    /** 上限（AOSP 的 kMaxPayloadSize）。 */
    private val maxPayload = peerInfoSize * 2

    private var tlsSocket: SSLSocket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    private var context: PairingContext? = null

    /**
     * 执行配对。
     *
     * @throws WirelessAdbException 分类失败原因（端口不通 / TLS / 配对码错 / 服务端拒绝）
     */
    fun pair() {
        try {
            // 建连 + TLS 握手 + exporter 一起做：不同 conscrypt 实现必须配各自的 SSLContext，
            // 所以「换一条 exporter 路径」等于「重开一条 TLS 连接」（adbd 的配对端口在弹窗
            // 打开期间一直 listen，多连一次无害）。路径顺序与失败日志见 TlsExporter。
            val session = TlsExporter.open(
                host = host,
                port = port,
                key = key,
                log = log,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val tls = session.socket
            tlsSocket = tls
            input = DataInputStream(tls.inputStream)
            output = DataOutputStream(tls.outputStream)
            log("TLS 1.3 握手完成（自签证书，对端是 adbd）· exporter=" + session.pathId)

            val exporter = session.keyingMaterial
            val password = pairingCode.toByteArray(Charsets.US_ASCII) + exporter
            val pairing = PairingContext.create(password)
                ?: throw WirelessAdbException(
                    WirelessAdbError.NativeUnavailable,
                    "libadb.so 不可用（SPAKE2 上下文创建失败）",
                )
            context = pairing
            log("SPAKE2 上下文就绪（口令 = 配对码 + 64 字节 TLS exporter）")

            exchangeSpake2(pairing)
            exchangePeerInfo(pairing)
            log("配对完成：设备已把本应用的 adb 公钥写入 adb_keys")
        } catch (t: Throwable) {
            throw asWirelessError(t)
        } finally {
            // 配对码不需要显式擦除（String 不可变），但上下文一定要释放
            context?.destroy()
            context = null
            close()
        }
    }

    private fun exchangeSpake2(pairing: PairingContext) {
        writePacket(TYPE_SPAKE2, pairing.msg)
        val (type, payload) = readPacket()
        if (type != TYPE_SPAKE2) {
            throw WirelessAdbException(
                WirelessAdbError.PairingRefused,
                "对端回的报文类型不是 SPAKE2_MSG（" + type + "）",
            )
        }
        if (!pairing.initCipher(payload)) {
            throw WirelessAdbException(WirelessAdbError.PairingCodeRejected, "SPAKE2 协商失败")
        }
        log("SPAKE2 协商完成（会话密钥已派生）")
    }

    private fun exchangePeerInfo(pairing: PairingContext) {
        val buffer = ByteBuffer.allocate(peerInfoSize).order(ByteOrder.BIG_ENDIAN)
        buffer.put(PEER_INFO_RSA_PUB_KEY)
        val publicKey = key.adbPublicKey
        buffer.put(publicKey.copyOf(minOf(publicKey.size, peerInfoSize - 1)))
        // 其余字节保持 0（AOSP 的 PeerInfo 是定长结构）

        val encrypted = pairing.encrypt(buffer.array())
            ?: throw WirelessAdbException(WirelessAdbError.PairingRefused, "PeerInfo 加密失败")
        writePacket(TYPE_PEER_INFO, encrypted)

        val (type, payload) = readPacket()
        if (type != TYPE_PEER_INFO) {
            throw WirelessAdbException(
                WirelessAdbError.PairingRefused,
                "对端回的报文类型不是 PEER_INFO（" + type + "）",
            )
        }
        val decrypted = pairing.decrypt(payload)
            ?: throw WirelessAdbException(
                WirelessAdbError.PairingCodeRejected,
                "PeerInfo 解密失败（配对码不对）",
            )
        if (decrypted.size != peerInfoSize) {
            throw WirelessAdbException(
                WirelessAdbError.PairingRefused,
                "PeerInfo 长度异常：" + decrypted.size,
            )
        }
    }

    private fun writePacket(type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(headerSize).order(ByteOrder.BIG_ENDIAN)
            .put(VERSION)
            .put(type.toByte())
            .putInt(payload.size)
            .array()
        output!!.write(header)
        output!!.write(payload)
        output!!.flush()
    }

    private fun readPacket(): Pair<Int, ByteArray> {
        val headerBytes = ByteArray(headerSize)
        input!!.readFully(headerBytes)
        val buffer = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        val version = buffer.get()
        val type = buffer.get().toInt() and 0xFF
        val length = buffer.int
        if (version.toInt() != VERSION.toInt()) {
            throw WirelessAdbException(
                WirelessAdbError.PairingRefused,
                "配对协议版本不符：" + version + "（本端 " + VERSION + "）",
            )
        }
        if (length <= 0 || length > maxPayload) {
            throw WirelessAdbException(WirelessAdbError.PairingRefused, "报文长度非法：" + length)
        }
        val payload = ByteArray(length)
        input!!.readFully(payload)
        return type to payload
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        // createSocket(..., autoClose = true)：关掉 TLS socket 就会关掉底层 TCP
        runCatching { tlsSocket?.close() }
    }

    private companion object {

        /** 配对协议版本（AOSP kCurrentKeyHeaderVersion）。 */
        val VERSION: Byte = 1

        /** SPAKE2 消息。 */
        const val TYPE_SPAKE2: Int = 0

        /** PeerInfo。 */
        const val TYPE_PEER_INFO: Int = 1

        /** PeerInfo 里的公钥类型（ADB_RSA_PUB_KEY）。 */
        const val PEER_INFO_RSA_PUB_KEY: Byte = 0

        /** 连接超时：配对端口是本地回环，5 秒足够分辨"端口通了没有"。 */
        const val CONNECT_TIMEOUT_MS: Int = 5_000

        /** 读超时：SPAKE2 / PeerInfo 都是几百字节的小报文。 */
        const val READ_TIMEOUT_MS: Int = 10_000
    }
}

/** 把任意异常翻译成带分类的 [WirelessAdbException]（已分类的原样返回）。 */
internal fun asWirelessError(t: Throwable): WirelessAdbException {
    if (t is WirelessAdbException) return t
    return WirelessAdbException(
        WirelessAdbErrors.of(t),
        WirelessAdbRedaction.redact(t.message ?: t.javaClass.simpleName),
        t,
    )
}
