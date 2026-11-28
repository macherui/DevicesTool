package com.machrui.devicestool.temproot

import java.io.File

/**
 * 一条要执行的命令。
 *
 * 用 **argv 列表**而不是拼好的命令行：直接以应用身份执行时（ProcessBuilder）不需要经过
 * shell，路径里有空格 / 中文也不会被拆错；只有 `su -c` 那一路才把它转成一行字符串
 * （[shellLine]，带 POSIX 单引号转义）。
 */
data class TempRootCommand(
    val argv: List<String>,
    /** 本次链路对应的 profile id（日志 / 状态用）。 */
    val profileId: String,
) {
    /** 转成 `su -c` 接受的一行命令。 */
    fun shellLine(): String = argv.joinToString(" ") { quote(it) }

    companion object {
        /**
         * POSIX 单引号转义：不含特殊字符时原样返回，否则包一层单引号并把内部的 `'` 换成
         * `'\''`。Android 的 `su` 把参数交给 `sh -c`，按这条规则转义一定安全。
         */
        fun quote(arg: String): String {
            if (arg.isEmpty()) return "''"
            val needsQuote = arg.any { it == ' ' || it == '\t' || it == '\'' || it == '"' ||
                it == '\$' || it == '\\' || it == '&' || it == '|' || it == ';' ||
                it == '(' || it == ')' || it == '<' || it == '>' || it == '*' || it == '?' }
            if (!needsQuote) return arg
            return "'" + arg.replace("'", "'\\''") + "'"
        }
    }
}

/**
 * 按 profile 构造命令。
 *
 * 参数来自 CVE 仓库文档，不是自己编的：
 *  - `tools/realcred/README.md`：`./exp --mode=real_cred`，profile 走 `--profile PATH`
 *    （默认 `/data/local/tmp/cve99491/profile.json`），工作目录走 `--workdir`；
 *  - profile.json 的 `ksu_workdir` 也是 `/data/local/tmp/cve99491`，但那是 **shell 域**才写得进的
 *    目录；本应用只能退到自己的私有目录（见 [build] 的 `workDir`）。
 */
object TempRootCommandBuilder {

    /** 构造 argv（`argv[0]` = 入口绝对路径）。 */
    fun build(
        profile: TempRootProfile,
        staged: TempRootStaged,
        workDir: File,
    ): TempRootCommand {
        val argv = mutableListOf<String>()
        argv += staged.entry.absolutePath
        argv += profile.arguments
        // 需要 profile.json 的链路（realcred）：显式给 --profile + --workdir，
        // 不让二进制去猜 /data/local/tmp（应用私有目录才是它写得到的）
        if (profile.extras.contains("profile.json")) {
            argv += "--profile=" + File(workDir, "profile.json").absolutePath
            argv += "--workdir=" + workDir.absolutePath
        }
        return TempRootCommand(argv = argv, profileId = profile.id)
    }

    /** 以已有 root 身份执行时的 argv（`su -c "<一行命令>"`）。 */
    fun asSu(command: TempRootCommand, suBinary: String = "su"): List<String> =
        listOf(suBinary, "-c", command.shellLine())
}

/** 进程执行结果。 */
data class TempRootRunResult(
    val exitCode: Int,
    val timedOut: Boolean = false,
    /** 进程根本起不来时的原因（exec 被拒 / 路径不存在）；非 null 表示没跑起来。 */
    val startError: String? = null,
)

/**
 * 进程执行抽象。
 *
 * 生产实现是 [SystemTempRootProcessHost]（ProcessBuilder + 双线程读流 + 超时强杀）；
 * 单测注入假实现，于是「命令怎么拼、输出怎么回显、结果怎么判定」都能在纯 JVM 里验证。
 */
interface TempRootProcessHost {
    fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult
}

/**
 * 结果判定（纯函数）。
 *
 * 这一层把「跑完了看到什么」翻译成 [TempRootFailureReason]，是单测的重点：
 *  - `su -c id` 出现 `uid=0` 才算成功（需求要求以它作结论）；
 *  - 输出里出现 SELinux / tracefs / uhid 拒绝，且当前进程不在 shell 域 —— 这是本应用最常见
 *    的结局，必须明确说「入口需要 shell 域」，而不是含糊地说「失败了」。
 */
object TempRootVerdict {

    /** `id` 输出里的 uid=0（用词边界，避免 uid=0 匹配到 uid=0xxx）。 */
    private val UID_ZERO = Regex("""\buid=0\b""")

    /** `id` 输出里的 SELinux 上下文（`context=u:r:ksu:s0`）。 */
    private val CONTEXT = Regex("""context=([^\s]+)""")

    /** shell 域的 SELinux 上下文（利用链的入口条件）。 */
    const val SHELL_CONTEXT: String = "u:r:shell:s0"

    /**
     * 「自检拒绝」类输出 —— `vuln_precheck.h` 的原话：
     * `refusing to run` / `tracefs is not usable` / `cannot confirm the vulnerability`。
     */
    private val PRECHECK_MARKERS = listOf(
        "refusing to run",
        "tracefs is not usable",
        "cannot confirm the vulnerability",
    )

    /** 「权限被拒」类输出：SELinux 的 avc 拒绝、errno 13 / 1、以及 uhid 打不开。 */
    private val DENIAL_MARKERS = listOf(
        "avc: denied",
        "permission denied",
        "operation not permitted",
        "/dev/uhid",
    )

    /** `id` 输出是否是 uid=0。 */
    fun isRoot(idOutput: String?): Boolean =
        idOutput != null && UID_ZERO.containsMatchIn(idOutput)

    /** 从 `id` 输出里取 SELinux 上下文。 */
    fun selinuxContext(idOutput: String?): String? {
        if (idOutput == null) return null
        return CONTEXT.find(idOutput)?.groupValues?.getOrNull(1)
    }

    /** 当前进程是否在 shell 域（SELinux 上下文以 `u:r:shell:s0` 开头）。 */
    fun inShellDomain(context: String?): Boolean =
        context != null && context.trim().startsWith(SHELL_CONTEXT)

    /** 输出里是否有自检拒绝。 */
    fun looksPrecheckRefused(output: List<String>): Boolean =
        output.any { line -> PRECHECK_MARKERS.any { line.contains(it, ignoreCase = true) } }

    /** 输出里是否有权限拒绝。 */
    fun looksDenied(output: List<String>): Boolean =
        output.any { line -> DENIAL_MARKERS.any { line.contains(it, ignoreCase = true) } }

    /**
     * 分类。
     *
     * @param exitCode 退出码（[TempRootRunResult.exitCode]）
     * @param timedOut 是否超时被强杀
     * @param startError 进程起不来时的原因
     * @param output 逐行输出（stdout + stderr）
     * @param rootGranted `su -c id` 是否已经拿到 uid=0
     * @param inShellDomain 当前进程是否在 shell 域
     * @return null = 成功；否则是失败原因
     */
    fun classify(
        exitCode: Int,
        timedOut: Boolean,
        startError: String?,
        output: List<String>,
        rootGranted: Boolean,
        inShellDomain: Boolean,
    ): TempRootFailureReason? {
        if (startError != null) return TempRootFailureReason.ProcessStartFailed
        if (timedOut) return TempRootFailureReason.Timeout
        if (rootGranted) return null
        if (looksPrecheckRefused(output)) return TempRootFailureReason.PrecheckRefused
        if (exitCode != 0) {
            if (!inShellDomain && looksDenied(output)) return TempRootFailureReason.ShellDomainRequired
            return TempRootFailureReason.NonZeroExit
        }
        if (!inShellDomain && looksDenied(output)) return TempRootFailureReason.ShellDomainRequired
        return TempRootFailureReason.RootNotGranted
    }
}

/**
 * 「临时 Root」的执行器：检查 → 导出 → 执行 → `su -c id` 判定。
 *
 * **不自动运行**：只有页面上「开始」+ 二次确认之后，UI 才会创建它并调用 [execute]。
 * 每次只跑一次；不重试、不自动恢复、失败后不影响任何其它流程（与刷写完全解耦：
 * 这里既不读也不写 `flashBlockReason`）。
 *
 * 线程模型：本类**全同步**（阻塞），调用方负责放到 IO 线程。
 */
class TempRootRunner(
    private val assetSource: TempRootAssetSource,
    private val host: TempRootProcessHost,
    /** 导出根目录（生产 = `context.filesDir/temproot`）。 */
    private val stageRoot: File,
    /** 设备事实（生产 = [AndroidDeviceFacts.read]）。 */
    private val factsProvider: () -> DeviceFacts,
    /** 本进程 uid（日志用；-1 = 未知）。 */
    private val uidProvider: () -> Int = { -1 },
    /** 本进程 SELinux 上下文（生产读 `/proc/self/attr/current`）。 */
    private val selinuxProvider: () -> String = { "" },
    /** `su -c id` 的输出；null = 设备上没有可用的 su。 */
    private val suProbe: () -> String? = { null },
    /** 单次执行上限（需求：180s 强杀）。 */
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    /** 置可执行位之后的兜底动作（生产传一次 `chmod 755`；单测传 null）。 */
    private val afterChmod: ((File) -> Unit)? = null,
) {

    companion object {
        /** 单次执行上限：180s（需求给定）。 */
        const val DEFAULT_TIMEOUT_MS: Long = 180_000L
    }

    /**
     * 跑一次完整流程。
     *
     * @param profile 页面上命中的 profile（调用方已经过 [TempRootProfiles.match]）
     * @param emit 逐行回显（UI 负责写日志卡 + AppLog）
     * @return 终态（成功 / 失败），不会抛异常
     */
    fun execute(profile: TempRootProfile, emit: (TempRootStream, String) -> Unit): TempRootState {
        fun log(text: String) = emit(TempRootStream.App, text)

        // —— 1. 再核对一次设备事实（页面打开到点「开始」之间可能换了机器/刷了内核）——
        val facts = factsProvider()
        log(
            "device kernel=" + facts.kernelRelease +
                " build=" + facts.buildId +
                " device=" + facts.productDevice +
                " platform=" + facts.boardPlatform +
                " page=" + facts.pageSize +
                " abi=" + facts.abi +
                " uid=" + uidProvider() +
                " selinux=" + selinuxProvider(),
        )
        when (val match = TempRootProfiles.match(facts)) {
            is TempRootMatch.Unsupported -> {
                log("profile 不匹配：" + match.reason.name + "（kernel=" + match.kernelRelease + "）")
                return TempRootState.Failed(
                    reason = TempRootFailureReason.UnsupportedProfile,
                    detail = match.reason.name,
                )
            }

            is TempRootMatch.Supported -> {
                if (match.profile.id != profile.id) {
                    log("profile 变了：" + profile.id + " -> " + match.profile.id)
                    return TempRootState.Failed(
                        reason = TempRootFailureReason.UnsupportedProfile,
                        detail = match.profile.id,
                    )
                }
                log("profile 命中：" + match.profile.id + "（" + match.profile.label + "）")
            }
        }

        // —— 2. 已经有 root 就别打了：利用链要求「非特权 shell 域」，以 root 身份执行反而危险 ——
        val suBefore = suProbe()
        if (TempRootVerdict.isRoot(suBefore)) {
            log("su -c id 已经是 uid=0，跳过执行")
            return TempRootState.Failed(
                reason = TempRootFailureReason.AlreadyRooted,
                detail = suBefore?.trim().orEmpty(),
            )
        }

        // —— 3. 导出资产 ——
        val workDir = File(stageRoot, profile.id)
        when (val staged = TempRootAssets.stage(profile, assetSource, workDir, afterChmod = afterChmod)) {
            is TempRootStageResult.Missing -> {
                log("缺少资产：" + staged.assetPaths.joinToString(", "))
                return TempRootState.Failed(
                    reason = TempRootFailureReason.MissingAsset,
                    detail = staged.assetPaths.joinToString(", "),
                )
            }

            is TempRootStageResult.Failed -> {
                log("导出失败：" + staged.message)
                return TempRootState.Failed(
                    reason = TempRootFailureReason.StageFailed,
                    detail = staged.message,
                )
            }

            is TempRootStageResult.Ok -> {
                log("已导出 " + staged.staged.files.size + " 个文件，共 " + staged.staged.totalBytes + " 字节 → " + workDir.absolutePath)

                // —— 4. 执行 ——
                val command = TempRootCommandBuilder.build(profile, staged.staged, workDir)
                log("执行：" + command.shellLine())
                val output = mutableListOf<String>()
                val result = try {
                    host.run(command.argv, timeoutMs) { stream, text ->
                        output += text
                        emit(stream, text)
                    }
                } catch (t: Throwable) {
                    log("启动异常：" + (t.message ?: t.javaClass.simpleName))
                    return TempRootState.Failed(
                        reason = TempRootFailureReason.ProcessStartFailed,
                        detail = t.message ?: t.javaClass.simpleName,
                    )
                }
                log("退出码=" + result.exitCode + " 超时=" + result.timedOut)

                // —— 5. 用 su -c id 出结论 ——
                val suAfter = suProbe()
                val granted = TempRootVerdict.isRoot(suAfter)
                val inShell = TempRootVerdict.inShellDomain(selinuxProvider())
                val reason = TempRootVerdict.classify(
                    exitCode = result.exitCode,
                    timedOut = result.timedOut,
                    startError = result.startError,
                    output = output,
                    rootGranted = granted,
                    inShellDomain = inShell,
                )
                if (reason == null && granted) {
                    log("su -c id：" + (suAfter ?: "").trim())
                    return TempRootState.Succeeded(
                        profileId = profile.id,
                        rootIdLine = (suAfter ?: "").trim(),
                        elapsedMs = 0L,
                    )
                }
                val detail = when (reason) {
                    TempRootFailureReason.ShellDomainRequired ->
                        "uid=" + uidProvider() + " selinux=" + selinuxProvider() + "（需要 shell 域 / uid 2000）"

                    TempRootFailureReason.NonZeroExit -> "exit=" + result.exitCode
                    TempRootFailureReason.PrecheckRefused -> lastMarker(output)
                    else -> result.startError ?: ""
                }
                log("结论：" + (reason ?: TempRootFailureReason.RootNotGranted).name + " " + detail)
                return TempRootState.Failed(
                    reason = reason ?: TempRootFailureReason.RootNotGranted,
                    detail = detail,
                )
            }
        }
    }

    /** 失败补充说明：输出里第一条能说明问题的行（不含设备标识）。 */
    private fun lastMarker(output: List<String>): String =
        output.firstOrNull { line ->
            listOf("refusing to run", "tracefs", "cannot confirm").any {
                line.contains(it, ignoreCase = true)
            }
        }?.trim().orEmpty()
}
