package com.machrui.devicestool.temproot

import java.io.File

/**
 * 一条要执行的命令。
 *
 * 用 **argv 列表**而不是拼好的命令行：直接以应用身份执行时（ProcessBuilder）不需要经过
 * shell，路径里有空格 / 中文也不会被拆错；只有 su -c 那一路才把它转成一行字符串
 * （[shellLine]，带 POSIX 单引号转义）。
 *
 * [env] 是额外环境变量：prague 链路（JANUS-KSU）按上游 README 支持
 * `KSU_MODULE` / `KSU_LABEL` / `KSUD_SRC` 三个变量覆盖模块与 ksud 路径；
 * xring 的 libexploit 会忽略未知变量，所以两边都塞同一份也不会出错。
 */
data class TempRootCommand(
    val argv: List<String>,
    /** 本次链路对应的 profile id（日志 / 状态用）。 */
    val profileId: String,
    /** 额外环境变量（默认空）。 */
    val env: Map<String, String> = emptyMap(),
) {
    /** 转成 su -c 接受的一行命令。 */
    fun shellLine(): String = argv.joinToString(" ") { quote(it) }

    companion object {
        /**
         * POSIX 单引号转义：不含特殊字符时原样返回，否则包一层单引号并把内部的 ' 换成
         * '\''。Android 的 su 把参数交给 sh -c，按这条规则转义一定安全。
         */
        fun quote(arg: String): String {
            if (arg.isEmpty()) return "''"
            val needsQuote = arg.any {
                it == ' ' || it == '\t' || it == '\'' || it == '"' ||
                    it == '\$' || it == '\\' || it == '&' || it == '|' || it == ';' ||
                    it == '(' || it == ')' || it == '<' || it == '>' || it == '*' || it == '?'
            }
            if (!needsQuote) return arg
            return "'" + arg.replace("'", "'\\''") + "'"
        }
    }
}

/**
 * 按 profile 构造命令。
 *
 * 参数来自上游仓库文档，不是自己编的：
 *  - `tools/realcred/README.md`：`./exp --mode=real_cred`，profile 走 `--profile PATH`
 *    （默认 `/data/local/tmp/cve99491/profile.json`），工作目录走 `--workdir`；
 *  - profile.json 的 `ksu_workdir` 也是 `/data/local/tmp/cve99491`，但那是 **shell 域**才写得进的
 *    目录；本应用只能退到自己的私有目录（见 [build] 的 `workDir`）；
 *  - JANUS-KSU 的 `bin/exploit-prague-99491` 默认从 `/data/local/tmp/kernelsu-prague.ko`
 *    与 `/data/local/tmp/ksud_src` 读模块 / ksud，用环境变量可覆盖（见 [buildFromPack]）。
 */
object TempRootCommandBuilder {

    /** 构造 argv（argv[0] = 入口绝对路径）。 */
    fun build(
        entry: TempRootEntry,
        staged: TempRootStaged,
        workDir: File,
    ): TempRootCommand {
        val argv = mutableListOf<String>()
        argv += staged.entry.absolutePath
        argv += entry.arguments
        // 需要 profile.json 的链路（realcred）：显式给 --profile + --workdir，
        // 不让二进制去猜 /data/local/tmp（应用私有目录才是它写得到的）
        if (entry.extras.contains("profile.json")) {
            argv += "--profile=" + File(workDir, "profile.json").absolutePath
            argv += "--workdir=" + workDir.absolutePath
        }
        return TempRootCommand(argv = argv, profileId = entry.id)
    }

    /**
     * 已导入链路包的命令：入口是包里的 exploit，模块 / ksud 走环境变量。
     *
     * @param entry 命中的 profile
     * @param dir 包目录（`packs/<family>/`）
     * @param exploit 入口（`exploit`）
     * @param module 包内的 `ksu.ko`（可空）
     * @param ksud 包内的 `ksud`（可空）
     */
    fun buildFromPack(
        entry: TempRootEntry,
        dir: File,
        exploit: File,
        module: File?,
        ksud: File?,
    ): TempRootCommand {
        val argv = mutableListOf<String>()
        argv += exploit.absolutePath
        argv += entry.arguments
        // 需要 profile.json 的链路（realcred）：与内置路径同一条规则，显式给 --profile + --workdir，
        // 不让二进制去猜 /data/local/tmp（包目录才是它写得到的）。包内缺这个文件时复核已经拒绝。
        if (entry.extras.contains("profile.json")) {
            argv += "--profile=" + File(dir, "profile.json").absolutePath
            argv += "--workdir=" + dir.absolutePath
        }
        val env = LinkedHashMap<String, String>()
        if (module != null) env["KSU_MODULE"] = module.absolutePath
        if (ksud != null) env["KSUD_SRC"] = ksud.absolutePath
        env["KSU_LABEL"] = entry.family.label
        env["KSU_WORKDIR"] = dir.absolutePath
        return TempRootCommand(argv = argv, profileId = entry.id, env = env)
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
 *
 * 带 [env] 的重载有默认实现（忽略环境变量转调三参版本）：老的假实现不必改也能跑，
 * 但生产实现要覆盖它才能真正把 KSU_MODULE / KSUD_SRC 传给二进制。
 */
interface TempRootProcessHost {
    fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult

    /** 带环境变量的执行（默认忽略环境变量）。 */
    fun run(
        argv: List<String>,
        timeoutMs: Long,
        env: Map<String, String>,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult = run(argv, timeoutMs, onLine)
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
     * 「自检拒绝」类输出 —— 上游 `vuln_precheck.h` 的原话：
     * `refusing to run` / `tracefs is not usable` / `cannot confirm the vulnerability`；
     * JANUS-KSU / XRING-KSU 的脚本门禁则是 `ABORT` / `exit 32` / `exit 33`。
     */
    private val PRECHECK_MARKERS = listOf(
        "refusing to run",
        "tracefs is not usable",
        "cannot confirm the vulnerability",
        "kernel not supported",
        "device not supported",
        "unsupported kernel",
    )

    /** 「权限被拒」类输出：SELinux 的 avc 拒绝、errno 13 / 1、以及 uhid 打不开。 */
    private val DENIAL_MARKERS = listOf(
        "avc: denied",
        "permission denied",
        "operation not permitted",
        "/dev/uhid",
    )

    /** 上游脚本的内核 / 机型门禁退出码（`exit 32` / `exit 33`）。 */
    const val EXIT_KERNEL_MISMATCH: Int = 32

    /** 机型不符。 */
    const val EXIT_DEVICE_MISMATCH: Int = 33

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
     * @param channel 执行通道（root 通道的成功依据是链路退出码，不是「有 root」）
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
        /**
         * 执行通道（放在最后并带默认值：2.6 的位置参数调用一条都不用改）。
         *
         * root 通道（v2.7）的判定必须走另一条路：执行前 `su -c id` 就已经是 uid=0，
         * 拿「有 root」当成功依据会让任何崩溃的链路都显示成功，所以那里只看链路自己的退出码。
         */
        channel: ExecutionChannel = ExecutionChannel.InApp,
    ): TempRootFailureReason? {
        if (startError != null) return TempRootFailureReason.ProcessStartFailed
        if (timedOut) return TempRootFailureReason.Timeout
        if (channel.isRoot) {
            if (looksPrecheckRefused(output)) return TempRootFailureReason.PrecheckRefused
            if (exitCode == EXIT_KERNEL_MISMATCH || exitCode == EXIT_DEVICE_MISMATCH) {
                return TempRootFailureReason.UnsupportedProfile
            }
            if (exitCode != 0) return TempRootFailureReason.NonZeroExit
            return null
        }
        if (rootGranted) return null
        if (looksPrecheckRefused(output)) return TempRootFailureReason.PrecheckRefused
        // 上游脚本的内核 / 机型门禁：退出码本身就说明了原因
        if (exitCode == EXIT_KERNEL_MISMATCH) return TempRootFailureReason.UnsupportedProfile
        if (exitCode == EXIT_DEVICE_MISMATCH) return TempRootFailureReason.UnsupportedProfile
        if (exitCode != 0) {
            if (!inShellDomain && looksDenied(output)) return TempRootFailureReason.ShellDomainRequired
            return TempRootFailureReason.NonZeroExit
        }
        if (!inShellDomain && looksDenied(output)) return TempRootFailureReason.ShellDomainRequired
        return TempRootFailureReason.RootNotGranted
    }
}

/**
 * 「临时 Root」的执行器：复核 → 导出 / 校验包 → 执行 → `su -c id` 判定。
 *
 * **不自动运行**：只有页面上「开始」+ 二次确认之后，UI 才会创建它并调用 [execute]。
 * 每次只跑一次；不重试、不自动恢复、失败后不影响任何其它流程（与刷写完全解耦：
 * 这里既不读也不写 `flashBlockReason`）。
 *
 * 三道门禁在代码里的位置：
 *  1. 页面进入时 [TempRootProfiles.match] 决定按钮能不能点；
 *  2. 用户点「开始」→ 官方二次确认对话框；
 *  3. **本类 [execute] 开头再跑一遍** [TempRootProfiles.match]，并要求命中的 entry 与页面选中的
 *     一致；选了导入包时还要过 [TempRootPackVerify]（内核后缀 / 文件在不在 / sha256 没变）。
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
    /** 导入包根目录（生产 = `filesDir/temproot/packs`）。 */
    private val packRoot: File = File(stageRoot, "packs"),
    /**
     * 导入包的**运行副本**根目录（生产 = `filesDir/temproot/run`）。
     *
     * 导入包绝不在 `packs/` 里直接跑：先整目录拷到这里（[TempRootPackRun.stage]），入口 /
     * `--profile` / `--workdir` / 环境变量全部指向副本，跑完只清理副本。默认取包目录的兄弟目录 `run/`。
     */
    private val packRunRoot: File = File(packRoot.parentFile ?: stageRoot, TempRootPackRun.RUN_DIR),
    /** 取文件 sha256（单测注入假实现）。 */
    private val packHasher: (File) -> String = { TempRootPack.sha256(it) },
    /**
     * 执行通道（v2.6）。
     *
     * 真正的分叉在注入的 [TempRootProcessHost] 上：Shizuku 通道传 [ShizukuShellHost]
     * （见 [TempRootChannelFactory]），它在真正 spawn 之前把入口发布到 `/data/local/tmp`
     * 并把 argv / env 改写成远端路径。本字段只负责在日志里打一行「通道=…」方便排查。
     */
    private val channel: ExecutionChannel = ExecutionChannel.InApp,
) {

    companion object {
        /** 单次执行上限：180s（需求给定）。 */
        const val DEFAULT_TIMEOUT_MS: Long = 180_000L
    }

    /**
     * 跑一次完整流程。
     *
     * @param entry 页面上命中的 profile（调用方已经过 [TempRootProfiles.match]）
     * @param source 用内置包还是已导入的链路包
     * @param emit 逐行回显（UI 负责写日志卡 + AppLog）
     * @return 终态（成功 / 失败），不会抛异常
     */
    fun execute(
        entry: TempRootEntry,
        source: TempRootChainSource = TempRootChainSource.Builtin,
        emit: (TempRootStream, String) -> Unit,
    ): TempRootState {
        fun log(text: String) = emit(TempRootStream.App, text)

        // —— 1. 再核对一次设备事实（页面打开到点「开始」之间可能换了机器 / 升了系统）——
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
        log("链路：" + entry.family.id + " / " + entry.id + " · 来源=" + source.display)
        log("通道=" + channel.logTag)
        when (val match = TempRootProfiles.match(facts)) {
            is TempRootMatch.Supported -> {
                if (match.entry.id != entry.id) {
                    log("profile 变了：" + entry.id + " -> " + match.entry.id)
                    return TempRootState.Failed(
                        reason = TempRootFailureReason.UnsupportedProfile,
                        detail = match.entry.id,
                    )
                }
                log("profile 复核通过：" + match.entry.id + "（" + match.entry.label + "）")
            }

            else -> {
                log("profile 复核未通过：" + match.code)
                return TempRootState.Failed(
                    reason = TempRootFailureReason.UnsupportedProfile,
                    detail = match.code,
                )
            }
        }

        // —— 2. root 探测（v2.7 起分两种语义）——
        //  root 通道：root 就是执行身份，所以「已经有 root」是**前置条件**，不是跳过理由；
        //  其它通道：设备已经有 root 时这条链路没有意义（利用链要的是非特权 shell 域），直接跳过。
        val suBefore = suProbe()
        val rootBefore = TempRootVerdict.isRoot(suBefore)
        if (channel.isRoot) {
            if (!rootBefore) {
                log("root 通道不可用：su -c id 没有返回 uid=0")
                return TempRootState.Failed(
                    reason = TempRootFailureReason.RootUnavailable,
                    detail = suBefore?.trim().orEmpty(),
                )
            }
            log("已检测到 root（" + suBefore?.trim().orEmpty() + "）：以 root 身份执行，无需 Shizuku")
        } else if (rootBefore) {
            log("su -c id 已经是 uid=0，跳过执行（设备已有 root，请改用 root 通道，不需要 Shizuku）")
            return TempRootState.Failed(
                reason = TempRootFailureReason.AlreadyRooted,
                detail = suBefore?.trim().orEmpty(),
            )
        }

        // —— 3. 准备要执行的入口：内置资产导出 / 导入包复核 ——
        val preparation = prepare(entry, source, facts) { text -> log(text) }
        val prepared = when (preparation) {
            is TempRootPreparation.Failed -> return preparation.state
            is TempRootPreparation.Ok -> preparation
        }

        // —— 4. 执行 ——
        val command = prepared.command
        log("执行：" + command.shellLine())
        if (command.env.isNotEmpty()) {
            log("环境变量：" + command.env.keys.joinToString(", ") { it + "=" + command.env[it] })
        }
        val output = mutableListOf<String>()
        val result = try {
            host.run(command.argv, timeoutMs, command.env) { stream, text ->
                output += text
                emit(stream, text)
            }
        } catch (t: Throwable) {
            prepared.releaseRunCopy { text -> log(text) }
            log("启动异常：" + (t.message ?: t.javaClass.simpleName))
            return TempRootState.Failed(
                reason = TempRootFailureReason.ProcessStartFailed,
                detail = t.message ?: t.javaClass.simpleName,
            )
        }
        // 跑完（无论成败）只清理运行副本；原包永远不动
        prepared.releaseRunCopy { text -> log(text) }
        log("退出码=" + result.exitCode + " 超时=" + result.timedOut)

        // —— 5. 用 su -c id 出结论 ——
        val suAfter = suProbe()
        val granted = TempRootVerdict.isRoot(suAfter)
        val inShell = TempRootVerdict.inShellDomain(selinuxProvider())
        val reason = TempRootVerdict.classify(
            channel = channel,
            exitCode = result.exitCode,
            timedOut = result.timedOut,
            startError = result.startError,
            output = output,
            rootGranted = granted,
            inShellDomain = inShell,
        )
        if (reason == null) {
            // root 通道的结论来自「链路退出码 0」（root 在执行前就已经确认过），
            // 其它通道还要求执行后 `su -c id` 真的是 uid=0（那是链路的产出）。
            val rootLine = (suAfter ?: "").trim()
            if (granted) log("su -c id：" + rootLine)
            return TempRootState.Succeeded(
                profileId = entry.id,
                rootIdLine = if (granted) rootLine else "root",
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

    /** 准备好的入口：命令 + （可选）导出目录。 */
    private sealed interface TempRootPreparation {

        /**
         * 准备好的命令。
         *
         * [runDir] 非 null = 导入包的运行副本（`filesDir/temproot/run/<entryId>/`），跑完由
         * [releaseRunCopy] 清理；内置导出没有这一项（由通道自己的 host 清理）。
         */
        data class Ok(val command: TempRootCommand, val runDir: File? = null) : TempRootPreparation

        data class Failed(val state: TempRootState.Failed) : TempRootPreparation
    }

    /**
     * 清理导入包的运行副本（原包永远不动）。
     *
     * Root 通道的 [RootShellHost] 在自己的 run 里已经删过一遍：目录不存在时这里什么都不做、
     * 也不重复记日志；Shizuku / 无线调试 / 应用内通道只清远端目录，本地副本由这里删。
     */
    private fun TempRootPreparation.Ok.releaseRunCopy(log: (String) -> Unit) {
        val dir = runDir ?: return
        if (!dir.exists()) return
        val cleaned = TempRootRootLayout.cleanup(dir)
        log(
            if (cleaned.ok) {
                "已清理运行副本：" + dir.absolutePath +
                    "（" + cleaned.files + " 个文件 / " + cleaned.bytes + " 字节）"
            } else {
                "运行副本清理失败（可手动删除）：" + dir.absolutePath
            },
        )
    }

    /** 内置包 → 导出资产；导入包 → 运行前复核（第三次门禁）。 */
    private fun prepare(
        entry: TempRootEntry,
        source: TempRootChainSource,
        facts: DeviceFacts,
        log: (String) -> Unit,
    ): TempRootPreparation = when (source) {
        TempRootChainSource.Builtin -> prepareBuiltin(entry, log)
        is TempRootChainSource.Imported -> preparePack(entry, source.manifest, facts, log)
    }

    private fun prepareBuiltin(entry: TempRootEntry, log: (String) -> Unit): TempRootPreparation {
        if (!entry.isBuiltin || entry.exploit.isNullOrBlank()) {
            log("这条链路没有内置包：" + entry.id)
            return TempRootPreparation.Failed(
                TempRootState.Failed(
                    reason = TempRootFailureReason.PackMissing,
                    detail = entry.family.id,
                ),
            )
        }
        val workDir = File(stageRoot, entry.id)
        return when (val staged = TempRootAssets.stage(entry, assetSource, workDir, afterChmod = afterChmod)) {
            is TempRootStageResult.Missing -> {
                log("缺少资产：" + staged.assetPaths.joinToString(", "))
                TempRootPreparation.Failed(
                    TempRootState.Failed(
                        reason = TempRootFailureReason.MissingAsset,
                        detail = staged.assetPaths.joinToString(", "),
                    ),
                )
            }

            is TempRootStageResult.Failed -> {
                log("导出失败：" + staged.message)
                TempRootPreparation.Failed(
                    TempRootState.Failed(
                        reason = TempRootFailureReason.StageFailed,
                        detail = staged.message,
                    ),
                )
            }

            is TempRootStageResult.Ok -> {
                log(
                    "已导出 " + staged.staged.files.size + " 个文件，共 " + staged.staged.totalBytes +
                        " 字节 → " + workDir.absolutePath,
                )
                TempRootPreparation.Ok(
                    TempRootCommandBuilder.build(entry, staged.staged, workDir),
                )
            }
        }
    }

    private fun preparePack(
        entry: TempRootEntry,
        manifest: TempRootPackManifest,
        facts: DeviceFacts,
        log: (String) -> Unit,
    ): TempRootPreparation {
        val verified = TempRootPackVerify.verify(
            entry = entry,
            manifest = manifest,
            packRoot = packRoot,
            kernelRelease = facts.kernelRelease,
            hasher = packHasher,
        )
        return when (verified) {
            is TempRootPackVerify.Outcome.Rejected -> {
                log("链路包复核未通过：" + verified.issue.name + " " + verified.detail)
                val reason = when (verified.issue) {
                    TempRootPackIssue.ManifestMissing,
                    TempRootPackIssue.ExploitMissing,
                    -> TempRootFailureReason.PackMissing

                    TempRootPackIssue.ChecksumMismatch,
                    TempRootPackIssue.KernelSuffixInvalid,
                    -> TempRootFailureReason.PackChanged

                    else -> TempRootFailureReason.PackInvalid
                }
                TempRootPreparation.Failed(
                    TempRootState.Failed(reason = reason, detail = verified.issue.name),
                )
            }

            is TempRootPackVerify.Outcome.Ok -> {
                log(
                    "链路包复核通过：" + manifest.family + " · " + manifest.label +
                        " · exploit sha256=" + manifest.sha256.take(12) +
                        " · 目录 " + verified.dir.absolutePath,
                )
                if ((entry.module != null || entry.ksud != null) &&
                    verified.module == null && verified.ksud == null
                ) {
                    log("提示：包内没有 ksu.ko / ksud，需自备（否则最后一步会失败）")
                }
                // —— 先拷贝再执行：包目录只读，入口 / --profile / --workdir / 环境变量全部指向运行副本 ——
                val runDir = TempRootPackRun.runDir(packRunRoot, entry.id)
                when (val copied = TempRootPackRun.stage(verified.dir, runDir)) {
                    is TempRootPackRun.Result.Failed -> {
                        log("复制运行副本失败：" + copied.message)
                        TempRootPreparation.Failed(
                            TempRootState.Failed(
                                reason = TempRootFailureReason.StageFailed,
                                detail = copied.message,
                            ),
                        )
                    }

                    is TempRootPackRun.Result.Ok -> {
                        log(
                            "已复制运行副本：" + copied.files + " 个文件 / " + copied.bytes + " 字节 → " +
                                runDir.absolutePath + "（原包保留在 " + verified.dir.absolutePath + "）",
                        )
                        val exploit = File(runDir, verified.exploit.name)
                        val module = verified.module?.let { File(runDir, it.name) }
                        val ksud = verified.ksud?.let { File(runDir, it.name) }
                        afterChmod?.invoke(exploit)
                        ksud?.let { afterChmod?.invoke(it) }
                        TempRootPreparation.Ok(
                            command = TempRootCommandBuilder.buildFromPack(
                                entry = entry,
                                dir = runDir,
                                exploit = exploit,
                                module = module,
                                ksud = ksud,
                            ),
                            runDir = runDir,
                        )
                    }
                }
            }
        }
    }

    /** 失败补充说明：输出里第一条能说明问题的行（不含设备标识）。 */
    private fun lastMarker(output: List<String>): String =
        output.firstOrNull { line ->
            listOf("refusing to run", "tracefs", "cannot confirm", "not supported").any {
                line.contains(it, ignoreCase = true)
            }
        }?.trim().orEmpty()
}
