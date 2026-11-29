package com.machrui.devicestool.adbwireless

import android.os.Build
import androidx.annotation.RequiresApi
import com.machrui.devicestool.temproot.TempRootProcessHost
import com.machrui.devicestool.temproot.TempRootRunResult
import com.machrui.devicestool.temproot.TempRootShellLayout
import com.machrui.devicestool.temproot.TempRootStream
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * 无线调试通道的进程执行器（对 TempRootRunner 完全透明）。
 *
 * 与 Shizuku 通道（temproot/ShizukuShellHost）同形，但**不复用它的实现**：
 * 那条通道走 binder + IRemoteProcess，这条通道走 adb 的 shell 流，两边的失败语义、
 * 超时语义、清理时机都不一样，硬套一层适配只会把两边的坑叠在一起。
 *
 * 做的事与 Shizuku 通道一致（原因也一样：shell 读不到应用私有目录）：
 *  1. 把入口所在目录里的文件用 `cat > 远端路径` 经 **stdin** 搬进
 *     `/data/local/tmp/devicestool-temproot/<entryId>/`，再用 `wc -c` 回读校验；
 *  2. 把 argv / env 里的本地路径改写成远端路径（[TempRootShellLayout.plan]）；
 *  3. 在 shell 流里跑一行命令（[WirelessAdbCommandLine.line]），逐行回显；
 *  4. 无论成败都 `rm -rf` 掉远端目录（不在设备上留 exploit）。
 *
 * ## 为什么用 stdin 搬字节而不是 base64 塞命令行
 *
 * 链路二进制近 2 MB，base64 后约 2.9 MB；`ARG_MAX` 只有 2 MB 左右，塞进命令行必然
 * "Argument list too long"。走 stdin 是唯一不依赖 adb push（要额外实现 SYNC 服务）的路子，
 * 也是 Shizuku 通道已经在用的同一招。
 */
@RequiresApi(Build.VERSION_CODES.R)
class WirelessAdbProcessHost(
    private val session: WirelessAdbSession,
    /** 保留远端文件（默认 false：跑完就删）。 */
    private val keepRemoteFiles: Boolean = false,
    /** 单条辅助命令（mkdir / wc / chmod）的超时；主命令由 adb 连接的 SO_TIMEOUT 兜底。 */
    private val helperBudgetMs: Long = 15_000L,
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

        app("通道=无线调试（adb shell · uid 2000 · 免装 Shizuku）")
        if (!session.isConnected) {
            return TempRootRunResult(
                exitCode = 127,
                startError = "无线调试未连接（请先在执行通道卡里配对并连接）",
            )
        }
        if (argv.isEmpty()) {
            return TempRootRunResult(exitCode = 127, startError = "argv 为空")
        }
        val entry = File(argv[0])
        val localDir = entry.parentFile
            ?: return TempRootRunResult(exitCode = 127, startError = "入口没有父目录：" + argv[0])

        val published = publish(localDir, entry.name, ::app)
        if (published != null) {
            return TempRootRunResult(exitCode = 127, startError = published)
        }

        val launch = TempRootShellLayout.plan(
            argv = argv,
            env = env,
            localDir = localDir.absolutePath,
            entryId = localDir.name,
        )
        if (!TempRootShellLayout.isRemote(launch.remoteEntry)) {
            app("入口不在远端目录：" + launch.remoteEntry)
            return TempRootRunResult(exitCode = 127, startError = "入口路径翻译失败：" + launch.remoteEntry)
        }

        val command = WirelessAdbCommandLine.line(
            argv = launch.argv,
            env = launch.env,
            workDir = launch.workDir,
        )
        app("远端执行：" + command)
        app("工作目录：" + launch.workDir + "（adb shell / uid 2000）")

        val result = runCatching {
            runBlocking {
                session.exec(command) { isErr, line ->
                    onLine(if (isErr) TempRootStream.Stderr else TempRootStream.Stdout, line)
                }
            }
        }

        if (!keepRemoteFiles) cleanup(launch.remoteDir, ::app)

        return result.fold(
            onSuccess = { exec ->
                TempRootRunResult(
                    exitCode = exec.exitCode ?: -1,
                    timedOut = false,
                    startError = if (exec.exitCode == null) {
                        "adbd 不支持 shell 协议 v2，拿不到退出码"
                    } else {
                        null
                    },
                )
            },
            onFailure = { t ->
                val error = asWirelessError(t)
                app("执行失败：" + error.error.id + " · " + (error.message ?: ""))
                TempRootRunResult(
                    exitCode = if (error.error == WirelessAdbError.Timeout) 124 else 127,
                    timedOut = error.error == WirelessAdbError.Timeout,
                    startError = error.message,
                )
            },
        )
    }

    /** 把 [localDir] 里的普通文件搬到远端目录；返回 null 表示成功，否则是失败原因。 */
    private fun publish(
        localDir: File,
        entryName: String,
        log: (String) -> Unit,
    ): String? {
        val files = localDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) return "本地没有可发布的文件：" + localDir.absolutePath

        val remoteDir = TempRootShellLayout.remoteDir(localDir.name)
        execHelper("mkdir -p " + WirelessAdbCommandLine.shQuote(remoteDir), log, "建远端目录")?.let { return it }

        var total = 0L
        for (file in files) {
            val bytes = runCatching { file.readBytes() }.getOrElse {
                return "读取本地文件失败：" + file.name
            }
            val remotePath = TempRootShellLayout.remoteFile(localDir.name, file.name)
            val write = runCatching {
                runBlocking { session.exec(WirelessAdbCommandLine.writeFile(remotePath), bytes) }
            }.getOrElse { return "写入远端失败：" + file.name + " · " + (it.message ?: "") }
            if (!write.isSuccess) {
                return "写入远端失败：" + file.name + "（exit=" + write.exitCode + "）"
            }
            val size = runCatching {
                runBlocking { session.exec(WirelessAdbCommandLine.fileSize(remotePath)) }
            }.getOrElse { return "回读远端大小失败：" + file.name + " · " + (it.message ?: "") }
            val actual = size.stdout.trim().toLongOrNull()
            if (actual != bytes.size.toLong()) {
                return "远端文件大小不一致：" + file.name + " 期望=" + bytes.size + " 实际=" + (actual ?: -1)
            }
            total += bytes.size
        }

        val remoteEntry = TempRootShellLayout.remoteFile(localDir.name, entryName)
        execHelper("chmod 755 " + WirelessAdbCommandLine.shQuote(remoteEntry), log, "置可执行位")
            ?.let { return it }

        log("已发布 " + files.size + " 个文件（" + total + " 字节）→ " + remoteDir + "，入口 chmod 755")
        return null
    }

    /** 跑一条辅助命令；失败返回原因（成功返回 null）。 */
    private fun execHelper(command: String, log: (String) -> Unit, what: String): String? {
        val result = runCatching { runBlocking { session.exec(command) } }.getOrElse {
            return what + "失败：" + asWirelessError(it).message
        }
        if (!result.isSuccess) {
            return what + "失败：exit=" + result.exitCode + " " + result.stderr.take(200)
        }
        return null
    }

    private fun cleanup(remoteDir: String, log: (String) -> Unit) {
        val command = "rm -rf " + WirelessAdbCommandLine.shQuote(remoteDir)
        val result = runCatching { runBlocking { session.exec(command) } }
        log(
            if (result.getOrNull()?.isSuccess == true) {
                "已清理远端目录：" + remoteDir
            } else {
                "远端目录清理失败（可手动删除）：" + remoteDir
            },
        )
    }
}
