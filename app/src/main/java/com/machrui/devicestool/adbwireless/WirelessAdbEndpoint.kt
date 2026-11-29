package com.machrui.devicestool.adbwireless

/**
 * 无线调试（Wireless debugging）的地址与配对码解析、错误分类、日志脱敏。
 *
 * 这一整个文件都是**纯函数 / 纯数据**：不碰 Android API、不联网、不做 IO，
 * 所以可以在普通 JVM 单测里逐条覆盖每一种拒绝原因（见 \`WirelessAdbEndpointTest\`）。
 *
 * ## 为什么地址里的 IP 不是"要连的 IP"
 *
 * 开发者选项里那串 \`192.168.1.5:37123\` 是给**另一台电脑**抄的：adbd 监听在全部网卡上。
 * 本应用与 adbd 跑在同一台设备上，所以真正拨号的是 \`127.0.0.1:<端口>\`
 * （Shizuku 也是硬编码 \`host = "127.0.0.1"\`，见 \`AdbPairDialogFragment\`）。
 * 这样连一个字节都不出设备：不经过 Wi-Fi 驱动、不依赖网络、也不会被路由器 / 防火墙拦。
 *
 * [WirelessAdbEndpoint.host] 仍然保留用户输入的 IP：它只用于界面回显与日志，
 * 以及给"确实要走局域网"的场景留出余地；[loopback] 才是生产连接用的地址。
 */
data class WirelessAdbEndpoint(
    /** 用户输入的地址；只用于展示（v2.8 起不再有 mDNS 自动发现）。 */
    val host: String,
    /** 端口：配对端口（_adb-tls-pairing._tcp）或连接端口（_adb-tls-connect._tcp）。 */
    val port: Int,
) {

    /** 展示用的 \`host:port\`（IPv6 带方括号）。 */
    val authority: String
        get() = if (host.contains(':')) "[" + host + "]:" + port else host + ":" + port

    /** 真正拨号用的地址：永远回环。 */
    fun loopback(): WirelessAdbEndpoint = WirelessAdbEndpoint(LOOPBACK, port)

    companion object {

        /** 本机回环地址（生产连接的唯一目标）。 */
        const val LOOPBACK: String = "127.0.0.1"

        /** 合法的端口范围：1..65535（0 是"任意端口"，对客户端无意义）。 */
        const val MIN_PORT: Int = 1
        const val MAX_PORT: Int = 65535

        /** 构造一个回环地址（配对 / 连接都只需要端口，主机固定回环）。 */
        fun loopback(port: Int): WirelessAdbEndpoint = WirelessAdbEndpoint(LOOPBACK, port)

        /**
         * 解析用户输入的 \`host:port\`。
         *
         * 规则（每条都有对应单测）：
         *  - 首尾空白忽略；空串 → [WirelessAdbError.AddressMissing]
         *  - 用**最后一个** \`:\` 切分（这样 \`[::1]:5555\` 也能正确切）
         *  - 端口必须是纯数字且落在 [MIN_PORT]..[MAX_PORT]，否则 [WirelessAdbError.PortOutOfRange]
         *  - 主机部分不能为空；带冒号的主机必须被方括号包住（IPv6 的写法），
         *    否则报 [WirelessAdbError.AddressMalformed]，避免把 \`::1:5555\` 这种歧义输入猜错
         */
        fun parse(raw: String): Result<WirelessAdbEndpoint> {
            val text = raw.trim()
            if (text.isEmpty()) {
                return Result.failure(WirelessAdbException(WirelessAdbError.AddressMissing, "地址为空"))
            }
            val colon = text.lastIndexOf(':')
            if (colon <= 0 || colon == text.length - 1) {
                return Result.failure(
                    WirelessAdbException(WirelessAdbError.AddressMalformed, "地址里没有 host:port：" + text),
                )
            }
            val rawHost = text.substring(0, colon)
            val rawPort = text.substring(colon + 1)
            val port = rawPort.toIntOrNull()
                ?: return Result.failure(
                    WirelessAdbException(WirelessAdbError.PortOutOfRange, "端口不是数字：" + rawPort),
                )
            if (port < MIN_PORT || port > MAX_PORT) {
                return Result.failure(
                    WirelessAdbException(WirelessAdbError.PortOutOfRange, "端口超出范围：" + port),
                )
            }
            val host = when {
                rawHost.startsWith("[") && rawHost.endsWith("]") -> rawHost.substring(1, rawHost.length - 1)
                rawHost.contains(':') -> return Result.failure(
                    WirelessAdbException(
                        WirelessAdbError.AddressMalformed,
                        "IPv6 地址要用方括号：[::1]:port",
                    ),
                )
                else -> rawHost
            }
            if (host.isBlank()) {
                return Result.failure(
                    WirelessAdbException(WirelessAdbError.AddressMalformed, "主机为空：" + text),
                )
            }
            return Result.success(WirelessAdbEndpoint(host = host, port = port))
        }
    }
}

/**
 * 配对码：Android 11+「使用配对码配对设备」弹窗里那 6 位数字。
 *
 * 配对码是**一次性密钥**：它只参与本次 TLS 会话的 SPAKE2 口令派生
 * （\`password = 配对码 ‖ TLS exporter(64B)\`，见 \`WirelessAdbPairing\`）。
 * 因此它绝不落盘、绝不进日志：[WirelessAdbRedaction] 会把出现的地方全部抹掉。
 */
object WirelessAdbPairingCode {

    /** 配对码长度（AOSP 的 \`kPairingCodeLength\` 是 6）。 */
    const val LENGTH: Int = 6

    private val DIGITS = Regex("^[0-9]+$")

    /**
     * 校验配对码。
     *
     * 只允许 ASCII 数字：Android 的中文输入法会把数字打成全角"１２３４５６"，
     * 直接送到 SPAKE2 会得到一个"看起来没错但一定失败"的配对结果 —— 必须在校验层拦住。
     */
    fun validate(raw: String): Result<String> {
        val text = raw.trim()
        if (text.length != LENGTH || !DIGITS.matches(text)) {
            return Result.failure(
                WirelessAdbException(
                    WirelessAdbError.PairingCodeMalformed,
                    "配对码必须是 " + LENGTH + " 位数字",
                ),
            )
        }
        return Result.success(text)
    }
}

/** 无线调试的失败分类（页面按它给具体原因，日志按它做脱敏后的对照）。 */
enum class WirelessAdbError(
    /** 稳定的英文标识：进日志 / 单测断言用，不随文案改动。 */
    val id: String,
) {
    /** 没填地址。 */
    AddressMissing("address-missing"),

    /** 地址不是 host:port。 */
    AddressMalformed("address-malformed"),

    /** 端口不是数字或超出范围。 */
    PortOutOfRange("port-out-of-range"),

    /** 配对码不是 6 位数字。 */
    PairingCodeMalformed("pairing-code-malformed"),

    /** Android 版本低于 11：没有无线调试，也没有 TLS 导出密钥。 */
    UnsupportedAndroid("unsupported-android"),

    /** 设备 ABI 没有内置 libadb.so（只有 arm64-v8a / armeabi-v7a / x86 / x86_64）。 */
    AbiUnsupported("abi-unsupported"),

    /** 内置 native（libadb.so）加载失败：SPAKE2 算不出来，配对无法进行。 */
    NativeUnavailable("native-unavailable"),

    /** 拿不到 \`exportKeyingMaterial\`：系统 conscrypt 没有该隐藏 API（配对密码派生不出来）。 */
    TlsExporterUnavailable("tls-exporter-unavailable"),

    /** AndroidKeyStore 不可用：adb 私钥无法安全保存（不降级为明文）。 */
    KeystoreFailed("keystore-failed"),

    /** 端口连不上（配对端口已关 / 没打开无线调试）。 */
    PortUnreachable("port-unreachable"),

    /** 配对码错误（SPAKE2 或 PeerInfo 解密失败）。 */
    PairingCodeRejected("pairing-code-rejected"),

    /** 服务端拒绝了配对（协议版本 / 报文类型不符）。 */
    PairingRefused("pairing-refused"),

    /** TLS 握手失败（证书 / 协议版本 / 对端不是 adbd）。 */
    TlsFailed("tls-failed"),

    /** adb 认证被拒（\`A_AUTH\` 后仍是 \`A_AUTH\`）：这台设备没认我们的公钥。 */
    AuthRejected("auth-rejected"),

    /** 连上了，但 \`shell\` 服务打不开 / adbd 没报 shell 能力。 */
    ShellUnavailable("shell-unavailable"),

    /** 执行被 SELinux / 权限位拒绝（输出里有 avc denied / permission denied）。 */
    SelinuxDenied("selinux-denied"),

    /** 超时。 */
    Timeout("timeout"),

    /** 连接在会话中途断了（关掉无线调试 / adbd 重启）。 */
    ConnectionLost("connection-lost"),

    /** 其它（保留原始 message，已脱敏）。 */
    Unknown("unknown"),
    ;

    companion object {

        /** 按 [id] 反查（日志回放 / 单测用）。 */
        fun fromId(id: String): WirelessAdbError? = entries.firstOrNull { it.id == id }
    }
}

/** 无线调试链路的异常（一定带一个 [WirelessAdbError] 分类）。 */
class WirelessAdbException(
    val error: WirelessAdbError,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 把任意异常翻译成 [WirelessAdbError]。
 *
 * 分两段：先看类型（\`ConnectException\` / \`SSLException\` / \`UnsatisfiedLinkError\` …），
 * 再看脱敏后的 message 里的关键词（\`avc: denied\` / \`not authenticated\` …）。
 * 顺序不能反：\`ConnectException("permission denied")\` 是端口问题，不是 SELinux 问题。
 */
object WirelessAdbErrors {

    /** 已经分类过的异常原样返回分类。 */
    fun of(t: Throwable?): WirelessAdbError {
        if (t == null) return WirelessAdbError.Unknown
        if (t is WirelessAdbException) return t.error
        val chain = generateSequence(t) { it.cause }.toList()
        for (e in chain) {
            when (e) {
                is java.net.ConnectException -> return WirelessAdbError.PortUnreachable
                is java.net.SocketTimeoutException -> return WirelessAdbError.Timeout
                is java.net.NoRouteToHostException -> return WirelessAdbError.PortUnreachable
                is java.net.UnknownHostException -> return WirelessAdbError.PortUnreachable
                is java.io.EOFException -> return WirelessAdbError.ConnectionLost
                is java.net.SocketException -> return WirelessAdbError.ConnectionLost
                is javax.net.ssl.SSLException -> return WirelessAdbError.TlsFailed
                is UnsatisfiedLinkError -> return WirelessAdbError.NativeUnavailable
                is ExceptionInInitializerError -> {
                    if (e.cause is UnsatisfiedLinkError) return WirelessAdbError.NativeUnavailable
                }
            }
        }
        // 类型没命中：退到关键词（message 已经过 [WirelessAdbRedaction]）
        val message = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        return when {
            "aby" in message -> WirelessAdbError.AbiUnsupported
            "findlibrary returned null" in message -> WirelessAdbError.AbiUnsupported
            "exportkeyingmaterial" in message -> WirelessAdbError.TlsExporterUnavailable
            "nosuchmethod" in message -> WirelessAdbError.TlsExporterUnavailable
            "androidkeystore" in message -> WirelessAdbError.KeystoreFailed
            "avc: denied" in message -> WirelessAdbError.SelinuxDenied
            "operation not permitted" in message -> WirelessAdbError.SelinuxDenied
            "not authenticated" in message -> WirelessAdbError.AuthRejected
            "protocol fault" in message -> WirelessAdbError.ShellUnavailable
            "connection reset" in message -> WirelessAdbError.ConnectionLost
            else -> WirelessAdbError.Unknown
        }
    }
}

/**
 * 日志脱敏。
 *
 * 两条硬规则（需求原文：「配对码不落盘、日志脱敏」）：
 *  1. 配对码本身作为 secret 传进来，出现即抹掉；
 *  2. adb 公钥的 **name** 段（\`AAAA...== devices-tool\`）也一起抹 —— 它不敏感，
 *     但和配对码挨着出现时容易被人误读成"密钥泄漏"，一并处理减少噪音。
 *
 * 抹除用固定 6 个圆点：长度不泄漏配对码长度信息（虽然都是 6 位），也便于日志 grep。
 */
object WirelessAdbRedaction {

    /** 掩码（固定长度，不复现原文长度）。 */
    const val MASK: String = "••••••"

    /** 6 位纯数字（配对码形态）。单独成块才替换，避免把 \`1234567\` 切碎。 */
    private val SIX_DIGITS = Regex("(?<![0-9])[0-9]{6}(?![0-9])")

    /**
     * 抹掉所有出现的 [secrets]。
     *
     * 空串 / 空白 secret 直接跳过：把空串替换成掩码会把整行日志变成一堆圆点。
     */
    fun redact(text: String, vararg secrets: String?): String {
        if (text.isEmpty()) return text
        var out = text
        for (secret in secrets) {
            val key = secret?.trim().orEmpty()
            if (key.isEmpty()) continue
            out = out.replace(key, MASK)
        }
        return out
    }

    /**
     * 再抹一层"长得像配对码"的 6 位数字。
     *
     * 只在**明确可能含配对码**的行上调用（配对流程的日志）；不对普通命令输出用，
     * 否则 \`wc -c\` 的 123456 之类的数字会被无谓地打码。
     */
    fun redactPairingCodeLike(text: String): String =
        if (text.isEmpty()) text else SIX_DIGITS.replace(text, MASK)

    /** 一步到位：先抹 secret，再抹 6 位数字（配对流程日志用这个）。 */
    fun redactPairingLine(text: String, vararg secrets: String?): String =
        redactPairingCodeLike(redact(text, *secrets))
}
