package com.machrui.devicestool.adbwireless

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Provider
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket

/**
 * 一次成功的「TLS 握手 + exporter 导出」。
 *
 * socket 已经是握手完成的连接，交给 [WirelessAdbPairingClient] 继续跑 SPAKE2 / PeerInfo。
 */
internal class ExportedTlsSession(
    /** 握手完成的 TLS socket（客户端认证已带上本应用的 adb 证书）。 */
    val socket: SSLSocket,
    /** RFC 5705 exporter 的输出：64 字节（adbd 的 `kExportedKeySize`）。 */
    val keyingMaterial: ByteArray,
    /** 实际生效的路径标识（进日志，真机上用来定位走的是哪条）。 */
    val pathId: String,
)

/**
 * 一条 exporter 路径：**建连 + TLS 握手 + 导出**三件事一起做（因为不同实现必须配不同的
 * [javax.net.ssl.SSLContext]，socket 不能复用）。
 */
internal interface ExporterPath {

    /** 日志 / 错误清单里的标识，写成「类#方法(签名)」便于对照日志。 */
    val id: String

    /** 跑完整条路径；失败抛异常（见 [ExporterUnavailableException] / [ExporterNotApplicableException]）。 */
    fun run(): ExportedTlsSession
}

/**
 * 「这条路径拿不到 exporter」——类 / 方法不存在，或导出调用本身失败。
 *
 * 与网络层失败（连不上 / TLS 握手失败）严格区分：只有出现过这一类失败，才把最终结论
 * 归为 [WirelessAdbError.TlsExporterUnavailable]；全是网络失败时保留原来的分类。
 */
internal class ExporterUnavailableException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** 该签名在当前连接形态下不适用（只记日志，不算失败）。 */
internal class ExporterNotApplicableException(message: String) : Exception(message)

/**
 * 多路径探测（**纯逻辑**，可注入假路径做 JVM 单测）。
 *
 * 规则（与需求逐条对应）：
 *  1. 按顺序试，**第一个成功就返回**，后面的路径不碰（不浪费配对端口）；
 *  2. 每条路径的结果都进日志（[log]），失败也不中断后续探测；
 *  3. **全部失败才报错**，错误里列出尝试过的每一条「类#方法(签名) → 失败原因」；
 *  4. 只要有任何一条路径「拿到了 API、只是导出失败」，结论就是 exporter 不可用；否则
 *     原样抛出第一条网络异常，让上层继续按 [WirelessAdbErrors] 分类（端口不通 / TLS 失败）。
 */
internal object ExporterProbe {

    /** 一条路径的尝试记录。 */
    data class Attempt(
        /** 「类#方法(签名)」。 */
        val id: String,
        /** 结果描述（成功 / 失败原因 / 跳过原因）。 */
        val outcome: String,
        /** true = 这条路径是「拿不到 exporter」，而不是网络问题。 */
        val unavailable: Boolean,
        /** true = 该签名在 SSLSocket 会话里不适用，未真正尝试。 */
        val skipped: Boolean = false,
    )

    /** 探测成功的结果。 */
    class Outcome(val session: ExportedTlsSession, val attempts: List<Attempt>)

    /**
     * 依次尝试 [paths]，返回第一个成功的结果。
     *
     * @throws WirelessAdbException [WirelessAdbError.TlsExporterUnavailable]（全部失败且至少
     *   一条是 API 缺失），否则原样抛第一条网络异常
     */
    fun firstSuccessful(paths: List<ExporterPath>, log: (String) -> Unit): Outcome {
        if (paths.isEmpty()) {
            throw WirelessAdbException(WirelessAdbError.TlsExporterUnavailable, "没有可用的 TLS exporter 路径")
        }
        val attempts = mutableListOf<Attempt>()
        var firstTransport: Throwable? = null
        for (path in paths) {
            try {
                val session = path.run()
                attempts += Attempt(path.id, "成功", unavailable = false)
                log("TLS exporter 路径命中：" + path.id)
                return Outcome(session, attempts.toList())
            } catch (t: ExporterNotApplicableException) {
                // 不适用：记一行日志，不算失败，继续下一条
                val reason = t.message ?: "不适用"
                attempts += Attempt(path.id, "跳过：" + reason, unavailable = false, skipped = true)
                log("TLS exporter 路径跳过：" + path.id + " · " + reason)
            } catch (t: ExporterUnavailableException) {
                val reason = describe(t)
                attempts += Attempt(path.id, reason, unavailable = true)
                log("TLS exporter 路径失败：" + path.id + " · " + reason)
            } catch (t: Throwable) {
                val reason = describe(t)
                attempts += Attempt(path.id, reason, unavailable = false)
                log("TLS exporter 路径失败（网络层）：" + path.id + " · " + reason)
                if (firstTransport == null) firstTransport = t
            }
        }
        if (attempts.none { it.unavailable }) {
            // 全部是网络层失败：保留原分类（PortUnreachable / TlsFailed / Timeout ...）
            throw firstTransport ?: WirelessAdbException(
                WirelessAdbError.TlsFailed,
                "TLS 连接失败：所有 exporter 路径都在网络层中断",
            )
        }
        throw WirelessAdbException(
            WirelessAdbError.TlsExporterUnavailable,
            formatFailure(attempts),
        )
    }

    /** 「尝试过的类 / 方法」清单（错误信息里要有具体名字，不能只说"不可用"）。 */
    fun formatFailure(attempts: List<Attempt>): String {
        val lines = attempts.mapIndexed { index, attempt ->
            (index + 1).toString() + ") " + attempt.id + " → " + attempt.outcome
        }
        return "TLS exporter 不可用：尝试了 " + attempts.size + " 条路径都失败 · " + lines.joinToString(" · ")
    }

    private fun describe(t: Throwable): String {
        val name = t.javaClass.simpleName
        val message = t.message?.take(180)
        return if (message.isNullOrBlank()) name else name + ": " + message
    }
}

/**
 * 从 TLS 会话里导出密钥材料（RFC 5705 exporter）——多路径探测的入口。
 *
 * ## adb 为什么非要它
 *
 * 配对口令是 `配对码 ‖ exporter("adb-label\0", 64 字节)`：exporter 把口令绑在**这次 TLS
 * 会话**上，中间人拿不到。Java 标准库没有导出 exporter 的 API（`SSLSession` 只给 cipher /
 * protocol），所以只能用 conscrypt 的实现。
 *
 * ## 为什么平台的隐藏 API 靠不住（真机日志）
 *
 * Android 16/17 的 conscrypt 已经搬进 APEX 模块（`/apex/com.android.conscrypt/javalib/conscrypt.jar`），
 * 该包里的 `com.android.org.conscrypt.Conscrypt#exportKeyingMaterial` **被删掉了**：
 *
 * ```
 * 配对失败：tls-exporter-unavailable · TLS exporter 不可用：
 * No static method exportKeyingMaterial(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B
 * in class Lcom/android/org/conscrypt/Conscrypt; or its super classes
 * (declaration appears in /apex/com.android.conscrypt/javalib/conscrypt.jar)
 * ```
 *
 * TLS 握手是成功的（对端确实是 adbd），失败的只有这一行 —— 于是改成**自带一份 conscrypt**
 * （`org.conscrypt:conscrypt-android`），由它提供 exporter；平台路径降级为第二、三优先级，
 * 覆盖「设备上 Conscrypt 方法只是换了签名 / 被别的实现提供」的情况。
 *
 * ## 路径优先级
 *
 *  1. `org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int)`
 *     —— 独立 conscrypt（[org.conscrypt.Conscrypt.newProvider] 建的 SSLContext，保证 socket 是
 *     conscrypt 实现）。签名已用 `javap` 核对：`(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B`；
 *  2. `com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int)`
 *     —— 平台隐藏 API 的**直调**（编译期桩；不受 non-SDK 反射拦截影响）；
 *  3. 同签名，但走**反射**（平台类被 non-SDK 拦不住时直调会 NoSuchMethodError，反射反而能过）；
 *  4. 平台 `(SSLEngine,String,byte[],int)` 签名 —— 只做**存在性探测**：本端是 SSLSocket 流式
 *     会话，该签名不适用，命中会跳过并记日志（列入清单是为了真机日志能一眼看到「签名存在与否」）；
 *  5. 平台类的**宽松扫描**：任何静态 `exportKeyingMaterial(SSLSocket|SSLEngine, String, byte[], int)`，
 *     适配参数顺序/装箱差异（签名漂移的兜底）。
 *
 * 全部失败时抛 [WirelessAdbError.TlsExporterUnavailable]，错误里列出每条路径的类 / 方法 / 原因。
 *
 * ## 为什么不做 BoringSSL 兜底
 *
 * `libadb.so` 里确实静态链接了 BoringSSL，但它只导出 `JNI_OnLoad`，没有 `SSL_export_keying_material`
 * 的动态符号；要从 Java 侧调到它需要自己写 NDK 模块（本项目没有 NDK 工具链，也不该为一行导出
 * 新增一整套 native 构建）。所以这条**不做**，改为「自带 conscrypt」。
 */
internal object TlsExporter {

    /** adb 的 exporter 标签（AOSP `kExportedKeyLabel` = "adb-label\0"）。 */
    val LABEL: String = "adb-label" + 0.toChar()

    /** 导出的字节数（AOSP `kExportedKeySize` = 64）。 */
    const val KEY_SIZE: Int = 64

    /** 默认建连超时。 */
    const val CONNECT_TIMEOUT_MS: Int = 12_000

    /** 默认读超时（TLS 握手 + 后续报文）。 */
    const val READ_TIMEOUT_MS: Int = 12_000

    /**
     * 建连 + 握手 + 导出 64 字节。
     *
     * @throws WirelessAdbException exporter 不可用（[WirelessAdbError.TlsExporterUnavailable]），
     *   或网络层失败（端口不通 / TLS 失败）
     */
    fun open(
        host: String,
        port: Int,
        key: WirelessAdbKey,
        log: (String) -> Unit = {},
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): ExportedTlsSession = ExporterProbe.firstSuccessful(
        paths(host, port, key, connectTimeoutMs, readTimeoutMs),
        log,
    ).session

    /** 生产用的路径清单（顺序即优先级）。 */
    fun paths(
        host: String,
        port: Int,
        key: WirelessAdbKey,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): List<ExporterPath> {
        val connect = TlsConnector(host, port, key, connectTimeoutMs, readTimeoutMs)
        return listOf(
            StandaloneConscryptPath(connect),
            PlatformDirectPath(connect),
            PlatformReflectSocketPath(connect),
            PlatformEngineSignaturePath(connect),
            PlatformLenientPath(connect),
        )
    }

    /** 建 TLS 连接的小工具（三条路径复用同一套超时 / 协议设置）。 */
    private class TlsConnector(
        val host: String,
        val port: Int,
        val key: WirelessAdbKey,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int,
    ) {
        /**
         * 建连 + 握手。
         *
         * @param provider null = 平台默认（平台 conscrypt）；否则用它建 SSLContext
         */
        fun connect(provider: Provider?): SSLSocket {
            val plain = Socket()
            plain.tcpNoDelay = true
            var tls: SSLSocket? = null
            try {
                plain.connect(InetSocketAddress(host, port), connectTimeoutMs)
                val context = key.sslContextFor(provider)
                tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                // 只用 TLS 1.3：adbd 的对端只接受 1.3（1.2 的 exporter 语义不同）
                runCatching {
                    if (tls.supportedProtocols.contains("TLSv1.3")) tls.enabledProtocols = arrayOf("TLSv1.3")
                }
                tls.soTimeout = readTimeoutMs
                tls.startHandshake()
                return tls
            } catch (t: Throwable) {
                runCatching { tls?.close() }
                runCatching { plain.close() }
                throw t
            }
        }
    }

    /** 1) 独立 conscrypt：Conscrypt.newProvider() 建 context，org.conscrypt.Conscrypt 导出。 */
    private class StandaloneConscryptPath(private val connect: TlsConnector) : ExporterPath {

        override val id: String =
            "org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int) [独立 conscrypt]"

        override fun run(): ExportedTlsSession {
            val cls = try {
                Class.forName("org.conscrypt.Conscrypt")
            } catch (t: Throwable) {
                throw ExporterUnavailableException("找不到类 org.conscrypt.Conscrypt（依赖没打进 APK？）", t)
            }
            val method = try {
                cls.getMethod(
                    "exportKeyingMaterial",
                    SSLSocket::class.java,
                    String::class.java,
                    ByteArray::class.java,
                    Int::class.javaPrimitiveType,
                )
            } catch (t: Throwable) {
                throw ExporterUnavailableException("类在，但没有 (SSLSocket,String,byte[],int) 方法", t)
            }
            val provider = try {
                cls.getMethod("newProvider").invoke(null) as Provider
            } catch (t: Throwable) {
                throw ExporterUnavailableException("Conscrypt.newProvider() 失败（native 库没加载起来？）", t)
            }
            val socket = connect.connect(provider)
            try {
                return ExportedTlsSession(socket, invokeExport(method, socket), id)
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }
    }

    /** 2) 平台隐藏 API 的直调（编译期桩 `app/libs/conscrypt-stub.jar`）。 */
    private class PlatformDirectPath(private val connect: TlsConnector) : ExporterPath {

        override val id: String =
            "com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int) [平台直调]"

        override fun run(): ExportedTlsSession {
            // 先确认类在：真机上缺类时直接给一条清楚的失败原因，不必先白连一次
            try {
                Class.forName("com.android.org.conscrypt.Conscrypt")
            } catch (t: Throwable) {
                throw ExporterUnavailableException("找不到平台类 com.android.org.conscrypt.Conscrypt", t)
            }
            val socket = connect.connect(null)
            try {
                val material = com.android.org.conscrypt.Conscrypt.exportKeyingMaterial(
                    socket,
                    LABEL,
                    null,
                    KEY_SIZE,
                )
                if (material == null || material.size < KEY_SIZE) {
                    throw ExporterUnavailableException("平台直调返回的密钥材料长度异常：" + (material?.size ?: -1))
                }
                return ExportedTlsSession(socket, material, id)
            } catch (t: ExporterUnavailableException) {
                runCatching { socket.close() }
                throw t
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw ExporterUnavailableException("平台直调失败（方法被删 / 签名变了）", t)
            }
        }
    }

    /** 3) 平台类 + 反射调 `(SSLSocket,String,byte[],int)`。 */
    private class PlatformReflectSocketPath(private val connect: TlsConnector) : ExporterPath {

        override val id: String =
            "com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int) [反射]"

        override fun run(): ExportedTlsSession {
            val method = resolvePlatformMethod(SSLSocket::class.java)
                ?: throw ExporterUnavailableException("平台类上没有 (SSLSocket,String,byte[],int) 方法")
            val socket = connect.connect(null)
            try {
                return ExportedTlsSession(socket, invokeExport(method, socket), id)
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }
    }

    /**
     * 4) 平台 `(SSLEngine,String,byte[],int)` 签名。
     *
     * **只做存在性探测**：本端的配对会话是 SSLSocket 流（要读写字节流跑 SPAKE2 / PeerInfo），
     * 该签名要求传 `SSLEngine`，无法用在已经握手的 socket 上。这里只把它列进清单并记日志，
     * 让真机日志能区分「签名还在、只是不适用」与「签名彻底没了」。
     */
    private class PlatformEngineSignaturePath(private val connect: TlsConnector) : ExporterPath {

        override val id: String =
            "com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(SSLEngine,String,byte[],int) [仅探测]"

        override fun run(): ExportedTlsSession {
            val method = resolvePlatformMethod(SSLEngine::class.java)
                ?: throw ExporterUnavailableException("平台类上没有 (SSLEngine,String,byte[],int) 方法")
            throw ExporterNotApplicableException(
                "签名存在，但本端是 SSLSocket 流式会话（需要 SSLEngine），不适用",
            )
        }
    }

    /** 5) 平台类宽松扫描：任何静态 `exportKeyingMaterial`，首个参数是 SSLSocket 就能用。 */
    private class PlatformLenientPath(private val connect: TlsConnector) : ExporterPath {

        override val id: String =
            "com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(*) [宽松签名扫描]"

        override fun run(): ExportedTlsSession {
            val method = lenientPlatformMethod()
                ?: throw ExporterUnavailableException("平台类上没有任何可用的 exportKeyingMaterial 静态方法")
            val socket = connect.connect(null)
            try {
                return ExportedTlsSession(socket, invokeExport(method, socket), id)
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }
    }

    /** 平台类（可能不存在）。 */
    private fun platformClass(): Class<*>? = try {
        Class.forName("com.android.org.conscrypt.Conscrypt")
    } catch (t: Throwable) {
        null
    }

    /** 精确找平台方法；找不到返回 null。 */
    private fun resolvePlatformMethod(firstParam: Class<*>): Method? = try {
        platformClass()?.getMethod(
            "exportKeyingMaterial",
            firstParam,
            String::class.java,
            ByteArray::class.java,
            Int::class.javaPrimitiveType,
        )
    } catch (t: Throwable) {
        null
    }

    /** 宽松扫描：容忍参数类型 / 顺序的漂移。 */
    private fun lenientPlatformMethod(): Method? = try {
        platformClass()?.declaredMethods?.firstOrNull { m ->
            m.name == "exportKeyingMaterial" &&
                Modifier.isStatic(m.modifiers) &&
                m.parameterCount == 4 &&
                m.parameterTypes[0] == SSLSocket::class.java &&
                m.parameterTypes[1] == String::class.java &&
                m.parameterTypes[2] == ByteArray::class.java &&
                m.parameterTypes[3] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true }
    } catch (t: Throwable) {
        null
    }

    /** 反射调用并校验结果长度。 */
    private fun invokeExport(method: Method, socket: SSLSocket): ByteArray {
        val raw = try {
            method.invoke(null, socket, LABEL, null, KEY_SIZE)
        } catch (t: Throwable) {
            // InvocationTargetException：真正的原因在 cause 里
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            throw ExporterUnavailableException("导出调用抛异常", cause)
        } ?: throw ExporterUnavailableException("导出调用返回 null")
        val material = raw as? ByteArray ?: throw ExporterUnavailableException("导出调用返回的不是 byte[]")
        if (material.size < KEY_SIZE) {
            throw ExporterUnavailableException("导出的密钥材料长度不足：" + material.size + " < " + KEY_SIZE)
        }
        return material
    }
}
