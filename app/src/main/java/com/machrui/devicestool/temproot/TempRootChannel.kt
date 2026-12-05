package com.machrui.devicestool.temproot

import android.content.Context
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import android.os.Process as AndroidProcess

/**
 * 执行通道。
 *
 * 三族链路（pyb110 / prague / xring）的入口都要求 **shell 域 `u:r:shell:s0` + uid 2000**，
 * 应用进程（`untrusted_app`）既没有 `/dev/uhid` 也没有 tracefs 权限，所以在应用进程里
 * 直接 exec 必然停在「permission denied」。[Shizuku] 通道借 Shizuku 服务以 shell 身份
 * 起进程 —— 这就是上游 JANUS-KSU / XRING-KSU App 的做法。
 */
enum class ExecutionChannel(
    /** 日志里那一行的值：`通道=Root` / `通道=Shizuku` / `通道=应用内`。 */
    val logTag: String,
) {
    /** 应用进程直接 exec（保留原实现；几乎必然失败，只作为用户显式勾选后的兜底）。 */
    InApp("应用内"),

    /** 经 Shizuku 以 shell 身份 exec。 */
    Shizuku("Shizuku"),

    /**
     * 直接用设备上已有的 root（`su -c`）执行（v2.7）。
     *
     * 为什么它比 Shizuku 更省事：链路入口要的是「比应用进程更高、且能碰 /dev/uhid 与 tracefs 的身份」，
     * root（uid 0）在这两点上是 shell（uid 2000）的严格超集；而且 root 天生无视应用私有目录的
     * 权限位，二进制不用像 Shizuku 通道那样先搬到 `/data/local/tmp`（见 [TempRootShellLayout]），
     * 直接落在 `filesDir/temproot/run/<id>/` 就能执行。
     *
     * 结论：**设备已经 root 的用户完全不需要装 Shizuku**。
     */
    Root("Root"),
    ;

    /**
     * 是否是「借更高身份」的通道：Shizuku 的 shell 域 / 设备已有的 root。
     *
     * 只有 [InApp] 是应用进程自己（`untrusted_app`，几乎必然失败）。
     */
    val isShell: Boolean get() = this != InApp

    /** 是否是 root 通道（`su -c`，uid 0）。 */
    val isRoot: Boolean get() = this == Root

    /** 是否需要 Shizuku（只有 [Shizuku]；[Root] 与 [InApp] 都不碰 binder）。 */
    val needsShizuku: Boolean get() = this == Shizuku
}

/**
 * 通道决策结果。
 *
 * 做成 sealed interface 而不是「返回 Boolean + 单独的错误码」：拒绝时**必须**能给出
 * 明确的 [TempRootFailureReason]（页面要显示原因，日志要能对照），不允许静默回落到应用内执行。
 */
sealed interface TempRootChannelDecision {

    /** 允许执行，并指定走哪条通道。 */
    data class Allowed(val channel: ExecutionChannel) : TempRootChannelDecision

    /** 拒绝执行：[reason] 是分类，[detail] 是给日志 / 页面的一行说明。 */
    data class Rejected(
        val reason: TempRootFailureReason,
        val detail: String,
    ) : TempRootChannelDecision

    /** 是否允许执行。 */
    val isAllowed: Boolean get() = this is Allowed

    /** 允许时的通道；拒绝时为 null。 */
    val channelOrNull: ExecutionChannel? get() = (this as? Allowed)?.channel
}

/**
 * 通道决策（**纯函数**，门禁矩阵就在这一个函数里，单测逐格覆盖）。
 *
 * | profile 匹配 | 已有 root | Shizuku 状态 | 勾选「仍然尝试应用内」 | 结论 |
 * |---|---|---|---|---|
 * | ✗ | 任意 | 任意 | 任意 | 拒绝（UnsupportedProfile） |
 * | ✓ | ✓ | 任意 | 任意 | **Root（推荐，不需要 Shizuku）** |
 * | ✓ | ✗ | Authorized | 任意 | Shizuku |
 * | ✓ | ✗ | 未安装 / 未运行 / 未授权 | ✗ | 拒绝（ShizukuUnavailable） |
 * | ✓ | ✗ | 未安装 / 未运行 / 未授权 | ✓ | 应用内（InApp，几乎必然失败） |
 *
 * 第二行是 v2.7 的关键：**root 优先于 Shizuku**。已经 root 的设备用 `su -c` 直接跑链路即可，
 * 既不用装 Shizuku、也不用授权；勾了「仍然尝试应用内」也仍然走 Root（root 严格优于 shell）。
 *
 * 第三条**不允许**悄悄降级成应用内：链路包 / 资产已经导出、二次确认也点过了，
 * 这时在应用进程里 exec 只会得到一条误导性的「permission denied」，
 * 用户会以为是链路不行，而不是「没授权 Shizuku」。
 */
object TempRootChannelPolicy {

    /** 决策。 */
    fun decide(
        /** 页面复核后是否命中支持列表（[TempRootProfiles.match] 的结果）。 */
        profileSupported: Boolean,
        /** 当前 Shizuku 状态（[ShizukuBridge.status]）。 */
        shizuku: ShizukuStatus,
        /** 用户是否显式勾选了「仍然尝试应用内执行（几乎必然失败）」。 */
        allowInAppFallback: Boolean,
        /**
         * 设备上是否已有可用的 root（`su -c id` 返回 uid=0）。
         *
         * 默认 false：老调用点（以及 2.6 的单测矩阵）行为完全不变。
         */
        rootAvailable: Boolean = false,
    ): TempRootChannelDecision {
        if (!profileSupported) {
            return TempRootChannelDecision.Rejected(
                reason = TempRootFailureReason.UnsupportedProfile,
                detail = "profile 不匹配",
            )
        }
        // root 是 shell 的严格超集：已经有 root 就不必再装 / 授权 Shizuku（v2.7）
        if (rootAvailable) {
            return TempRootChannelDecision.Allowed(ExecutionChannel.Root)
        }
        if (shizuku.isAuthorized) {
            return TempRootChannelDecision.Allowed(ExecutionChannel.Shizuku)
        }
        if (allowInAppFallback) {
            return TempRootChannelDecision.Allowed(ExecutionChannel.InApp)
        }
        return TempRootChannelDecision.Rejected(
            reason = TempRootFailureReason.ShizukuUnavailable,
            detail = shizuku.logText,
        )
    }
}

/**
 * Shizuku 通道的「远端布局」：路径选择 + 命令构造（**全是纯函数**）。
 *
 * ## 为什么二进制不能留在应用私有目录
 *
 * 这一点是整条链路最容易踩的坑，结论写在这里，依据也写清楚：
 *
 *  - Shizuku 起的子进程是 **shell（uid 2000）**，不是应用进程；
 *  - 应用私有目录 `/data/user/0/<pkg>/files/...` 的每一级目录都是
 *    `<app uid>:<app gid> 0700/0771`，**shell 连 traverse（x）权限都没有**，
 *    所以 `/data/user/0/com.machrui.devicestool/files/temproot/<id>/exp`
 *    对 shell 来说就是「Permission denied」，exec 一定失败；
 *  - `/data/local/tmp` 是 `shell:shell 0771`，**shell 身份可读可写可执行**，
 *    且 `noexec` 不适用于它（Android 上 /data/local/tmp 一直是可执行的，
 *    上游 XRING-KSU / JANUS-KSU 的脚本也全部把二进制放这里）；
 *  - 应用进程**能**把自己的字节写进 shell 的 stdin（这是进程间管道，不看 SELinux 文件权限），
 *    所以「应用读 assets → 写进 `sh -c 'cat > 远端路径'` 的 stdin」是唯一不依赖
 *    root、不依赖 `pm install`、也不需要 `cp`（cp 要读源文件，shell 读不了）的搬运方式。
 *
 * 写入后还会用 `wc -c` 回读字节数核对：`cat` 在磁盘满 / SELinux 拒绝时也可能退出码 0，
 * 不核对就会出现「推上去一个 0 字节文件，exec 静默失败」这种极难排查的现场
 * （上游 `docs/exp.md` 记录过同类坑）。
 */
object TempRootShellLayout {

    /** 远端根目录（shell 可读写；每次运行结束会 `rm -rf` 清掉，不在设备上留 exploit）。 */
    const val REMOTE_ROOT: String = "/data/local/tmp/devicestool-temproot"

    /** 文件名里允许出现的字符（其余替换成 `_`）：防路径穿越，也防 shell 元字符。 */
    private val UNSAFE = Regex("[^A-Za-z0-9._-]")

    /** 单个路径段的安全化（`..` / 空串 → `file`）。 */
    fun safeSegment(name: String): String {
        val cleaned = name.trim().replace(UNSAFE, "_")
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "file" else cleaned
    }

    /** 相对路径（可含 `/`）逐段安全化；绝对路径的 `/` 会被压平。 */
    fun safeRelative(path: String): String =
        path.split('/').filter { it.isNotEmpty() }.joinToString("/") { safeSegment(it) }

    /** 某条链路的远端目录：`/data/local/tmp/devicestool-temproot/<entryId>`。 */
    fun remoteDir(entryId: String): String = REMOTE_ROOT + "/" + safeRelative(entryId)

    /**
     * 统一分隔符。
     *
     * Android 上路径永远是 `/`；但这份逻辑要能在**纯 JVM 单测**（Windows / macOS 上跑
     * Gradle）里验证，那里的 [java.io.File.getAbsolutePath] 会用 `\`，不归一会导致
     * 「本地路径翻译不到远端」而误判成「入口路径翻译失败」。归一之后两端行为一致。
     */
    fun normalize(path: String): String = path.replace('\\', '/')

    /** 远端文件绝对路径。 */
    fun remoteFile(entryId: String, name: String): String = remoteDir(entryId) + "/" + safeRelative(name)

    /** 路径是否落在远端根目录下（防御性检查：绝不让 shell 去 exec 应用私有目录）。 */
    fun isRemote(path: String): Boolean = path.startsWith(REMOTE_ROOT + "/")

    /**
     * shell 域的基础环境变量。
     *
     * 空 env 会让二进制里 `execvp("sh")` 这类调用直接失败（找不到 PATH），
     * 所以每次都显式给一份最小可用环境。
     */
    fun baseEnv(workDir: String): Map<String, String> = linkedMapOf(
        "PATH" to "/sbin:/system/sbin:/system/bin:/system/xbin",
        "HOME" to workDir,
        "TMPDIR" to workDir,
    )

    /** `mkdir -p <dir>`。 */
    fun mkdirArgv(dir: String): List<String> = sh("mkdir -p " + TempRootCommand.quote(dir))

    /** 把 stdin 原样写到远端路径（字节由应用进程写入管道，不经过 shell 的参数）。 */
    fun writeArgv(path: String): List<String> = sh("cat > " + TempRootCommand.quote(path))

    /** 置可执行位。 */
    fun chmodArgv(path: String): List<String> = sh("chmod 755 " + TempRootCommand.quote(path))

    /** 回读字节数（校验搬运完整性）。 */
    fun sizeArgv(path: String): List<String> = sh("wc -c < " + TempRootCommand.quote(path))

    /** 清理远端目录（运行结束即删，避免在设备上留下 exploit）。 */
    fun removeArgv(dir: String): List<String> = sh("rm -rf " + TempRootCommand.quote(dir))

    private fun sh(script: String): List<String> = listOf("sh", "-c", script)

    /**
     * 把一条**本地**路径翻译成远端路径。
     *
     * 不在 [localDir] 之下的一律原样返回（例如本来就是 `/data/local/tmp/...` 的配置值）。
     */
    fun translatePath(value: String, localDir: String, remoteDir: String): String {
        val dir = normalize(localDir).trimEnd('/')
        val path = normalize(value)
        if (path == dir) return remoteDir
        val prefix = dir + "/"
        if (!path.startsWith(prefix)) return path
        return remoteDir + "/" + safeRelative(path.substring(prefix.length))
    }

    /**
     * argv 翻译：`argv[0]`（入口）与 `--profile=PATH` / `--workdir=PATH` 这类
     * `--key=path` 形态都要换成远端路径，否则二进制会去读应用私有目录（读不到）。
     */
    fun translateArgv(argv: List<String>, localDir: String, remoteDir: String): List<String> =
        argv.map { arg ->
            val equals = arg.indexOf('=')
            if (arg.startsWith("--") && equals > 0) {
                arg.substring(0, equals + 1) + translatePath(
                    arg.substring(equals + 1),
                    localDir,
                    remoteDir,
                )
            } else {
                translatePath(arg, localDir, remoteDir)
            }
        }

    /** 环境变量值里也可能是路径（`KSU_MODULE` / `KSUD_SRC` / `KSU_WORKDIR`），一并翻译。 */
    fun translateEnv(
        env: Map<String, String>,
        localDir: String,
        remoteDir: String,
    ): Map<String, String> = env.mapValues { (_, value) -> translatePath(value, localDir, remoteDir) }

    /**
     * 一次启动的完整计划：**argv / env / workDir 全是远端值**。
     *
     * @param argv 本地 argv（`argv[0]` 是应用私有目录里的入口）
     * @param env 本地环境变量（可能带私有目录路径）
     * @param localDir 入口所在的本地目录（`filesDir/temproot/<entryId>` 或包目录）
     * @param entryId 链路 id（决定远端目录名）
     */
    fun plan(
        argv: List<String>,
        env: Map<String, String>,
        localDir: String,
        entryId: String,
    ): TempRootShellLaunch {
        val remote = remoteDir(entryId)
        val translatedArgv = translateArgv(argv, localDir, remote)
        return TempRootShellLaunch(
            argv = translatedArgv,
            env = baseEnv(remote) + translateEnv(env, localDir, remote),
            workDir = remote,
            remoteDir = remote,
            remoteEntry = translatedArgv.firstOrNull().orEmpty(),
        )
    }
}

/** Shizuku 通道的启动计划（远端 argv / env / workDir）。 */
data class TempRootShellLaunch(
    val argv: List<String>,
    /** 传给子进程的环境变量（已合并 [TempRootShellLayout.baseEnv]）。 */
    val env: Map<String, String>,
    /** 子进程工作目录（远端目录）。 */
    val workDir: String,
    /** 远端目录（运行结束后整目录删除）。 */
    val remoteDir: String,
    /** 远端入口绝对路径（`argv[0]`）。 */
    val remoteEntry: String,
) {
    /** 日志用的一行命令。 */
    fun shellLine(): String = argv.joinToString(" ") { TempRootCommand.quote(it) }
}

/** 发布结果。 */
sealed interface TempRootPublishResult {

    /** 发布成功。 */
    data class Ok(
        val remoteDir: String,
        val remoteEntry: String,
        val files: Int,
        val totalBytes: Long,
    ) : TempRootPublishResult

    /** 发布失败（建目录 / 写文件 / 校验大小 / chmod 任一步失败）。 */
    data class Failed(val message: String) : TempRootPublishResult
}

/**
 * 把本地文件搬到 shell 身份读得到的位置（Shizuku 通道专用）。
 *
 * 抽成接口是为了让 [ShizukuShellHost] 能在单测里用假实现跑通整条「发布 → 改写 → 执行」。
 */
interface TempRootRemotePublisher {

    /**
     * 发布入口所在目录下的所有普通文件。
     *
     * @param entryId 链路 id（远端目录名）
     * @param localDir 本地目录（应用私有目录）
     * @param entryName 入口文件名（发布完要对它 chmod 755）
     * @param log 逐行日志（写进页面的日志卡）
     */
    fun publish(
        entryId: String,
        localDir: File,
        entryName: String,
        log: (String) -> Unit,
    ): TempRootPublishResult
}

/**
 * 用 Shizuku（shell 身份）把文件写进 `/data/local/tmp/devicestool-temproot/<id>/`。
 *
 * 每一步都用独立的 shell 进程（`sh -c ...`），写完 `wc -c` 核对字节数，
 * 最后 `chmod 755` 入口 —— 细节依据见 [TempRootShellLayout] 的 KDoc。
 */
class ShizukuRemotePublisher(
    private val bridge: ShizukuRuntime = ShizukuBridge,
    /** 单条辅助命令（mkdir / wc / chmod）的超时。 */
    private val commandTimeoutMs: Long = 15_000L,
) : TempRootRemotePublisher {

    override fun publish(
        entryId: String,
        localDir: File,
        entryName: String,
        log: (String) -> Unit,
    ): TempRootPublishResult {
        val files = localDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) {
            return TempRootPublishResult.Failed("本地没有可发布的文件：" + localDir.absolutePath)
        }

        val remoteDir = TempRootShellLayout.remoteDir(entryId)
        val mkdir = runCommand(
            TempRootShellLayout.mkdirArgv(remoteDir),
            TempRootShellLayout.REMOTE_ROOT,
        )
        if (mkdir.exitCode != 0) {
            return TempRootPublishResult.Failed("创建远端目录失败：exit=" + mkdir.exitCode + " " + mkdir.text)
        }

        var total = 0L
        for (file in files) {
            val bytes = try {
                file.readBytes()
            } catch (t: Throwable) {
                return TempRootPublishResult.Failed("读取本地文件失败：" + file.name + " " + describe(t))
            }
            val remotePath = TempRootShellLayout.remoteFile(entryId, file.name)
            val written = runCommand(
                TempRootShellLayout.writeArgv(remotePath),
                TempRootShellLayout.REMOTE_ROOT,
                stdin = bytes,
            )
            if (written.exitCode != 0) {
                return TempRootPublishResult.Failed(
                    "写入远端失败：" + file.name + " exit=" + written.exitCode + " " + written.text,
                )
            }
            val size = runCommand(
                TempRootShellLayout.sizeArgv(remotePath),
                TempRootShellLayout.REMOTE_ROOT,
            )
            val actual = size.text.trim().toLongOrNull()
            if (size.exitCode != 0 || actual != bytes.size.toLong()) {
                return TempRootPublishResult.Failed(
                    "远端文件大小不一致：" + file.name + " 期望=" + bytes.size +
                        " 实际=" + (actual ?: -1) + " " + size.text,
                )
            }
            total += bytes.size
        }

        val remoteEntry = TempRootShellLayout.remoteFile(entryId, entryName)
        val chmod = runCommand(
            TempRootShellLayout.chmodArgv(remoteEntry),
            TempRootShellLayout.REMOTE_ROOT,
        )
        if (chmod.exitCode != 0) {
            return TempRootPublishResult.Failed(
                "置可执行位失败：" + remoteEntry + " exit=" + chmod.exitCode + " " + chmod.text,
            )
        }
        log("已发布 " + files.size + " 个文件（" + total + " 字节）→ " + remoteDir + "，入口 chmod 755")
        return TempRootPublishResult.Ok(
            remoteDir = remoteDir,
            remoteEntry = remoteEntry,
            files = files.size,
            totalBytes = total,
        )
    }

    private fun runCommand(
        argv: List<String>,
        workDir: String,
        stdin: ByteArray? = null,
    ): TempRootShellOutcome = ShizukuShellExecutor(bridge, commandTimeoutMs).execute(
        argv = argv,
        env = TempRootShellLayout.baseEnv(workDir),
        workDir = workDir,
        stdin = stdin,
        timeoutMs = commandTimeoutMs,
        onLine = null,
    )

    private fun describe(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
}

/** 一条短命令的结果（内部用）。 */
internal data class TempRootShellOutcome(
    val exitCode: Int,
    val text: String,
    val timedOut: Boolean = false,
    val startError: String? = null,
)

/**
 * 用 [ShizukuRuntime] 跑一条命令并读回输出（stdout + stderr）。
 *
 * 双线程读流（与 [SystemTempRootProcessHost] 同样的理由：单线程读会死锁），
 * 超时先 `destroy` 再宽限后 `destroyForcibly`。
 */
internal class ShizukuShellExecutor(
    private val bridge: ShizukuRuntime,
    private val graceMs: Long = 2_000L,
) {

    /**
     * @param stdin 非 null 时写进子进程 stdin 并关闭（`cat > path` 用得到）
     * @param onLine 非 null 时逐行回显（真正的链路执行）；null 时不回显只收集
     */
    fun execute(
        argv: List<String>,
        env: Map<String, String>,
        workDir: String,
        stdin: ByteArray?,
        timeoutMs: Long,
        onLine: ((TempRootStream, String) -> Unit)?,
    ): TempRootShellOutcome {
        val process = try {
            bridge.newShellProcess(argv, env, workDir)
        } catch (t: Throwable) {
            return TempRootShellOutcome(
                exitCode = START_FAILED_EXIT,
                text = "",
                startError = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
            )
        }

        if (stdin != null) {
            try {
                process.outputStream.use { out ->
                    out.write(stdin)
                    out.flush()
                }
            } catch (t: Throwable) {
                // 写不进去（进程已退出 / 管道断了）：不中断，让后续读流 / exitValue 给出真实结论
            }
        } else {
            try {
                process.outputStream.close()
            } catch (t: Throwable) {
                // 同上
            }
        }

        val collected = java.util.Collections.synchronizedList(mutableListOf<String>())
        val readers = listOf(
            drain(process.inputStream, TempRootStream.Stdout, collected, onLine),
            drain(process.errorStream, TempRootStream.Stderr, collected, onLine),
        )
        readers.forEach { it.isDaemon = true; it.start() }

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            false
        }
        if (!finished) {
            try {
                process.destroy()
            } catch (t: Throwable) {
                // 忽略
            }
            val exited = try {
                process.waitFor(graceMs, TimeUnit.MILLISECONDS)
            } catch (t: Throwable) {
                false
            }
            if (!exited) {
                try {
                    process.destroyForcibly()
                } catch (t: Throwable) {
                    // 忽略
                }
            }
            readers.forEach { it.join(500L) }
            return TempRootShellOutcome(
                exitCode = TIMEOUT_EXIT,
                text = collected.joinToString("\n"),
                timedOut = true,
            )
        }

        readers.forEach { it.join(1_000L) }
        val exit = try {
            process.exitValue()
        } catch (t: Throwable) {
            -1
        }
        return TempRootShellOutcome(exitCode = exit, text = collected.joinToString("\n"))
    }

    private fun drain(
        stream: InputStream,
        kind: TempRootStream,
        collected: MutableList<String>,
        onLine: ((TempRootStream, String) -> Unit)?,
    ): Thread = Thread {
        try {
            stream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    collected += line
                    onLine?.invoke(kind, line)
                }
            }
        } catch (t: Throwable) {
            // 流被关掉是正常路径（进程退出 / destroy），不当作错误
        }
    }

    companion object {
        /** 进程起不来时的约定退出码（与 ProcessBuilder 的 127 对齐）。 */
        const val START_FAILED_EXIT: Int = 127

        /** 超时约定退出码（与终端执行器 / [SystemTempRootProcessHost] 一致）。 */
        const val TIMEOUT_EXIT: Int = 124
    }
}

/**
 * Shizuku 通道的执行器：**对 [TempRootRunner] 完全透明**。
 *
 * Runner 拿到的 argv 是「应用私有目录里的入口 + 本地路径参数」，本类在真正 spawn 之前
 * 做三件事：
 *  1. 把 `argv[0]` 所在目录整个发布到 `/data/local/tmp/devicestool-temproot/<id>/`
 *     （shell 读不到应用私有目录，这一步不能省）；
 *  2. 把 argv / env 里的本地路径改写成远端路径（[TempRootShellLayout.plan]）；
 *  3. 用 Shizuku 以 shell 身份起进程，读流、超时强杀，结束（无论成败）删掉远端目录。
 *
 * 运行前复核（内核后缀 / 文件是否在 / sha256 未变）仍然由 Runner 在调用 [run] 之前完成，
 * 所以通道分叉位于「复核通过之后、真正 spawn 之前」，不会绕过第三次门禁。
 */
class ShizukuShellHost(
    private val publisher: TempRootRemotePublisher = ShizukuRemotePublisher(),
    private val bridge: ShizukuRuntime = ShizukuBridge,
    /** 超时后给进程的宽限时间。 */
    private val graceMs: Long = 2_000L,
    /** 保留远端文件（默认 false：跑完就删，别在设备上留 exploit）。 */
    private val keepRemoteFiles: Boolean = false,
) : TempRootProcessHost {

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult = run(argv, timeoutMs, emptyMap(), onLine)

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        env: Map<String, String>,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult {
        fun app(text: String) = onLine(TempRootStream.App, text)

        app("通道=" + ExecutionChannel.Shizuku.logTag)
        if (argv.isEmpty()) {
            return TempRootRunResult(exitCode = 127, startError = "argv 为空")
        }
        val entry = File(argv[0])
        val localDir = entry.parentFile
            ?: return TempRootRunResult(exitCode = 127, startError = "入口没有父目录：" + argv[0])

        when (val published = publisher.publish(localDir.name, localDir, entry.name) { app(it) }) {
            is TempRootPublishResult.Failed -> {
                app("发布失败：" + published.message)
                return TempRootRunResult(exitCode = 127, startError = published.message)
            }

            is TempRootPublishResult.Ok -> {
                val launch = TempRootShellLayout.plan(
                    argv = argv,
                    env = env,
                    localDir = localDir.absolutePath,
                    entryId = localDir.name,
                )
                if (!TempRootShellLayout.isRemote(launch.remoteEntry)) {
                    app("入口不在远端目录：" + launch.remoteEntry)
                    return TempRootRunResult(
                        exitCode = 127,
                        startError = "入口路径翻译失败：" + launch.remoteEntry,
                    )
                }
                app("远端执行：" + launch.shellLine())
                app("工作目录：" + launch.workDir + "（shell / uid 2000）")
                val outcome = ShizukuShellExecutor(bridge, graceMs).execute(
                    argv = launch.argv,
                    env = launch.env,
                    workDir = launch.workDir,
                    stdin = null,
                    timeoutMs = timeoutMs,
                    onLine = onLine,
                )
                if (!keepRemoteFiles) {
                    cleanup(launch.remoteDir) { app(it) }
                }
                return TempRootRunResult(
                    exitCode = outcome.exitCode,
                    timedOut = outcome.timedOut,
                    startError = outcome.startError,
                )
            }
        }
    }

    /** 清理远端目录；失败只记一行（不影响结论）。 */
    private fun cleanup(remoteDir: String, log: (String) -> Unit) {
        val outcome = ShizukuShellExecutor(bridge, graceMs).execute(
            argv = TempRootShellLayout.removeArgv(remoteDir),
            env = TempRootShellLayout.baseEnv(TempRootShellLayout.REMOTE_ROOT),
            workDir = TempRootShellLayout.REMOTE_ROOT,
            stdin = null,
            timeoutMs = 15_000L,
            onLine = null,
        )
        log(
            if (outcome.exitCode == 0) {
                "已清理远端目录：" + remoteDir
            } else {
                "远端目录清理失败（可手动删除）：" + remoteDir
            },
        )
    }
}


/**
 * root 通道的命令构造（**纯函数**，单测逐条核对）。
 *
 * 与 Shizuku 通道最大的不同：**不需要发布**。Shizuku 的子进程是 shell（uid 2000），
 * 读不到 `/data/user/0/<pkg>`（每一级目录的 x 位都不给它），所以要先经 stdin 把二进制
 * 搬进 `/data/local/tmp`（见 [TempRootShellLayout]）；而 `su -c` 的子进程是 **uid 0**，
 * 权限位对它不生效，直接 exec 应用私有目录里的文件即可 —— 少一次搬运、少一次回读校验、
 * 也少一处会在设备上留下 exploit 的目录。
 *
 * 环境变量（KSU_MODULE / KSU_LABEL / KSUD_SRC）不能靠 ProcessBuilder 传：`su -c` 只收
 * **一行字符串**，交给 sh 再解析。所以这里把它们拼成 `K=V K=V <入口> <参数…>` 的前缀，
 * 每个值都过 [TempRootCommand.quote]（POSIX 单引号转义）。
 */
object RootShellCommand {

    /** `su -c` 那一行：环境变量前缀 + 入口 + 参数（全部按 POSIX 规则转义）。 */
    fun line(command: TempRootCommand): String {
        val parts = mutableListOf<String>()
        command.env.forEach { (key, value) -> parts += key + "=" + TempRootCommand.quote(value) }
        parts += command.argv.joinToString(" ") { TempRootCommand.quote(it) }
        return parts.joinToString(" ")
    }

    /** 完整的 argv：`[su, -c, <line>]`（与 flash/ 里的 `su -c` 通道形态一致）。 */
    fun build(command: TempRootCommand, suBinary: String = "su"): List<String> =
        listOf(suBinary, "-c", line(command))

    /** 远端 / 私有目录的兜底清理：`su -c "rm -rf <dir>"`（正常路径由应用自己删）。 */
    fun removeArgv(dir: String, suBinary: String = "su"): List<String> =
        listOf(suBinary, "-c", "rm -rf " + TempRootCommand.quote(dir))
}

/**
 * root 通道的目录布局与清理（纯逻辑，单测用临时目录跑）。
 *
 * 布局：`filesDir/temproot/run/<entryId>/`。
 * 单独一层 `run/` 的原因：Shizuku 通道的导出目录直接是 `filesDir/temproot/<entryId>/`，
 * 两者共用会互相覆盖（同一个 entryId 的二进制内容不同：root 通道不需要保证 shell 可读）。
 */
object TempRootRootLayout {

    /** run 目录名。 */
    const val RUN_DIR: String = "run"

    /** run 根目录：`filesDir/temproot/run`。 */
    fun runRoot(stageRoot: File): File = File(stageRoot, RUN_DIR)

    /** 某条链路的运行目录：`filesDir/temproot/run/<entryId>`（段名经 [TempRootShellLayout.safeRelative]）。 */
    fun runDir(stageRoot: File, entryId: String): File =
        File(runRoot(stageRoot), TempRootShellLayout.safeRelative(entryId))

    /** 清理结果（日志里报「删了几个文件、多少字节」）。 */
    data class Cleanup(val files: Int, val bytes: Long, val ok: Boolean)

    /**
     * 删除运行目录。
     *
     * @param deleter 实际删除动作（单测可注入；生产用 [File.deleteRecursively]）
     */
    fun cleanup(dir: File, deleter: (File) -> Boolean = { it.deleteRecursively() }): Cleanup {
        if (!dir.exists()) return Cleanup(files = 0, bytes = 0L, ok = true)
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        val bytes = files.sumOf { it.length() }
        return Cleanup(files = files.size, bytes = bytes, ok = deleter(dir))
    }
}

/**
 * root 通道的执行器：对 [TempRootRunner] 完全透明（与 [ShizukuShellHost] 同形）。
 *
 * 做三件事：
 *  1. 把 runner 给的 argv / env 拼成一行 `su -c "<line>"`（[RootShellCommand]）；
 *  2. 以 root 身份执行，读流 / 超时强杀的细节交给内层 [host]（生产 = [SystemTempRootProcessHost]）；
 *  3. **无论成败**删掉 `filesDir/temproot/run/<id>/`（不在设备上留 exploit 二进制）。
 *
 * 运行前复核（内核后缀 / 文件是否在 / sha256 未变）仍由 [TempRootRunner] 在调用 [run]
 * 之前完成 —— 通道分叉依旧位于「复核通过之后、真正 spawn 之前」。
 *
 * ## 绝不删已导入的包
 *
 * 2.13 及更早：导入包的入口就在 `filesDir/temproot/packs/<family>/`，第 3 步的清理把**包目录**
 * 整个删掉，跑一次链路用户就得重新导入。现在 [TempRootRunner] 先把包拷到 `run/<entryId>/` 再执行
 * （[TempRootPackRun]），这里再加一道兜底：入口目录落在 [packRoot] 之下时**拒绝清理**并记一行日志。
 */
class RootShellHost(
    /** 真正 spawn 的实现（单测注入假实现）。 */
    private val host: TempRootProcessHost = SystemTempRootProcessHost(),
    /** su 的位置（KernelSU / Magisk 的 su 在 PATH 里；这里允许覆盖）。 */
    private val suBinary: String = "su",
    /** 保留运行目录（默认 false：跑完就删）。 */
    private val keepRunFiles: Boolean = false,
    /** 删除动作（单测注入记录器）。 */
    private val deleter: (File) -> Boolean = { it.deleteRecursively() },
    /** 已导入包根目录（生产 = `filesDir/temproot/packs`）；它下面的目录**绝不**清理。 */
    private val packRoot: File? = null,
) : TempRootProcessHost {

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult = run(argv, timeoutMs, emptyMap(), onLine)

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        env: Map<String, String>,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult {
        fun app(text: String) = onLine(TempRootStream.App, text)

        app("通道=" + ExecutionChannel.Root.logTag + "（su -c · uid 0 · 无需 Shizuku）")
        if (argv.isEmpty()) {
            return TempRootRunResult(exitCode = 127, startError = "argv 为空")
        }
        val entry = File(argv[0])
        val localDir = entry.parentFile
            ?: return TempRootRunResult(exitCode = 127, startError = "入口没有父目录：" + argv[0])
        app("root 执行：" + localDir.absolutePath + "（应用私有目录，root 可读，无需搬运）")

        val command = TempRootCommand(argv = argv, profileId = localDir.name, env = env)
        val suArgv = RootShellCommand.build(command, suBinary)
        val result = host.run(suArgv, timeoutMs, emptyMap(), onLine)

        if (!keepRunFiles) {
            if (packRoot != null && TempRootPackRun.isUnder(localDir, packRoot)) {
                // 兜底：入口目录在 packs/ 下时绝不删（原来的 bug 就是这里把已导入的包删了）。
                // 正常路径下 Runner 已经把包拷到 run/<entryId>/，这里不会命中。
                app("已跳过清理：这是已导入的链路包目录，必须保留：" + localDir.absolutePath)
            } else {
                val cleaned = TempRootRootLayout.cleanup(localDir, deleter)
                app(
                    if (cleaned.ok) {
                        "已清理运行目录：" + localDir.absolutePath +
                            "（" + cleaned.files + " 个文件 / " + cleaned.bytes + " 字节）"
                    } else {
                        "运行目录清理失败（可手动删除）：" + localDir.absolutePath
                    },
                )
            }
        }
        return result
    }
}

/** 生产环境的执行器工厂（按通道选 host；逻辑与 [TempRootRunnerFactory] 一致）。 */
object TempRootChannelFactory {

    /**
     * 建一个执行器。
     *
     * @param channel 页面门禁给出的通道（[TempRootChannelPolicy]）
     */
    /**
     * 导出根目录（**纯函数**，单测直接核对路径选择）。
     *
     * root 通道多套一层 `run/`：它的二进制只给 root 用（不用保证 shell 可读），
     * 与 Shizuku 通道的 `filesDir/temproot/<entryId>/` 分开，避免同一个 entryId 的两个通道互相覆盖。
     */
    fun stageRootFor(temprootRoot: File, channel: ExecutionChannel): File =
        if (channel.isRoot) File(temprootRoot, TempRootRootLayout.RUN_DIR) else temprootRoot

    /** 已导入链路包目录：`filesDir/temproot/packs`（与通道无关）。 */
    fun packRootFor(temprootRoot: File): File = File(temprootRoot, "packs")

    fun create(context: Context, channel: ExecutionChannel): TempRootRunner {
        val root = File(context.filesDir, TempRootAssets.ROOT_DIR)
        val host: TempRootProcessHost = when (channel) {
            ExecutionChannel.Root -> RootShellHost(packRoot = packRootFor(root))
            ExecutionChannel.Shizuku -> ShizukuShellHost()
            ExecutionChannel.InApp -> SystemTempRootProcessHost()
        }
        // root 通道：二进制落在 filesDir/temproot/run/<id>/（root 无视权限位，不用搬去 /data/local/tmp）
        val stageRoot = stageRootFor(root, channel)
        return TempRootRunner(
            assetSource = AssetManagerTempRootAssetSource(context.assets),
            host = host,
            stageRoot = stageRoot,
            factsProvider = { AndroidDeviceFacts.read() },
            uidProvider = { AndroidProcess.myUid() },
            selinuxProvider = { AndroidDeviceFacts.selinuxContext() },
            suProbe = { AndroidDeviceFacts.suId() },
            afterChmod = { file -> chmod755(file) },
            // 导入包永远在 filesDir/temproot/packs（root 通道的 stageRoot 只是它下面的 run/）
            packRoot = packRootFor(root),
            // 只是为了让 Runner 在日志首行打对「通道=…」；真正的分叉在上面选的 host 上
            channel = channel,
        )
    }

    /** `chmod 755`：File.setExecutable 在某些 FUSE 语义下不生效，用系统 chmod 兜底。 */
    private fun chmod755(file: File) {
        try {
            val process = ProcessBuilder("chmod", "0755", file.absolutePath)
                .redirectErrorStream(true)
                .start()
            process.waitFor(2, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            // 兜底动作失败不影响后续（shizuku 通道远端还会再 chmod 一次）
        }
    }
}
