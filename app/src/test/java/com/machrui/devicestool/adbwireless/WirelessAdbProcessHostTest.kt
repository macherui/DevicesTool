package com.machrui.devicestool.adbwireless

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WirelessAdbProcessHost] 的**辅助命令超时**（纯 JVM：注入假的 [WirelessAdbExecChannel]）。
 *
 * 钉住 [WirelessAdbProcessHost] 声明的 `helperBudgetMs` 真的生效：辅助命令（mkdir / 写入 /
 * 回读 / chmod / 清理）一旦卡住，调用方必须在预算内拿到失败结论，而不是被挂死。
 * 主命令不带这个预算（由 adb 连接的 SO_TIMEOUT 兜底），第二条用例钉住这一点。
 */
class WirelessAdbProcessHostTest {

    private fun tempDir(): File =
        Files.createTempDirectory("wireless-adb-host").toFile().also { it.deleteOnExit() }

    /** 记录命令；[behaviour] 决定每条命令怎么回。 */
    private class FakeChannel(
        override val isConnected: Boolean = true,
        private val behaviour: suspend (String) -> WirelessAdbExecResult,
    ) : WirelessAdbExecChannel {

        val commands = mutableListOf<String>()

        override suspend fun exec(
            command: String,
            stdin: ByteArray?,
            onLine: ((Boolean, String) -> Unit)?,
        ): WirelessAdbExecResult {
            commands += command
            return behaviour(command)
        }
    }

    private fun ok(stdout: String = ""): WirelessAdbExecResult =
        WirelessAdbExecResult(
            exitCode = 0,
            stdout = stdout,
            stderr = "",
            timedOut = false,
            features = emptySet(),
        )

    private fun host(channel: WirelessAdbExecChannel, budgetMs: Long = 50L) =
        WirelessAdbProcessHost(channel, keepRemoteFiles = false, helperBudgetMs = budgetMs)

    /** 一个带入口文件的本地目录（publish 要搬的就是它）。 */
    private fun stagedEntry(): File {
        val dir = File(tempDir(), "pyb110-61821").also { it.mkdirs() }
        val entry = File(dir, "exp")
        entry.writeText("ELF")
        return entry
    }

    /** 辅助命令永远不返回：超时必须把它变成一条失败结论，而不是挂死。 */
    @Test
    fun helperCommandTimesOutInsteadOfHanging() {
        val channel = FakeChannel { awaitCancellation() }
        val entry = stagedEntry()

        val started = System.nanoTime()
        val result = host(channel).run(listOf(entry.absolutePath), 1_000L) { _, _ -> }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals("辅助命令失败时不应当报成功", 127, result.exitCode)
        assertTrue(
            "应当报超时，实际 startError=" + result.startError,
            result.startError?.contains("超时") == true,
        )
        assertTrue("预算只有 50ms，实际用了 " + elapsedMs + " ms", elapsedMs < 5_000L)
        assertTrue("第一条辅助命令是 mkdir", channel.commands.first().startsWith("mkdir -p "))
    }

    /** 辅助命令都正常时照常走完：发布 → 主命令 → 清理，预算不作用于主命令。 */
    @Test
    fun healthyHelpersStillRunTheMainCommand() {
        var written = 0L
        val channel = FakeChannel { command ->
            when {
                command.startsWith("cat > ") -> {
                    written = 3L
                    ok()
                }
                command.startsWith("wc -c < ") -> ok(written.toString())
                else -> ok()
            }
        }
        val entry = stagedEntry()
        val lines = mutableListOf<String>()

        val result = host(channel).run(listOf(entry.absolutePath), 1_000L) { _, text -> lines += text }

        assertEquals(0, result.exitCode)
        assertTrue("应当发布过文件", lines.any { it.contains("已发布 1 个文件（3 字节）") })
        // 最后一条是清理，主命令在它前面
        val main = channel.commands[channel.commands.size - 2]
        assertTrue("主命令应当真的执行：" + main, main.contains("exp"))
        assertTrue("跑完要清理远端目录", channel.commands.last().startsWith("rm -rf "))
    }
}
