package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.ExecutionChannel
import com.machrui.devicestool.temproot.ShizukuBridge
import com.machrui.devicestool.temproot.ShizukuRuntime
import com.machrui.devicestool.temproot.ShizukuShellExecutor
import com.machrui.devicestool.temproot.SystemTempRootProcessHost
import com.machrui.devicestool.temproot.TempRootCommand
import com.machrui.devicestool.temproot.TempRootFailureReason
import com.machrui.devicestool.temproot.TempRootProcessHost
import com.machrui.devicestool.temproot.TempRootPublishResult
import com.machrui.devicestool.temproot.TempRootRemotePublisher
import com.machrui.devicestool.temproot.TempRootRunResult
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.TempRootStream
import com.machrui.devicestool.temproot.TempRootVerdict
import com.machrui.devicestool.temproot.ShizukuRemotePublisher
import java.io.File

/**
 * 载荷执行器：把 [PayloadLaunchPlan] 的四步真的跑一遍（**同步阻塞**，调用方放 IO 线程）。
 *
 * 与参考实现的对应关系（`PrivilegeEscalator.runBundledFlow`）：
 *
 *  1. **写文件** —— 参考实现 `installPayload()`：`cat > '<dest>' && chmod 0755 '<dest>'`
 *     （见 `StellarShellController`）。本应用对应 [PayloadLaunch.installArgv] /
 *     [PayloadLaunch.chmodArgv]；root 通道直接写应用私有目录（root 不看权限位，不用搬）。
 *  2. **执行** —— 参考实现 `executeCommand("LD_PRELOAD=<payload> /system/bin/id")`。
 *     本应用对应 [PayloadLaunch.execArgv]。
 *  3. **判读** —— 参考实现 `waitForRootSu()` 反复探 `su -c id` 直到出现 `uid=0`。
 *     本应用复用既有的 [TempRootVerdict.classify]。
 *
 * **不做的事**：不 `dlopen`、不 `System.loadLibrary`（参考实现也不是这么干的，
 * 见 [PayloadLaunch] 的 KDoc）、不把载荷解进 APK、不联网。
 *
 * @param host 执行命令的通道（root / Shizuku / 应用内）
 * @param channel 通道类型（决定成功判据与是否需要发布）
 * @param publisher shell 通道的发布器（把文件搬到 shell 读得到的位置）
 * @param suProbe `su -c id` 的输出（判读用；null = 没有 su）
 */
class PayloadExecutor(
    private val host: TempRootProcessHost,
    private val channel: ExecutionChannel,
    private val publisher: TempRootRemotePublisher? = null,
    private val timeoutMs: Long = PayloadLaunch.TIMEOUT_MS,
    private val suProbe: () -> String? = { null },
    private val deleter: (File) -> Boolean = { it.deleteRecursively() },
) {

    /**
     * 执行一次。
     *
     * @param entry 选中的载荷
     * @param bytes 载荷内容（从索引里带过来；执行前会重新核对 sha256）
     * @param stageDir 本地暂存目录（`filesDir/temproot/payloads/run/<id>`）
     */
    fun execute(
        entry: PayloadEntry,
        bytes: ByteArray,
        stageDir: File,
        emit: (TempRootStream, String) -> Unit,
    ): TempRootState {
        fun log(text: String) = emit(TempRootStream.App, text)

        log("==== 执行载荷 " + entry.id + "（" + entry.kind.label + "） ====")
        log("通道=" + channel.logTag + " · 来源=" + entry.source.display)
        log("sha256=" + entry.sha256 + " size=" + bytes.size)

        // —— 1. 运行前复核：内容没被换过 ——
        val actual = PayloadLibrary.sha256(bytes)
        if (!actual.equals(entry.sha256, ignoreCase = true)) {
            log("sha256 不一致：期望 " + entry.sha256.take(12) + " 实际 " + actual.take(12))
            return TempRootState.Failed(TempRootFailureReason.PackChanged, entry.id)
        }

        // —— 2. 落盘 ——
        val localFile = File(stageDir, entry.source.fileName)
        try {
            if (!stageDir.isDirectory && !stageDir.mkdirs() && !stageDir.isDirectory) {
                return TempRootState.Failed(TempRootFailureReason.StageFailed, stageDir.name)
            }
            localFile.writeBytes(bytes)
            localFile.setExecutable(true, false)
        } catch (t: Throwable) {
            log("写盘失败：" + (t.message ?: t.javaClass.simpleName))
            return TempRootState.Failed(TempRootFailureReason.StageFailed, localFile.name)
        }

        // —— 3. 决定最终路径 ——
        val destination = if (channel.isRoot) {
            log("root 通道：载荷留在应用私有目录（uid 0 不看权限位，不用搬运）")
            localFile.absolutePath
        } else {
            val remote = publisher
                ?: return TempRootState.Failed(
                    TempRootFailureReason.ProcessStartFailed,
                    "shell 通道缺少发布器",
                )
            when (val published = remote.publish(entry.id, stageDir, localFile.name) { log(it) }) {
                is TempRootPublishResult.Failed -> {
                    log("发布失败：" + published.message)
                    return TempRootState.Failed(TempRootFailureReason.StageFailed, published.message)
                }

                is TempRootPublishResult.Ok -> published.remoteEntry
            }
        }
        log("载荷路径：" + destination)

        // —— 4. 装载计划（模板校验 + 四条 argv） ——
        val plan = PayloadLaunch.plan(entry, destination)
        when (val check = plan.check) {
            is PayloadCommandCheck.Invalid -> {
                log("调用模板非法：" + check.issue.label + " " + check.detail)
                return TempRootState.Failed(TempRootFailureReason.PackInvalid, check.issue.label)
            }

            is PayloadCommandCheck.Ok -> log("执行命令：" + check.commandLine)
        }

        // —— 5. 执行 ——
        val output = mutableListOf<String>()
        val result = try {
            host.run(plan.execArgv, timeoutMs) { stream, text ->
                output += text
                emit(stream, text)
            }
        } catch (t: Throwable) {
            log("启动异常：" + (t.message ?: t.javaClass.simpleName))
            return TempRootState.Failed(
                TempRootFailureReason.ProcessStartFailed,
                t.message ?: t.javaClass.simpleName,
            )
        }
        log("退出码=" + result.exitCode + " 超时=" + result.timedOut)

        // —— 6. 判读（复用链路那一套：shell 通道看 su -c id，root 通道看退出码） ——
        val suAfter = suProbe()
        val granted = TempRootVerdict.isRoot(suAfter)
        val reason = TempRootVerdict.classify(
            channel = channel,
            exitCode = result.exitCode,
            timedOut = result.timedOut,
            startError = result.startError,
            output = output,
            rootGranted = granted,
            inShellDomain = channel.isShell,
        )

        // —— 7. 清理暂存（不在设备上留载荷） ——
        runCatching {
            val cleaned = deleter(stageDir)
            log(if (cleaned) "已清理暂存目录：" + stageDir.name else "暂存目录清理失败（可手动删）")
        }

        return if (reason == null) {
            val line = (suAfter ?: "").trim()
            if (granted) log("su -c id：" + line)
            TempRootState.Succeeded(
                profileId = entry.id,
                rootIdLine = if (granted) line else "root",
                elapsedMs = 0L,
            )
        } else {
            TempRootState.Failed(reason, "exit=" + result.exitCode)
        }
    }
}

/**
 * 通道 → 执行器的工厂（页面按当前模式调一次）。
 *
 * 只有 **root** 与 **Shizuku** 两种身份能跑外部载荷：
 *  - root：`su -c` 一条命令，载荷留在私有目录；
 *  - Shizuku：shell（uid 2000）经 binder 起进程，载荷先 `cat >` 进 `/data/local/tmp`。
 *
 * **无线调试暂不支持载荷执行**：它没有可用的 stdin 管道把 200 KB 的 `.so` 搬进
 * `/data/local/tmp`（应用进程写不进去，shell 又读不到应用私有目录），
 * 所以无线模式只跑链路包。这一点在页面上会写明，不静默降级。
 */
object PayloadChannels {

    /** 是否支持在这个通道上跑载荷。 */
    fun supports(channel: ExecutionChannel): Boolean =
        channel == ExecutionChannel.Root || channel == ExecutionChannel.Shizuku

    /** 构造执行器。 */
    fun executor(
        channel: ExecutionChannel,
        suProbe: () -> String? = { null },
    ): PayloadExecutor = when (channel) {
        ExecutionChannel.Root -> PayloadExecutor(
            host = SuPayloadHost(),
            channel = channel,
            suProbe = suProbe,
        )

        ExecutionChannel.Shizuku -> PayloadExecutor(
            host = ShizukuPayloadHost(),
            channel = channel,
            publisher = ShizukuRemotePublisher(),
            suProbe = suProbe,
        )

        ExecutionChannel.InApp -> PayloadExecutor(
            host = SystemTempRootProcessHost(),
            channel = channel,
            suProbe = suProbe,
        )
    }
}

/**
 * root 通道：把 [PayloadLaunch.execArgv] 拼成 `su -c "<line>"` 再执行。
 *
 * 与 `RootShellHost` 的区别：那个是从 `argv[0]`（入口二进制路径）推工作目录并做清理，
 * 而载荷的 argv 是 `sh -c "<LD_PRELOAD ...>"`，`argv[0]` 是 `sh`，套不进去；
 * 这里只做「加 su 前缀」这一件事。
 */
internal class SuPayloadHost(
    private val inner: TempRootProcessHost = SystemTempRootProcessHost(),
    private val suBinary: String = "su",
) : TempRootProcessHost {

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult {
        if (argv.isEmpty()) return TempRootRunResult(exitCode = 127, startError = "argv 为空")
        val line = argv.joinToString(" ") { TempRootCommand.quote(it) }
        return inner.run(listOf(suBinary, "-c", line), timeoutMs, onLine)
    }
}

/**
 * Shizuku 通道：直接让 Shizuku 起 `sh -c "<line>"`（与 `ShizukuShellHost` 用的是同一个
 * `newShellProcess`，只是不做入口发布那一步 —— 载荷在 [PayloadExecutor] 里已经发布过了）。
 */
internal class ShizukuPayloadHost(
    private val bridge: ShizukuRuntime = ShizukuBridge,
    private val graceMs: Long = 2_000L,
) : TempRootProcessHost {

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult {
        if (argv.isEmpty()) return TempRootRunResult(exitCode = 127, startError = "argv 为空")
        val outcome = ShizukuShellExecutor(bridge, graceMs).execute(
            argv = argv,
            env = emptyMap(),
            workDir = "/",
            stdin = null,
            timeoutMs = timeoutMs,
            onLine = onLine,
        )
        return TempRootRunResult(
            exitCode = outcome.exitCode,
            timedOut = outcome.timedOut,
            startError = outcome.startError,
        )
    }
}

/** 载荷执行计划的展示用摘要（页面「将要执行什么」那一栏）。 */
fun PayloadLaunchPlan.summary(): String = buildString {
    append(destination)
    if (commandLine.isNotBlank()) append("\n").append(commandLine)
}
