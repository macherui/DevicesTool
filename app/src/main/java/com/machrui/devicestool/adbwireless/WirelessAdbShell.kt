package com.machrui.devicestool.adbwireless

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/**
 * 一次命令执行的结果。
 *
 * @param exitCode 退出码。shell 协议 v2 才有；退回 v1 时为 **null**（页面显示「未知」，不假装成功）
 * @param stdout stdout 全文（v1 时 stdout 与 stderr 混在一起）
 * @param stderr stderr 全文（v1 时为空）
 * @param timedOut 是否超时（超时后连接会被丢弃：adb 流没有「中断单条命令」的语义）
 */
data class WirelessAdbExecResult(
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val features: Set<String>,
) {
    /** 是否成功（退出码 0；未知退出码一律不算成功）。 */
    val isSuccess: Boolean get() = exitCode == 0
}

/**
 * adb 客户端（连接 + 执行命令）。
 *
 * ## 连接时序（与 AOSP adb 的 host 侧一致）
 *
 * host 先发 A_CNXN(version, maxdata, "host::…")；Android 9+ 的 adbd 会回 A_STLS，
 * 于是双方在本连接上做 TLS 1.3 握手（客户端证书 = 我们的 adb 公钥），
 * 握手完成后 adbd 才发 A_CNXN 带设备横幅（features=…）。
 * 之后每条命令是一次 A_OPEN(服务名) → A_OKAY → 若干 A_WRTE → A_CLSE。
 *
 * ## 为什么用 shell,v2,raw:
 *
 * 传统 shell:<cmd> 把 stdout/stderr 混成一条流且没有退出码，链路的成败就判不出来。
 * Android 11+ 的 shell 协议 v2 把输出分包（STDOUT/STDERR/EXIT），EXIT 包里是 1 字节退出码。
 * 设备横幅里没有 shell_v2 时才退回 v1（此时 stdin 也不可用，二进制搬不上去）。
 */
@RequiresApi(Build.VERSION_CODES.R)
internal class WirelessAdbShellClient(
    private val host: String,
    private val port: Int,
    private val key: WirelessAdbKey,
    private val log: (String) -> Unit = {},
) : Closeable {

    private var rawSocket: Socket? = null
    private var tlsSocket: SSLSocket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null

    private var nextLocalId: Int = 1

    /** 设备横幅里解析出的 features（shell_v2 / cmd / ls_v2 …）。 */
    var features: Set<String> = emptySet()
        private set

    /** 设备横幅（日志用；不含敏感信息）。 */
    var banner: String = ""
        private set

    /** 是否支持 shell 协议 v2（决定能不能拿退出码 / 能不能推二进制）。 */
    val supportsShellV2: Boolean get() = features.contains("shell_v2")

    /**
     * 建立连接。
     *
     * @throws WirelessAdbException 端口不通 / TLS 失败 / 认证被拒
     */
    fun connect() {
        try {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = SO_TIMEOUT_MS
            rawSocket = socket
            input = DataInputStream(socket.getInputStream())
            output = DataOutputStream(socket.getOutputStream())

            writeFrame(
                AdbProtocol.A_CNXN,
                AdbProtocol.A_VERSION,
                AdbProtocol.A_MAXDATA,
                AdbServiceStrings.connectBanner(),
            )
            var frame = readFrame()

            if (frame.header.command == AdbProtocol.A_STLS) {
                writeFrame(AdbProtocol.A_STLS, AdbProtocol.A_STLS_VERSION, 0, null as ByteArray?)
                val tls = key.sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
                tls.soTimeout = SO_TIMEOUT_MS
                tlsSocket = tls
                tls.startHandshake()
                input = DataInputStream(tls.inputStream)
                output = DataOutputStream(tls.outputStream)
                log("TLS 1.3 握手完成")
                frame = readFrame()
            }

            if (frame.header.command == AdbProtocol.A_AUTH) {
                if (frame.header.arg0 != AdbProtocol.ADB_AUTH_TOKEN) {
                    throw WirelessAdbException(
                        WirelessAdbError.AuthRejected,
                        "A_AUTH 的 arg0 不是 TOKEN：" + frame.header.arg0,
                    )
                }
                writeFrame(
                    AdbProtocol.A_AUTH,
                    AdbProtocol.ADB_AUTH_SIGNATURE,
                    0,
                    key.signToken(frame.data),
                )
                frame = readFrame()
                if (frame.header.command != AdbProtocol.A_CNXN) {
                    writeFrame(
                        AdbProtocol.A_AUTH,
                        AdbProtocol.ADB_AUTH_RSAPUBLICKEY,
                        0,
                        key.adbPublicKey,
                    )
                    frame = readFrame()
                }
            }

            if (frame.header.command != AdbProtocol.A_CNXN) {
                throw WirelessAdbException(
                    WirelessAdbError.AuthRejected,
                    "连接后没收到 A_CNXN，而是 " + frame.header.commandName(),
                )
            }
            banner = AdbFrame.text(frame)
            features = AdbServiceStrings.parseFeatures(banner)
            log("已连接 adbd：" + banner.take(120))
        } catch (t: Throwable) {
            close()
            throw asWirelessError(t)
        }
    }

    /**
     * 执行一条命令。
     *
     * @param command 交给设备端 sh 的一行命令（用 [WirelessAdbCommandLine] 拼）
     * @param stdin 非 null 时把字节写进命令的 stdin（只有 v2 支持；v1 下直接失败）
     * @param onLine 逐行回调 (是否 stderr, 行内容)
     */
    fun exec(
        command: String,
        stdin: ByteArray? = null,
        onLine: ((Boolean, String) -> Unit)? = null,
    ): WirelessAdbExecResult {
        if (stdin != null && !supportsShellV2) {
            throw WirelessAdbException(
                WirelessAdbError.ShellUnavailable,
                "设备 adbd 不支持 shell 协议 v2，无法通过 stdin 写文件",
            )
        }
        val localId = nextLocalId++
        val service = AdbServiceStrings.shell(features, command)
        try {
            writeFrame(AdbProtocol.A_OPEN, localId, 0, service)
            var frame = readFrame()
            if (frame.header.command == AdbProtocol.A_CLSE) {
                writeFrame(AdbProtocol.A_CLSE, localId, frame.header.arg0, null as ByteArray?)
                throw WirelessAdbException(
                    WirelessAdbError.ShellUnavailable,
                    "adbd 拒绝打开 shell 服务（A_CLSE）",
                )
            }
            if (frame.header.command != AdbProtocol.A_OKAY) {
                throw WirelessAdbException(
                    WirelessAdbError.ShellUnavailable,
                    "A_OPEN 之后没有 A_OKAY，而是 " + frame.header.commandName(),
                )
            }
            val remoteId = frame.header.arg0

            val stdout = LineSink()
            val stderr = LineSink()
            var exitCode: Int? = null
            var closed = false
            var pending = ByteArray(0)

            if (stdin != null) {
                pushStdin(localId, remoteId, stdin, stdout, stderr, onLine)
                // pushStdin 内部可能已经读到 A_CLSE（命令很短时）
                closed = stdinClosed
                exitCode = pushedExitCode
            }

            while (!closed) {
                frame = readFrame()
                when (frame.header.command) {
                    AdbProtocol.A_WRTE -> {
                        writeFrame(AdbProtocol.A_OKAY, localId, frame.header.arg0, null as ByteArray?)
                        if (supportsShellV2) {
                            pending += frame.data
                            val parsed = consumeShellV2(pending, stdout, stderr, onLine)
                            pending = parsed.remaining
                            if (parsed.exitCode != null) exitCode = parsed.exitCode
                        } else {
                            stdout.append(frame.data) { line -> onLine?.invoke(false, line) }
                        }
                    }

                    AdbProtocol.A_CLSE -> {
                        writeFrame(AdbProtocol.A_CLSE, localId, frame.header.arg0, null as ByteArray?)
                        closed = true
                    }

                    // 设备对我们就绪的确认：继续读
                    AdbProtocol.A_OKAY -> Unit

                    else -> throw WirelessAdbException(
                        WirelessAdbError.ShellUnavailable,
                        "shell 流里出现意外报文：" + frame.header.commandName(),
                    )
                }
            }
            return WirelessAdbExecResult(
                exitCode = exitCode,
                stdout = stdout.text.toString(),
                stderr = stderr.text.toString(),
                timedOut = false,
                features = features,
            )
        } catch (t: Throwable) {
            throw asWirelessError(t)
        }
    }

    private var stdinClosed: Boolean = false
    private var pushedExitCode: Int? = null

    /** 把 stdin 分包写进命令的 stdin，并等 adbd 逐块确认（否则 2 MB 二进制会把窗口写死）。 */
    private fun pushStdin(
        localId: Int,
        remoteId: Int,
        stdin: ByteArray,
        stdout: LineSink,
        stderr: LineSink,
        onLine: ((Boolean, String) -> Unit)?,
    ) {
        var offset = 0
        var pending = ByteArray(0)
        var exitCode: Int? = null
        while (offset < stdin.size) {
            val chunk = minOf(AdbProtocol.A_MAXDATA - ShellV2Packet.HEADER_LENGTH, stdin.size - offset)
            writeFrame(
                AdbProtocol.A_WRTE,
                localId,
                remoteId,
                ShellV2Packet.header(ShellV2Packet.ID_STDIN, chunk) +
                    stdin.copyOfRange(offset, offset + chunk),
            )
            offset += chunk
            // 等这一块的确认；期间设备发来的输出照常消费
            var acked = false
            while (!acked) {
                val frame = readFrame()
                when (frame.header.command) {
                    AdbProtocol.A_OKAY -> if (frame.header.arg0 == localId) acked = true

                    AdbProtocol.A_WRTE -> {
                        writeFrame(AdbProtocol.A_OKAY, localId, frame.header.arg0, null as ByteArray?)
                        pending += frame.data
                        val parsed = consumeShellV2(pending, stdout, stderr, onLine)
                        pending = parsed.remaining
                        if (parsed.exitCode != null) exitCode = parsed.exitCode
                    }

                    AdbProtocol.A_CLSE -> {
                        stdinClosed = true
                        pushedExitCode = exitCode
                        return
                    }

                    else -> Unit
                }
            }
        }
        writeFrame(
            AdbProtocol.A_WRTE,
            localId,
            remoteId,
            ShellV2Packet.header(ShellV2Packet.ID_CLOSE_STDIN, 0),
        )
        pushedExitCode = exitCode
    }

    /** 把缓冲里的 shell v2 分包尽量解析掉。 */
    private fun consumeShellV2(
        buffer: ByteArray,
        stdout: LineSink,
        stderr: LineSink,
        onLine: ((Boolean, String) -> Unit)?,
    ): Parsed {
        var offset = 0
        var exitCode: Int? = null
        while (buffer.size - offset >= ShellV2Packet.HEADER_LENGTH) {
            val (id, length) = ShellV2Packet.parseHeader(buffer, offset)
            if (buffer.size - offset - ShellV2Packet.HEADER_LENGTH < length) break
            val start = offset + ShellV2Packet.HEADER_LENGTH
            val payload = buffer.copyOfRange(start, start + length)
            when (id) {
                ShellV2Packet.ID_STDOUT ->
                    stdout.append(payload) { line -> onLine?.invoke(false, line) }

                ShellV2Packet.ID_STDERR ->
                    stderr.append(payload) { line -> onLine?.invoke(true, line) }

                ShellV2Packet.ID_EXIT -> exitCode = ShellV2Packet.exitCode(payload)

                else -> Unit
            }
            offset = start + length
        }
        return Parsed(exitCode, buffer.copyOfRange(offset, buffer.size))
    }

    private fun writeFrame(command: Int, arg0: Int, arg1: Int, data: String?) {
        val body = if (data == null) ByteArray(0) else data.toByteArray() + byteArrayOf(0)
        writeFrame(command, arg0, arg1, body as ByteArray?)
    }

    private fun writeFrame(command: Int, arg0: Int, arg1: Int, data: ByteArray?) {
        val frame = AdbFrame.of(command, arg0, arg1, data)
        val stream = output ?: throw WirelessAdbException(WirelessAdbError.ConnectionLost, "连接已关闭")
        stream.write(frame.encode())
        stream.flush()
    }

    private fun readFrame(): AdbFrame {
        val stream = input ?: throw WirelessAdbException(WirelessAdbError.ConnectionLost, "连接已关闭")
        val headerBytes = ByteArray(AdbProtocol.HEADER_LENGTH)
        stream.readFully(headerBytes)
        val header = AdbMessageHeader.decode(headerBytes)
        if (!header.validate()) {
            throw WirelessAdbException(
                WirelessAdbError.ShellUnavailable,
                "报文头非法（magic / 长度）：" + header.commandName(),
            )
        }
        if (header.dataLength > AdbProtocol.A_MAXDATA * 4) {
            throw WirelessAdbException(
                WirelessAdbError.ShellUnavailable,
                "报文长度超出上限：" + header.dataLength,
            )
        }
        val data = ByteArray(header.dataLength)
        if (header.dataLength > 0) stream.readFully(data)
        if (header.dataLength > 0 && AdbProtocol.checksum(data) != header.dataChecksum) {
            throw WirelessAdbException(WirelessAdbError.ShellUnavailable, "报文校验和不符")
        }
        return AdbFrame(header, data)
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { tlsSocket?.close() }
        runCatching { rawSocket?.close() }
        input = null
        output = null
        tlsSocket = null
        rawSocket = null
    }

    /** shell v2 解析结果：剩余未消费字节 + 退出码。 */
    private class Parsed(val exitCode: Int?, val remaining: ByteArray)

    /**
     * 行缓冲：整段文本进 [text]，遇到换行就把整行回调出去。
     *
     * 说明：分包边界可能切断一个 UTF-8 多字节字符，那样解码会出现替换符 ——
     * 只影响日志显示，不影响 [text] 以外的任何判定（退出码来自 EXIT 包）。
     */
    private class LineSink {

        val text: StringBuilder = StringBuilder()

        private var scanned: Int = 0

        fun append(payload: ByteArray, onLine: ((String) -> Unit)?) {
            text.append(String(payload, Charsets.UTF_8))
            if (onLine == null) return
            while (true) {
                var index = scanned
                var newline = -1
                while (index < text.length) {
                    if (text[index] == '\n') {
                        newline = index
                        break
                    }
                    index++
                }
                if (newline < 0) break
                onLine.invoke(text.substring(scanned, newline))
                scanned = newline + 1
            }
        }
    }

    private companion object {

        /** 连接超时（本地回环）。 */
        const val CONNECT_TIMEOUT_MS: Int = 5_000

        /** 读写超时：一条链路命令最长 180 秒，加上余量。 */
        const val SO_TIMEOUT_MS: Int = 200_000
    }
}
