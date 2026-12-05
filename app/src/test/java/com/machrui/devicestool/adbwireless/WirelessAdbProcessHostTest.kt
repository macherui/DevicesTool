package com.machrui.devicestool.adbwireless

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /**
     * 无线调试通道同样是「先拷贝到 run 目录再执行」：发布到远端的是 run 副本，
     * 跑完远端目录由 host 清、本地 run 副本由 Runner 清，包目录一个字节都不动。
     */
    @Test
    fun importedPackRunsFromARunCopyAndThePackIsNeverTouched() {
        val temproot = tempDir()
        val packRoot = File(temproot, "packs")
        val dir = File(packRoot, "prague").also { it.mkdirs() }
        File(dir, "exploit").writeText("EXPLOIT")
        File(dir, "ksu.ko").writeText("KO")
        File(dir, "ksud").writeText("KSUD")
        val entry = com.machrui.devicestool.temproot.TempRootProfiles
            .byFamily(com.machrui.devicestool.temproot.TempRootFamily.Prague)!!
        val sha = com.machrui.devicestool.temproot.TempRootPack.sha256(File(dir, "exploit"))
        val before = dir.listFiles().orEmpty().sortedBy { it.name }
            .associate { it.name to com.machrui.devicestool.temproot.TempRootPack.sha256(it) }
        val remoteDir = com.machrui.devicestool.temproot.TempRootShellLayout.remoteDir(entry.id)

        var written = 0L
        val channel = FakeChannel { command ->
            when {
                command.startsWith("cat > ") -> {
                    written = File(dir, command.substringAfterLast('/').removeSuffix("'")).length()
                    ok()
                }
                command.startsWith("wc -c < ") -> ok(written.toString())
                else -> ok()
            }
        }
        var probes = 0
        val runner = com.machrui.devicestool.temproot.TempRootRunner(
            assetSource = object : com.machrui.devicestool.temproot.TempRootAssetSource {
                override fun list(dir: String): List<String> = emptyList()
                override fun read(path: String): ByteArray = throw java.io.FileNotFoundException(path)
            },
            host = host(channel, budgetMs = 5_000L),
            stageRoot = temproot,
            factsProvider = {
                com.machrui.devicestool.temproot.DeviceFacts(
                    kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
                    buildId = "BP2A.250705.008",
                    productDevice = "prague",
                    boardPlatform = "sun",
                    pageSize = 4096,
                    abi = "arm64-v8a",
                )
            },
            uidProvider = { 2000 },
            selinuxProvider = { "u:r:shell:s0" },
            suProbe = {
                if (probes++ == 0) {
                    "uid=2000(shell) gid=2000(shell) context=u:r:shell:s0"
                } else {
                    "uid=0(root) gid=0(root) context=u:r:ksu:s0"
                }
            },
            afterChmod = null,
            packRoot = packRoot,
            channel = com.machrui.devicestool.temproot.ExecutionChannel.Shizuku,
        )

        val state = runner.execute(
            entry,
            com.machrui.devicestool.temproot.TempRootChainSource.Imported(
                com.machrui.devicestool.temproot.TempRootPackManifest(
                    family = "prague",
                    label = "JANUS-KSU",
                    sizeBytes = 64L,
                    archiveBytes = 64L,
                    importedAt = 1_700_000_000_000L,
                    sha256 = sha,
                    devices = listOf("prague", "yili"),
                    kernelSuffix = "-abogki536749445-4k",
                    pageSize = 4096,
                    abi = "arm64",
                    entry = "shell",
                ),
            ),
        ) { _, _ -> }

        assertTrue("应当成功，实际=" + state, state is com.machrui.devicestool.temproot.TempRootState.Succeeded)
        assertTrue(channel.commands.any { it.startsWith("mkdir -p " + remoteDir) })
        assertTrue(
            "主命令的入口必须在远端目录里：" + channel.commands,
            channel.commands.any { it.contains(remoteDir + "/exploit") },
        )
        assertEquals("包必须原样保留", before, dir.listFiles().orEmpty().sortedBy { it.name }
            .associate { it.name to com.machrui.devicestool.temproot.TempRootPack.sha256(it) })
        assertFalse("跑完只清理 run 目录", File(temproot, "run/" + entry.id).exists())
    }
}
