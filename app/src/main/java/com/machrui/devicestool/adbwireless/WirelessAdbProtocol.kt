package com.machrui.devicestool.adbwireless

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ADB 线协议（**纯函数**，单测做编码 / 解码 / 校验 / 分包）。
 *
 * 依据是 AOSP system/core/adb/protocol.h 与 Shizuku 的
 * manager/src/main/java/moe/shizuku/manager/adb/AdbProtocol.kt、AdbMessage.kt：
 *  - 报文头固定 24 字节，小端：command / arg0 / arg1 / data_length / data_crc32 / magic；
 *  - magic = command xor 0xFFFFFFFF（用来尽早发现字节序搞反）；
 *  - data_crc32 不是标准 CRC32，而是「逐字节无符号求和」（AOSP 的历史包袱）。
 *
 * 这一层能单测，是因为它完全不碰 socket：给一段字节，回一个结构体。
 */
internal object AdbProtocol {

    const val HEADER_LENGTH: Int = 24

    const val A_SYNC: Int = 0x434e5953
    const val A_CNXN: Int = 0x4e584e43
    const val A_AUTH: Int = 0x48545541
    const val A_OPEN: Int = 0x4e45504f
    const val A_OKAY: Int = 0x59414b4f
    const val A_CLSE: Int = 0x45534c43
    const val A_WRTE: Int = 0x45545257
    const val A_STLS: Int = 0x534c5453

    const val A_VERSION: Int = 0x01000000
    const val A_MAXDATA: Int = 4096
    const val A_STLS_VERSION: Int = 0x01000000

    const val ADB_AUTH_TOKEN: Int = 1
    const val ADB_AUTH_SIGNATURE: Int = 2
    const val ADB_AUTH_RSAPUBLICKEY: Int = 3

    /** adb 的「校验和」：逐字节无符号求和。 */
    fun checksum(data: ByteArray?): Int {
        if (data == null) return 0
        var sum = 0
        for (b in data) sum += (b.toInt() and 0xFF)
        return sum
    }

    /** magic = command 逐位取反。 */
    fun magic(command: Int): Int = command xor -0x1

    /** 命令码 → 名字（日志 / 单测断言用）。 */
    fun commandName(command: Int): String = when (command) {
        A_SYNC -> "A_SYNC"
        A_CNXN -> "A_CNXN"
        A_AUTH -> "A_AUTH"
        A_OPEN -> "A_OPEN"
        A_OKAY -> "A_OKAY"
        A_CLSE -> "A_CLSE"
        A_WRTE -> "A_WRTE"
        A_STLS -> "A_STLS"
        else -> "0x" + Integer.toHexString(command)
    }
}

/** 24 字节报文头（不含数据体）。 */
internal data class AdbMessageHeader(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val dataLength: Int,
    val dataChecksum: Int,
    val magic: Int,
) {

    /** 头是否自洽：magic 取反 + 长度非负。 */
    fun validate(): Boolean = magic == AdbProtocol.magic(command) && dataLength >= 0

    /** 命令名（日志用）。 */
    fun commandName(): String = AdbProtocol.commandName(command)

    /** 编码成 24 字节（小端）。 */
    fun encode(): ByteArray = ByteBuffer.allocate(AdbProtocol.HEADER_LENGTH)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(command)
        .putInt(arg0)
        .putInt(arg1)
        .putInt(dataLength)
        .putInt(dataChecksum)
        .putInt(magic)
        .array()

    companion object {

        /** 从 24 字节解码。 */
        fun decode(bytes: ByteArray, offset: Int = 0): AdbMessageHeader {
            val buffer = ByteBuffer.wrap(bytes, offset, AdbProtocol.HEADER_LENGTH)
                .order(ByteOrder.LITTLE_ENDIAN)
            return AdbMessageHeader(
                command = buffer.int,
                arg0 = buffer.int,
                arg1 = buffer.int,
                dataLength = buffer.int,
                dataChecksum = buffer.int,
                magic = buffer.int,
            )
        }
    }
}

/** 一条完整报文：头 + 数据体。 */
internal data class AdbFrame(val header: AdbMessageHeader, val data: ByteArray) {

    /** 编码（头 + 体），长度 / 校验和 / magic 一律按实际重算。 */
    fun encode(): ByteArray {
        val headerBytes = AdbMessageHeader(
            command = header.command,
            arg0 = header.arg0,
            arg1 = header.arg1,
            dataLength = data.size,
            dataChecksum = AdbProtocol.checksum(data),
            magic = AdbProtocol.magic(header.command),
        ).encode()
        return headerBytes + data
    }

    companion object {

        /** 造一条报文（自动算长度 / 校验和 / magic）。 */
        fun of(command: Int, arg0: Int, arg1: Int, data: ByteArray?): AdbFrame {
            val body = data ?: ByteArray(0)
            return AdbFrame(
                header = AdbMessageHeader(
                    command = command,
                    arg0 = arg0,
                    arg1 = arg1,
                    dataLength = body.size,
                    dataChecksum = AdbProtocol.checksum(body),
                    magic = AdbProtocol.magic(command),
                ),
                data = body,
            )
        }

        /** 造一条字符串载荷的报文（adb 会给字符串补一个 0 字节）。 */
        fun ofString(command: Int, arg0: Int, arg1: Int, data: String): AdbFrame =
            of(command, arg0, arg1, data.toByteArray() + byteArrayOf(0))

        /** 解析数据体为字符串（去掉尾部 0 字节）。 */
        fun text(frame: AdbFrame): String {
            val raw = frame.data
            var end = raw.size
            while (end > 0 && raw[end - 1] == 0.toByte()) end--
            return String(raw, 0, end)
        }
    }
}

/**
 * 载荷构造：服务名 / 命令串。
 *
 * shell: 开头的服务名有两种形态，区别决定我们能不能拿到退出码：
 *  - shell:<cmd>：ADB 传统模式，stdout/stderr 混在一个流里，没有退出码；
 *  - shell,v2,raw:<cmd>：Android 11+ 的 shell 协议 v2，分包带 stdout/stderr/exit 三种 id。
 *
 * 本应用优先用 v2（要判链路成败必须拿到退出码），对端不支持时退回 v1 并在结果里标
 * exitCode = null（页面显示「未知退出码」），而不是假装成功。
 */
internal object AdbServiceStrings {

    /** shell 协议 v2 的前缀。 */
    const val SHELL_V2_PREFIX: String = "shell,v2,raw:"

    /** 传统 shell 的前缀。 */
    const val SHELL_PREFIX: String = "shell:"

    /** host:: 连接横幅。 */
    fun connectBanner(host: String = "localhost"): String = "host::" + host

    /** v2 的 shell 服务名。 */
    fun shellV2(command: String): String = SHELL_V2_PREFIX + command

    /** v1 的 shell 服务名。 */
    fun shellRaw(command: String): String = SHELL_PREFIX + command

    /** 按设备能力选服务名（features 里有 shell_v2 才用 v2）。 */
    fun shell(features: Set<String>, command: String): String =
        if (features.contains("shell_v2")) shellV2(command) else shellRaw(command)

    /** 从 A_CNXN 横幅里解析 features=...（device::ro.product.name=x;features=cmd,shell_v2）。 */
    fun parseFeatures(banner: String): Set<String> {
        val marker = "features="
        val index = banner.indexOf(marker)
        if (index < 0) return emptySet()
        val tail = banner.substring(index + marker.length)
        return tail.substringBefore(';')
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
}

/**
 * shell 协议 v2 的分包（Android 11+）。
 *
 * 每条包 = 5 字节头（1 字节 id + 4 字节小端长度）+ 载荷：
 *  - id 0 STDIN / 1 STDOUT / 2 STDERR / 3 EXIT / 4 CLOSE_STDIN / 5 WINDOW_SIZE
 *  - EXIT 的载荷是 1 字节退出码（0..255）
 */
internal object ShellV2Packet {

    const val ID_STDIN: Int = 0
    const val ID_STDOUT: Int = 1
    const val ID_STDERR: Int = 2
    const val ID_EXIT: Int = 3
    const val ID_CLOSE_STDIN: Int = 4
    const val ID_WINDOW_SIZE: Int = 5

    /** 包头长度。 */
    const val HEADER_LENGTH: Int = 5

    /** 造一个包头。 */
    fun header(id: Int, length: Int): ByteArray = ByteBuffer.allocate(HEADER_LENGTH)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put(id.toByte())
        .putInt(length)
        .array()

    /** 解析包头 → (id, length)；长度非法（< 0）时抛 [WirelessAdbException]。 */
    fun parseHeader(bytes: ByteArray, offset: Int = 0): Pair<Int, Int> {
        require(bytes.size - offset >= HEADER_LENGTH) { "shell v2 包头不足 5 字节" }
        val buffer = ByteBuffer.wrap(bytes, offset, HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        val id = buffer.get().toInt() and 0xFF
        val length = buffer.int
        if (length < 0) {
            throw WirelessAdbException(
                WirelessAdbError.ShellUnavailable,
                "shell v2 包长度非法：" + length,
            )
        }
        return id to length
    }

    /** EXIT 包 → 退出码；不是 1 字节就当作「未知」（-1）。 */
    fun exitCode(payload: ByteArray): Int =
        if (payload.size == 1) payload[0].toInt() and 0xFF else -1

    /** id → 名字（日志用）。 */
    fun name(id: Int): String = when (id) {
        ID_STDIN -> "STDIN"
        ID_STDOUT -> "STDOUT"
        ID_STDERR -> "STDERR"
        ID_EXIT -> "EXIT"
        ID_CLOSE_STDIN -> "CLOSE_STDIN"
        ID_WINDOW_SIZE -> "WINDOW_SIZE"
        else -> "ID_" + id
    }
}

/**
 * 把 argv / env / 工作目录拼成一行 shell 命令（纯函数，单测逐条核对）。
 *
 * 为什么要拼成一行：adb shell 的服务名只接受一个字符串，没有 execv 语义。
 * 所以必须由设备端的 shell 再解析一遍 —— 每个参数都要按 POSIX 单引号转义，
 * 否则带空格 / 引号 / $ 的参数会被拆开，链路的 --profile=PATH 这类参数一旦被拆，
 * 二进制就会用错 profile 直接 panic。
 */
internal object WirelessAdbCommandLine {

    /** 单引号字符（用码点构造，避免源码里出现难读的转义）。 */
    private val SINGLE: Char = 39.toChar()

    /** 双引号字符（POSIX 里可以把单引号包进双引号）。 */
    private val DOUBLE: Char = 34.toChar()

    /** 不需要加引号的字符集（日志更可读）。 */
    private const val SAFE: String = "._-/=:@%+,"

    /** POSIX 单引号转义：a'b → 'a'\''b' 的等价写法 'a'"'"'b'。 */
    fun shQuote(value: String): String {
        if (value.isEmpty()) return SINGLE.toString() + SINGLE
        if (value.all { it.isLetterOrDigit() || SAFE.indexOf(it) >= 0 }) return value
        // 单引号里不能出现单引号：关引号 + 双引号包一个单引号 + 重开引号
        val escaped = value.replace(
            SINGLE.toString(),
            SINGLE.toString() + DOUBLE + SINGLE + DOUBLE + SINGLE,
        )
        return SINGLE + escaped + SINGLE
    }

    /**
     * 拼一行：[环境变量…] [cd 工作目录 &&] argv…。
     *
     * @param argv 入口 + 参数
     * @param env 环境变量（K=V 前缀形式，值会被转义）
     * @param workDir 非空时先 cd 过去（链路的工作目录决定它读哪个相对路径的配置）
     */
    fun line(
        argv: List<String>,
        env: Map<String, String> = emptyMap(),
        workDir: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        if (!workDir.isNullOrBlank()) {
            // 用 cd -- 防止以 - 开头的目录名被当成选项
            parts += "cd -- " + shQuote(workDir) + " &&"
        }
        env.forEach { (key, value) -> parts += key + "=" + shQuote(value) }
        parts += argv.joinToString(" ") { shQuote(it) }
        return parts.joinToString(" ")
    }

    /** 把 stdin 原样写到远端路径（二进制搬运用；字节走 stdin，不经过命令行）。 */
    fun writeFile(path: String): String = "cat > " + shQuote(path)

    /** 回读字节数（校验搬运完整性）。 */
    fun fileSize(path: String): String = "wc -c < " + shQuote(path)
}
