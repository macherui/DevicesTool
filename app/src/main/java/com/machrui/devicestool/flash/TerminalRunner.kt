package com.machrui.devicestool.flash

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 终端命令执行器：把一行命令分派到 shell / adb / fastboot 三条路径。
 *
 * 本应用**不要求 root**（终端 / ROM 查询在无 root 时照常可用）。本机命令的执行身份
 * 由 [rootAvailable] 决定：已授予 root 才走 `su`，否则以应用身份（普通 shell）执行。
 *
 *  - **shell**：整段文本写成一个脚本文件（[TerminalScript]），有 root → `su -c "sh '<文件>'"`、
 *    无 root → `sh <文件>`，输出按行实时回传。命令行里只有脚本路径，用户的引号 / `$(...)` /
 *    循环原样留在脚本里，不会被外层 shell 先解析一遍；脚本第一行固定补全 PATH（toybox）。
 *  - **adb**：adb 是 PC 侧工具。系统里装了 adb 客户端时直接执行；没有时
 *    `adb shell <cmd>` 落到本机 root shell，其余子命令直接提示需要 PC；
 *  - **fastboot**：同样优先用系统里的 fastboot 二进制；没有的话走本项目自带的
 *    USB 实现（[UsbFastbootClient]）——手机作为 USB Host 直连处于 bootloader 的目标机，
 *    支持 `devices / getvar / reboot / erase / flash`（和「USB 刷写」页同一套实现）。
 *
 * 所有命令都在 IO 线程执行，输出通过 [emit] 逐行回传（调用方负责切回主线程）。
 */
class TerminalRunner(
    private val context: Context,
    /** 是否已授予 root：true 走 su，false 以应用身份执行（无 root 也能用终端）。 */
    private val rootAvailable: () -> Boolean = { false },
    /** 脚本落盘处（生产 = `filesDir/terminal`；单测注入临时目录）。 */
    private val scriptStore: TerminalScriptStore = FileTerminalScriptStore(
        File(context.filesDir, TerminalScript.DIR_NAME),
    ),
) {

    /** 无 root 提示只弹一次，避免每条命令都刷屏。 */
    private var rootHintShown = false

    /** 写脚本 → 起一个进程 → 删脚本（纯 JVM 逻辑，单测可整体替换）。 */
    private val shellSession = TerminalShellSession(
        store = scriptStore,
        exec = { argv, emit -> exec(argv, emit) },
    )

    private val usbManager: UsbManager
        get() = context.getSystemService(Context.USB_SERVICE) as UsbManager

    /** 系统里是否存在某个可执行文件（结果缓存）。 */
    private val binaryCache = mutableMapOf<String, Boolean>()

    private companion object {
        /** 单条命令的最长执行时间。 */
        const val COMMAND_TIMEOUT_MS = 180_000L
    }

    /**
     * 执行一行命令。
     * @return 进程退出码；shell 层拿不到退出码时返回 0，失败返回非 0。
     */
    suspend fun run(input: String, emit: suspend (String) -> Unit): Int {
        val line = input.trim()
        if (line.isEmpty()) return 0
        val args = tokenize(line)
        if (args.isEmpty()) return 0
        // 多行输入一律当**一段脚本**整体执行：不按首行分派（首行是 adb / fastboot 也不能丢掉后面的行）
        if (!TerminalScript.isSingleLine(line)) return shell(line, emit)
        return when (args.first()) {
            "adb" -> adb(args.drop(1), line, emit)
            "fastboot" -> fastboot(args.drop(1), line, emit)
            "help", "?" -> {
                emitHelp(emit)
                0
            }
            else -> shell(line, emit)
        }
    }

    // ---------------------------------------------------------------- shell

    /**
     * 执行一段 shell 文本（root 模式下以 root 身份），逐行回传输出。
     *
     * 整段文本写成 `filesDir/terminal/<时间戳>.sh` 后交给 [TerminalShellSession]：
     * 不按行拆开、不把文本塞进命令行，所以 `$(...)` / 反引号 / `for` / 管道 / 重定向 / `;` / `&&` / `||`
     * 都原样到达 shell。
     */
    private suspend fun shell(line: String, emit: suspend (String) -> Unit): Int =
        withContext(Dispatchers.IO) {
            // 只有「真的拿到了 root」才走 su：su 二进制存在但没授权时，su -c 会停在
            // 授权提示上一直不返回（终端看上去像卡死），所以判据是 rootAvailable() 而不是 hasBinary()。
            val elevated = rootAvailable() && hasBinary("su")
            if (!elevated && !rootHintShown) {
                rootHintShown = true
                emit("（无 root：命令以应用身份执行；需要 root 的命令会失败）")
            }
            shellSession.run(line, elevated, emit)
        }

    /** 起进程、边读边回传，超时 kill。 */
    private suspend fun exec(command: List<String>, emit: suspend (String) -> Unit): Int =
        withContext(Dispatchers.IO) {
            val process = try {
                ProcessBuilder(command).redirectErrorStream(true).start()
            } catch (t: Throwable) {
                emit("无法执行：${t.message ?: t::class.java.simpleName}")
                return@withContext 127
            }
            try {
                // 超时保护：su 等授权提示、或无输出的长命令都会把终端挂住，这里 180s 直接终止。
                val exit = withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
                    process.inputStream.bufferedReader().use { reader ->
                        while (true) {
                            val l = reader.readLine() ?: break
                            emit(l)
                        }
                    }
                    process.waitFor()
                }
                if (exit == null) {
                    emit("（超过 ${COMMAND_TIMEOUT_MS / 1000}s 未结束，已终止）")
                    124
                } else {
                    exit
                }
            } finally {
                runCatching { process.destroy() }
            }
        }

    // ------------------------------------------------------------------ adb

    private suspend fun adb(
        args: List<String>,
        rawLine: String,
        emit: suspend (String) -> Unit,
    ): Int {
        if (hasBinary("adb")) {
            emit("$ adb（系统自带二进制）")
            return shell(rawLine, emit)
        }
        val sub = args.firstOrNull()
        when {
            sub == null || sub == "help" -> {
                emit("adb：本机没有 adb 客户端。adb 是 PC 侧工具，push / pull / install 等子命令请接电脑执行。")
                emit("只有 adb shell <命令> 会在本机 root shell 里执行。")
                return 2
            }

            sub == "shell" -> {
                val rest = args.drop(1)
                if (rest.isEmpty()) {
                    emit("用法：adb shell <命令>")
                    return 2
                }
                emit(if (rootAvailable() && hasBinary("su")) "（本机 root shell）" else "（本机 shell，无 root）")
                return shell(rest.joinToString(" "), emit)
            }

            sub == "devices" -> {
                emit("List of devices attached")
                val serial = shellCapture("getprop ro.serialno").ifBlank { "unknown" }
                emit("${serial}\tdevice   # 本机（adb 服务端未运行，序列号取自系统属性）")
                return 0
            }

            sub == "version" -> {
                emit("adb 二进制不可用；本机为 Android ${android.os.Build.VERSION.RELEASE}。")
                return 2
            }

            else -> {
                emit("本机没有 adb 二进制，无法执行 \"$sub\"。")
                emit("提示：adb shell <命令> 可直接落到本机 shell；PC 侧操作请用电脑上的 adb。")
                return 2
            }
        }
    }

    // ------------------------------------------------------------- fastboot

    private suspend fun fastboot(
        args: List<String>,
        rawLine: String,
        emit: suspend (String) -> Unit,
    ): Int {
        if (hasBinary("fastboot")) {
            emit("$ fastboot（系统自带二进制）")
            return shell(rawLine, emit)
        }
        val sub = args.firstOrNull()
        val rest = args.drop(1)
        if (sub == null || sub == "help" || sub == "-h" || sub == "--help") {
            emit("fastboot（内置 USB 实现，无需二进制）：")
            emit("  fastboot devices                     列出 USB 上的 fastboot 设备")
            emit("  fastboot getvar <变量名>              读取变量（如 product / serialno）")
            emit("  fastboot reboot                      目标机重启到系统")
            emit("  fastboot reboot bootloader           目标机重启到 bootloader")
            emit("  fastboot erase <分区>                 擦除分区")
            emit("  fastboot flash <分区> <镜像路径>       刷写镜像")
            emit("注意：目标机需用数据线接本机，并在「USB 刷写」页授予 USB 权限。")
            return 0
        }
        // devices 只列设备，不需要先打开接口（没授权也能看到插着的目标机）
        if (sub == "devices") {
            emit("List of devices attached")
            listDevices(emit)
            return 0
        }
        return withContext(Dispatchers.IO) {
            val device = usbManager.deviceList.values.firstOrNull { UsbFastbootClient.isFastbootDevice(it) }
            if (device == null) {
                emit("未发现 fastboot 设备：请把目标机接在 USB 上并进入 bootloader 模式。")
                return@withContext 3
            }
            if (!usbManager.hasPermission(device)) {
                emit("已发现设备 ${device.deviceName}，但本应用没有 USB 权限。")
                emit("请先打开「USB 刷写」页完成一次 USB 授权，再回终端执行。")
                return@withContext 4
            }
            val client = UsbFastbootClient.open(usbManager, device)
            if (client == null) {
                emit("无法打开 fastboot 接口：${device.deviceName}")
                return@withContext 5
            }
            try {
                when (sub) {
                    "getvar" -> {
                        val name = rest.firstOrNull()
                        if (name == null) {
                            emit("用法：fastboot getvar <变量名>")
                            2
                        } else {
                            val value = client.getVar(name)
                            emit("$name: ${value.ifBlank { "(无返回值)" }}")
                            0
                        }
                    }

                    "reboot", "reboot-bootloader", "reboot-bootloader?" -> {
                        val reason = when {
                            sub == "reboot-bootloader" || sub == "reboot-bootloader?" -> "bootloader"
                            rest.firstOrNull() == "bootloader" -> "bootloader"
                            rest.firstOrNull() == "recovery" -> "recovery"
                            else -> ""
                        }
                        client.rebootTarget(reason)
                        emit("reboot${if (reason.isBlank()) "" else ":$reason"}  -> OKAY")
                        0
                    }

                    "erase" -> {
                        val partition = rest.firstOrNull()
                        if (partition == null) {
                            emit("用法：fastboot erase <分区>")
                            2
                        } else {
                            client.erase(partition)
                            emit("erase:$partition  -> OKAY")
                            0
                        }
                    }

                    "flash" -> {
                        val partition = rest.getOrNull(0)
                        val path = rest.getOrNull(1)
                        if (partition == null || path == null) {
                            emit("用法：fastboot flash <分区> <镜像路径>")
                            2
                        } else {
                            flashFile(client, partition, path, emit)
                        }
                    }

                    else -> {
                        emit("内置 fastboot 不支持 \"$sub\"。输入 fastboot help 查看支持的命令。")
                        2
                    }
                }
            } catch (t: Throwable) {
                emit("fastboot 失败：${t.message ?: t::class.java.simpleName}")
                6
            } finally {
                client.close()
            }
        }
    }

    private suspend fun listDevices(emit: suspend (String) -> Unit) {
        val devices = usbManager.deviceList.values.filter { UsbFastbootClient.isFastbootDevice(it) }
        if (devices.isEmpty()) emit("（没有 fastboot 设备）")
        devices.forEach { d ->
            val permitted = if (usbManager.hasPermission(d)) "" else "  [no permission]"
            emit("usb:${d.vendorId.toString(16)}:${d.productId.toString(16)}\tfastboot${permitted}")
        }
    }

    private suspend fun flashFile(
        client: UsbFastbootClient,
        partition: String,
        path: String,
        emit: suspend (String) -> Unit,
    ): Int {
        val file = File(path)
        if (!file.isFile) {
            emit("找不到镜像文件：$path")
            emit("提示：普通路径请放到 /data/local/tmp 或本应用可读的目录（应用沙箱外需 root）。")
            return 2
        }
        emit("Sending '${file.name}' (${file.length()} bytes) …")
        file.inputStream().use { input ->
            client.flashFromStream(input, file.length(), partition)
        }
        emit("flash:$partition  -> OKAY")
        return 0
    }

    // ---------------------------------------------------------------- utils

    /** 系统里有没有这个可执行文件（command -v）。 */
    private suspend fun hasBinary(name: String): Boolean {
        binaryCache[name]?.let { return it }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                val process = ProcessBuilder("sh", "-c", "command -v $name").redirectErrorStream(true).start()
                val out = process.inputStream.bufferedReader().readText().trim()
                process.waitFor()
                out.isNotEmpty()
            }.getOrDefault(false)
        }
        binaryCache[name] = found
        return found
    }

    /** 抓一条 shell 命令的输出（同步，供 adb devices 取序列号）。 */
    private suspend fun shellCapture(command: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText().trim()
            process.waitFor()
            out
        }.getOrDefault("")
    }

    private suspend fun emitHelp(emit: suspend (String) -> Unit) {
        val elevated = rootAvailable() && hasBinary("su")
        emit("Devices Tool 终端（" + if (elevated) "root 模式" else "普通模式，无 root" + "）：")
        emit(
            if (elevated) {
                "  shell 命令            以 root 在本机执行，如 ls / getprop / id / dmesg"
            } else {
                "  shell 命令            以应用身份执行；su 相关命令需要先授予 root"
            },
        )
        emit("  adb <子命令>          adb 是 PC 侧工具，设备上没有 adb 客户端时需要接电脑执行")
        emit("  fastboot <子命令>     内置 USB 实现，直接操作接在 USB 上的目标机")
        emit("  help                 显示本帮助")
        emit("  clear                清屏")
    }

    /** 按 shell 习惯切分：单引号 / 双引号 / 反斜杠转义。 */
    private fun tokenize(line: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var started = false
        for (c in line) {
            when {
                escaped -> {
                    current.append(c)
                    escaped = false
                    started = true
                }

                c == '\\' && quote != '\'' -> escaped = true

                quote != null -> if (c == quote) quote = null else current.append(c)

                c == '\'' || c == '"' -> {
                    quote = c
                    started = true
                }

                c.isWhitespace() -> {
                    if (started) {
                        out.add(current.toString())
                        current.setLength(0)
                        started = false
                    }
                }

                else -> {
                    current.append(c)
                    started = true
                }
            }
        }
        if (started) out.add(current.toString())
        return out
    }
}
