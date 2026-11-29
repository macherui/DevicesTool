package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.TempRootCommand

/**
 * 载荷的**装载方式**（纯 JVM，单测见 `PayloadLaunchTest`）。
 *
 * ## 这一文件的每一行都来自对参考实现的实测，不是猜的
 *
 * 月虹提权助手（MPL-2.0）里两套载荷，装载方式完全不同：
 *
 * ### 1. `libksu_*`（118 个，15.9 MB）—— **LD_PRELOAD**，不是 `dlopen`，也不是 `exec` 自身
 *
 * 证据链：
 *  - ELF 头（`libksu_google_pixel7_any_b0d4.so` 前 20 字节）：
 *    `7f 45 4c 46 02 01 01 00 … 03 00 b7 00`
 *    → `EI_CLASS=2`（ELF64）、`e_type=3`（**ET_DYN，共享对象**）、`e_machine=0xB7`（AArch64）。
 *    它**不是** `ET_EXEC`，所以不能直接当可执行文件跑。
 *  - `assistant/src/main/assets/bundled_payloads.json` 里每一条的 `command` 都是：
 *    `"LD_PRELOAD=<payload> /system/bin/id"`。
 *  - `assistant/src/main/java/roro/stellar/yuehong/shell/StellarShellController.kt`：
 *    `STELLAR_PAYLOAD_DESTINATION = "/data/local/tmp/preload.so"`、
 *    `STELLAR_PAYLOAD_MODE = "0755"`，
 *    `installPayload()` 的远端命令是
 *    `sh -c "cat > '<dest>' && chmod 0755 '<dest>' && [ -f '<dest>' ] && [ -x '<dest>' ]"`。
 *  - `PrivilegeEscalator.kt`：`executeCommand(command)` 走
 *    `Stellar.newProcess(arrayOf("sh", "-c", command + " 2>&1"), null, "/")`
 *    —— 也就是**在 Stellar 的 shell / root 身份下跑一条 shell 命令**，
 *    载荷由动态链接器作为预加载库载入到 `/system/bin/id` 这个正常进程里，
 *    执行它的 `.init_array` 构造器完成提权。
 *
 * 结论：`System.loadLibrary` / `dlopen` 都**不是**它的做法；
 * 做法是「把 `.so` 落到可写路径 → 用 `LD_PRELOAD` 套一个系统二进制 → 在更高身份下 exec」。
 * 这个文件就是把它参数化：[PayloadLaunchPlan] 给出「写入 / chmod / 执行」三条 argv。
 *
 * ### 2. `libdfroot.so` / `libbootstrap.so`（DirtyFrag VR）—— **当可执行文件 exec**
 *
 * `assistant/src/main/java/roro/stellar/yuehong/dfroot/DirtyFragVrRunner.java`：
 * `stageBinary()` 把文件从 `nativeLibraryDir` 拷到私有目录并 `setExecutable(true)`，
 * 然后 `runBinary()` 用 `new ProcessBuilder([<拷贝路径>, "--encap-port", …]).start()` **直接执行**。
 *
 * 这两种形态本应用都支持：由 ELF 的 `e_type` 自动判定（[PayloadLibrary.inspectElf]），
 * 清单里的 `command` 可以覆盖模板（例如 DirtyFrag 那类要带 `--encap-port` 参数）。
 *
 * ## 安全约束（照抄参考实现的思路）
 *
 * 模板必须是**单条** shell 命令，UTF-8 不超过 1024 字节，禁止 `;`、`&`、`||`、换行、NUL；
 * 允许单个管道 / 重定向 / 引号 / 命令替换（与 Stellar 的 `validateCommand` 同口径）。
 * 这一层在**执行前**再校验一次（见 [PayloadLaunch.commandLine]），不信任清单。
 */
object PayloadLaunch {

    /** 占位符：模板里代表「落到设备上的载荷路径」。 */
    const val PLACEHOLDER: String = "<payload>"

    /** 共享对象的默认模板（与参考实现完全一致）。 */
    const val DEFAULT_PRELOAD_COMMAND: String = "LD_PRELOAD=<payload> /system/bin/id"

    /** 可执行文件的默认模板（DirtyFrag 那类；不带参数时就是它自己）。 */
    const val DEFAULT_EXEC_COMMAND: String = "<payload>"

    /**
     * shell 通道的落地路径：**与参考实现同一个位置**。
     *
     * 为什么必须是这里：Shizuku / adb 的子进程是 shell（uid 2000），读不到
     * `/data/user/0/<pkg>/…`（每一级目录的 x 位都不给它），而
     * `/data/local/tmp` 是 `shell:shell 0771` 且可执行，上游两套实现都把载荷放这里。
     */
    const val REMOTE_DESTINATION: String = "/data/local/tmp/preload.so"

    /** 落地后的权限位。 */
    const val MODE: String = "0755"

    /** 模板长度上限（与参考实现一致：1024 字节）。 */
    const val MAX_COMMAND_BYTES: Int = 1024

    /** 执行超时（载荷自己会 fork / 等内核，给 180s，与链路一致）。 */
    const val TIMEOUT_MS: Long = 180_000L

    /** 三种 argv 的构造（全部走 `sh -c`，与参考实现的 `Stellar.newProcess(["sh","-c",…])` 同形）。 */
    fun installArgv(destination: String): List<String> =
        listOf("sh", "-c", "cat > " + TempRootCommand.quote(destination))

    /** `chmod 0755`。 */
    fun chmodArgv(destination: String): List<String> =
        listOf("sh", "-c", "chmod " + MODE + " " + TempRootCommand.quote(destination))

    /** 落地后的复核：文件在、且可执行（`cat` 在磁盘满 / SELinux 拒绝时也可能退 0）。 */
    fun verifyArgv(destination: String): List<String> {
        val quoted = TempRootCommand.quote(destination)
        return listOf("sh", "-c", "[ -f " + quoted + " ] && [ -x " + quoted + " ]")
    }

    /** 执行 argv：`sh -c '<模板展开后> 2>&1'`。 */
    fun execArgv(commandLine: String): List<String> = listOf("sh", "-c", commandLine + " 2>&1")

    /**
     * 展开模板。
     *
     * @return 校验通过的完整命令行，或 [PayloadCommandCheck.Invalid]
     */
    fun commandLine(entry: PayloadEntry, destination: String): PayloadCommandCheck {
        val template = entry.command.trim()
        if (template.isEmpty()) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.Empty)
        }
        if (!template.contains(PLACEHOLDER)) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.MissingPlaceholder, template)
        }
        val expanded = template.replace(PLACEHOLDER, TempRootCommand.quote(destination))
        val bytes = expanded.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_COMMAND_BYTES) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.TooLong, bytes.toString() + " bytes")
        }
        if (expanded.indexOf('\u0000') >= 0) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.ForbiddenToken, "NUL")
        }
        if (expanded.contains('\n') || expanded.contains('\r')) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.ForbiddenToken, "换行")
        }
        // `;` 与 `&` 一律拒绝（`&` 单独出现就等于后台执行/顺序执行）；
        // 单个 `|` 是允许的，所以 `||` 要单独判（见 FORBIDDEN_OR）。
        if (expanded.contains(';') || expanded.contains('&') || FORBIDDEN_OR.containsMatchIn(expanded)) {
            return PayloadCommandCheck.Invalid(PayloadCommandIssue.ForbiddenToken, ";/&/||")
        }
        return PayloadCommandCheck.Ok(expanded)
    }

    /**
     * 生成一个完整的装载计划。
     *
     * @param entry 载荷
     * @param destination 落地点（shell 通道用 [REMOTE_DESTINATION]；root 通道可用私有目录）
     */
    fun plan(entry: PayloadEntry, destination: String): PayloadLaunchPlan {
        val check = commandLine(entry, destination)
        val line = when (check) {
            is PayloadCommandCheck.Ok -> check.commandLine
            is PayloadCommandCheck.Invalid -> ""
        }
        return PayloadLaunchPlan(
            entry = entry,
            destination = destination,
            installArgv = installArgv(destination),
            chmodArgv = chmodArgv(destination),
            verifyArgv = verifyArgv(destination),
            execArgv = if (line.isEmpty()) emptyList() else execArgv(line),
            commandLine = line,
            check = check,
        )
    }

    /** `||`（单管道是允许的，所以不能靠 `|` 判）。 */
    private val FORBIDDEN_OR = Regex("\\|\\s*\\|")
}

/** 模板校验结果。 */
sealed interface PayloadCommandCheck {

    /** 通过：[commandLine] 是展开后的完整命令行。 */
    data class Ok(val commandLine: String) : PayloadCommandCheck

    /** 不通过。 */
    data class Invalid(val issue: PayloadCommandIssue, val detail: String = "") : PayloadCommandCheck
}

/** 模板非法原因。 */
enum class PayloadCommandIssue(val label: String) {
    Empty("调用模板为空"),
    MissingPlaceholder("调用模板缺少 <payload> 占位符"),
    TooLong("调用模板超过 1024 字节"),
    ForbiddenToken("调用模板含禁止的分隔符"),
}

/**
 * 装载计划：**写入 → chmod → 复核 → 执行** 四步，每一步都是一条可以交给
 * `su -c` / Shizuku / 无线调试通道执行的 argv。
 */
data class PayloadLaunchPlan(
    val entry: PayloadEntry,
    val destination: String,
    val installArgv: List<String>,
    val chmodArgv: List<String>,
    val verifyArgv: List<String>,
    val execArgv: List<String>,
    val commandLine: String,
    val check: PayloadCommandCheck,
) {
    /** 模板是否可用（不可用时页面禁用「执行」并显示原因）。 */
    val isReady: Boolean get() = check is PayloadCommandCheck.Ok

    /** 四步的完整列表（日志里逐条打印，便于对照）。 */
    val steps: List<List<String>>
        get() = listOf(installArgv, chmodArgv, verifyArgv, execArgv).filter { it.isNotEmpty() }
}
