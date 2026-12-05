package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

class TempRootRunnerTest {

    /**
     * 注册表里已经没有内置族了（v2.13 起 pyb110 也改成导入包），但这一组用例要验证的正是
     * 「内置导出 → 执行 → 判定」这条路径，所以在这里自己造一个内置 entry（入口名仍是 `exp`）。
     */
    private val profile = TempRootProfiles.byId("pyb110-61821")!!.copy(
        exploit = "exp",
        packaging = TempRootPackaging.Builtin,
    )

    private val facts = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private val shellId = "uid=2000(shell) gid=2000(shell) context=u:r:shell:s0"
    private val rootId = "uid=0(root) gid=0(root) groups=0(root) context=u:r:ksu:s0"

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-runner").toFile().also { it.deleteOnExit() }

    private class MapSource(private val files: Map<String, ByteArray>) : TempRootAssetSource {
        override fun list(dir: String): List<String> =
            files.keys.filter { it.startsWith(dir + "/") }.map { it.substring(dir.length + 1) }

        override fun read(path: String): ByteArray =
            files[path] ?: throw FileNotFoundException(path)
    }

    private class FakeHost(
        private val result: TempRootRunResult,
        private val output: List<Pair<TempRootStream, String>> = emptyList(),
    ) : TempRootProcessHost {
        var captured: List<String>? = null
        var capturedTimeout: Long = 0L

        override fun run(
            argv: List<String>,
            timeoutMs: Long,
            onLine: (TempRootStream, String) -> Unit,
        ): TempRootRunResult {
            captured = argv
            capturedTimeout = timeoutMs
            output.forEach { onLine(it.first, it.second) }
            return result
        }
    }

    private val okAssets = MapSource(
        mapOf(
            "temproot/pyb110-61821/exp" to "ELF".toByteArray(),
            "temproot/pyb110-61821/profile.json" to "JSON".toByteArray(),
        ),
    )

    private fun runner(
        host: TempRootProcessHost,
        source: TempRootAssetSource = okAssets,
        factsOverride: DeviceFacts = facts,
        selinux: String = "u:r:shell:s0",
        su: () -> String? = { null },
    ) = TempRootRunner(
        assetSource = source,
        host = host,
        stageRoot = tempDir(),
        factsProvider = { factsOverride },
        uidProvider = { 2000 },
        selinuxProvider = { selinux },
        suProbe = su,
        afterChmod = null,
    )

    @Test
    fun commandCarriesProfileAndWorkdir() {
        val dir = tempDir()
        val staged = TempRootStaged(
            dir = dir,
            entry = File(dir, "exp"),
            files = listOf(File(dir, "exp"), File(dir, "profile.json")),
            totalBytes = 3L,
        )
        val command = TempRootCommandBuilder.build(profile, staged, dir)
        assertEquals(File(dir, "exp").absolutePath, command.argv.first())
        assertTrue(command.argv.contains("--mode=real_cred"))
        assertTrue(command.argv.contains("--profile=" + File(dir, "profile.json").absolutePath))
        assertTrue(command.argv.contains("--workdir=" + dir.absolutePath))
        assertEquals("pyb110-61821", command.profileId)
    }

    @Test
    fun shellLineQuotesPathsWithSpaces() {
        val command = TempRootCommand(
            argv = listOf("/data/user/0/a b/exp", "--mode=real_cred"),
            profileId = "pyb110-61821",
        )
        assertEquals("'/data/user/0/a b/exp' --mode=real_cred", command.shellLine())
        assertEquals(
            listOf("su", "-c", "'/data/user/0/a b/exp' --mode=real_cred"),
            TempRootCommandBuilder.asSu(command),
        )
        assertEquals("'it'\\''s'", TempRootCommand.quote("it's"))
        assertEquals("plain", TempRootCommand.quote("plain"))
        assertEquals("''", TempRootCommand.quote(""))
    }

    @Test
    fun rootDetection() {
        assertTrue(TempRootVerdict.isRoot(rootId))
        assertTrue(TempRootVerdict.isRoot("uid=0(root)"))
        assertEquals(false, TempRootVerdict.isRoot(shellId))
        assertEquals(false, TempRootVerdict.isRoot("uid=10000(u0_a123)"))
        assertEquals(false, TempRootVerdict.isRoot(null))
        assertEquals("u:r:ksu:s0", TempRootVerdict.selinuxContext(rootId))
        assertNull(TempRootVerdict.selinuxContext("no context here"))
        assertTrue(TempRootVerdict.inShellDomain("u:r:shell:s0"))
        assertTrue(TempRootVerdict.inShellDomain("u:r:shell:s0 tcontext=x"))
        assertEquals(false, TempRootVerdict.inShellDomain("u:r:untrusted_app:s0"))
        assertEquals(false, TempRootVerdict.inShellDomain(""))
    }

    @Test
    fun classifyCoversEveryBranch() {
        assertNull(TempRootVerdict.classify(0, false, null, listOf("KSU_DONE rc=0"), true, false))
        assertEquals(
            TempRootFailureReason.ProcessStartFailed,
            TempRootVerdict.classify(0, false, "Permission denied", emptyList(), false, true),
        )
        assertEquals(
            TempRootFailureReason.Timeout,
            TempRootVerdict.classify(124, true, null, emptyList(), false, true),
        )
        assertEquals(
            TempRootFailureReason.PrecheckRefused,
            TempRootVerdict.classify(
                2, false, null,
                listOf("[precheck] refusing to run; verify the kernel first"), false, true,
            ),
        )
        assertEquals(
            TempRootFailureReason.NonZeroExit,
            TempRootVerdict.classify(1, false, null, listOf("boom"), false, true),
        )
        assertEquals(
            TempRootFailureReason.ShellDomainRequired,
            TempRootVerdict.classify(
                1, false, null,
                listOf("avc: denied { open } for /dev/uhid"), false, false,
            ),
        )
        assertEquals(
            TempRootFailureReason.RootNotGranted,
            TempRootVerdict.classify(0, false, null, listOf("nothing"), false, true),
        )
        assertEquals(
            TempRootFailureReason.ShellDomainRequired,
            TempRootVerdict.classify(
                0, false, null, listOf("open /dev/uhid: Permission denied"), false, false,
            ),
        )
    }

    @Test
    fun successNeedsRootProbeNotExitCode() {
        val host = FakeHost(TempRootRunResult(exitCode = 0), listOf(TempRootStream.Stdout to "KSU_DONE rc=0"))
        var calls = 0
        val result = runner(host, su = { if (calls++ == 0) shellId else rootId })
            .execute(profile) { _, _ -> }
        assertTrue("应当成功，实际 " + result, result is TempRootState.Succeeded)
        assertEquals(rootId, (result as TempRootState.Succeeded).rootIdLine)
        assertEquals(180_000L, host.capturedTimeout)
    }

    @Test
    fun exitZeroWithoutRootIsFailure() {
        val host = FakeHost(TempRootRunResult(exitCode = 0), listOf(TempRootStream.Stdout to "nothing"))
        val result = runner(host, su = { shellId }).execute(profile) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.RootNotGranted, (result as TempRootState.Failed).reason)
    }

    @Test
    fun alreadyRootedSkipsTheRun() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val result = runner(host, su = { rootId }).execute(profile) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.AlreadyRooted, (result as TempRootState.Failed).reason)
        assertNull("已有 root 时绝不能真的执行", host.captured)
    }

    @Test
    fun unsupportedDeviceIsBlockedBeforeRunning() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val result = runner(host, factsOverride = facts.copy(kernelRelease = "9.9.9-unknown"))
            .execute(profile) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.UnsupportedProfile, (result as TempRootState.Failed).reason)
        assertEquals("KernelMismatch", result.detail)
        assertNull(host.captured)
    }

    @Test
    fun missingAssetsFailWithoutRunning() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val result = runner(host, source = MapSource(emptyMap())).execute(profile) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        val failed = result as TempRootState.Failed
        assertEquals(TempRootFailureReason.MissingAsset, failed.reason)
        assertTrue(failed.detail.contains("exp"))
        assertNull(host.captured)
    }

    @Test
    fun precheckRefusalIsClassified() {
        val host = FakeHost(
            TempRootRunResult(exitCode = 2),
            listOf(TempRootStream.Stdout to "[precheck] refusing to run; verify the kernel first"),
        )
        val result = runner(host).execute(profile) { _, _ -> }
        assertEquals(
            TempRootFailureReason.PrecheckRefused,
            (result as TempRootState.Failed).reason,
        )
    }

    @Test
    fun nonShellDomainDenialIsReportedAsShellDomainRequired() {
        val host = FakeHost(
            TempRootRunResult(exitCode = 1),
            listOf(TempRootStream.Stderr to "avc: denied { open } for /dev/uhid"),
        )
        val result = runner(host, selinux = "u:r:untrusted_app:s0").execute(profile) { _, _ -> }
        val failed = result as TempRootState.Failed
        assertEquals(TempRootFailureReason.ShellDomainRequired, failed.reason)
        assertTrue(failed.detail.contains("untrusted_app"))
    }

    @Test
    fun timeoutIsClassified() {
        val host = FakeHost(TempRootRunResult(exitCode = 124, timedOut = true))
        val result = runner(host).execute(profile) { _, _ -> }
        assertEquals(TempRootFailureReason.Timeout, (result as TempRootState.Failed).reason)
    }

    @Test
    fun startErrorIsClassified() {
        val host = FakeHost(TempRootRunResult(exitCode = 127, startError = "Permission denied"))
        val result = runner(host).execute(profile) { _, _ -> }
        assertEquals(
            TempRootFailureReason.ProcessStartFailed,
            (result as TempRootState.Failed).reason,
        )
    }

    // ---------------------------------------------------------------- 链路包（外部来源）

    private val pragueFacts = DeviceFacts(
        kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        buildId = "BP2A.250705.008",
        productDevice = "prague",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private fun pragueManifest(sha256: String) = TempRootPackManifest(
        family = "prague",
        label = "JANUS-KSU · KernelSU",
        sizeBytes = 64L,
        archiveBytes = 64L,
        importedAt = 1_700_000_000_000L,
        sha256 = sha256,
        devices = listOf("prague", "yili"),
        kernelSuffix = "-abogki536749445-4k",
        pageSize = 4096,
        abi = "arm64",
        entry = "shell",
    )

    /** 造一个已导入的 prague 包目录。 */
    private fun stagedPackRoot(content: String = "PAYLOAD"): File {
        val packRoot = File(tempDir(), "packs")
        val dir = File(packRoot, "prague")
        dir.mkdirs()
        File(dir, "exploit").writeText(content)
        File(dir, "ksu.ko").writeText("KO")
        File(dir, "ksud").writeText("KSUD")
        return packRoot
    }

    /** 记录 env 的假执行器（4 参重载）。 */
    private class EnvHost(private val result: TempRootRunResult) : TempRootProcessHost {
        var capturedArgv: List<String>? = null
        var capturedEnv: Map<String, String> = emptyMap()

        override fun run(
            argv: List<String>,
            timeoutMs: Long,
            onLine: (TempRootStream, String) -> Unit,
        ): TempRootRunResult {
            capturedArgv = argv
            return result
        }

        override fun run(
            argv: List<String>,
            timeoutMs: Long,
            env: Map<String, String>,
            onLine: (TempRootStream, String) -> Unit,
        ): TempRootRunResult {
            capturedArgv = argv
            capturedEnv = env
            return result
        }
    }

    private fun packRunner(
        host: TempRootProcessHost,
        packRoot: File,
        factsOverride: DeviceFacts = pragueFacts,
        su: () -> String? = { null },
        packRunRoot: File = File(packRoot.parentFile, TempRootPackRun.RUN_DIR),
    ) = TempRootRunner(
        assetSource = okAssets,
        host = host,
        stageRoot = tempDir(),
        factsProvider = { factsOverride },
        uidProvider = { 2000 },
        selinuxProvider = { "u:r:shell:s0" },
        suProbe = su,
        afterChmod = null,
        packRoot = packRoot,
        packRunRoot = packRunRoot,
    )

    /** 包目录里每个文件的 sha256（钉住「跑完包一个字节都不变」）。 */
    private fun packDigests(packRoot: File): Map<String, String> =
        File(packRoot, "prague").listFiles().orEmpty().sortedBy { it.name }
            .associate { it.name to TempRootPack.sha256(it) }

    /** 起进程就抛异常的假执行器（模拟 spawn 失败）。 */
    private class ThrowingHost : TempRootProcessHost {
        override fun run(
            argv: List<String>,
            timeoutMs: Long,
            onLine: (TempRootStream, String) -> Unit,
        ): TempRootRunResult = throw IllegalStateException("spawn failed")
    }

    @Test
    fun missingPackFailsBeforeRunning() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val result = packRunner(host, File(tempDir(), "packs"))
            .execute(entry, TempRootChainSource.Imported(pragueManifest("a".repeat(64)))) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.PackMissing, (result as TempRootState.Failed).reason)
        assertNull("包不完整时绝不能执行", host.captured)
    }

    @Test
    fun changedPackFailsBeforeRunning() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val packRoot = stagedPackRoot()
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val result = packRunner(host, packRoot)
            .execute(entry, TempRootChainSource.Imported(pragueManifest("b".repeat(64)))) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.PackChanged, (result as TempRootState.Failed).reason)
        assertNull(host.captured)
    }

    @Test
    fun importedPackRunsExploitWithKsuEnv() {
        val packRoot = stagedPackRoot()
        val exploit = File(File(packRoot, "prague"), "exploit")
        val sha = TempRootPack.sha256(exploit)
        val host = EnvHost(TempRootRunResult(exitCode = 0))
        var calls = 0
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val before = packDigests(packRoot)
        val result = packRunner(host, packRoot, su = { if (calls++ == 0) shellId else rootId })
            .execute(entry, TempRootChainSource.Imported(pragueManifest(sha))) { _, _ -> }
        assertTrue("应当成功，实际 " + result, result is TempRootState.Succeeded)
        // 入口 / 模块 / ksud / 工作目录全部指向**运行副本**，不是包目录
        val runDir = File(packRoot.parentFile, "run/" + entry.id)
        assertEquals(File(runDir, "exploit").absolutePath, host.capturedArgv?.first())
        assertEquals(File(runDir, "ksu.ko").absolutePath, host.capturedEnv["KSU_MODULE"])
        assertEquals(File(runDir, "ksud").absolutePath, host.capturedEnv["KSUD_SRC"])
        assertEquals(entry.family.label, host.capturedEnv["KSU_LABEL"])
        assertEquals(runDir.absolutePath, host.capturedEnv["KSU_WORKDIR"])
        // 包原样保留（sha256 不变），跑完只清理运行副本
        assertEquals(before, packDigests(packRoot))
        assertFalse("跑完只清理运行副本", runDir.exists())
    }

    @Test
    fun importedPackSurvivesAFailedRun() {
        val packRoot = stagedPackRoot()
        val exploit = File(File(packRoot, "prague"), "exploit")
        val sha = TempRootPack.sha256(exploit)
        val host = EnvHost(TempRootRunResult(exitCode = 1))
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val before = packDigests(packRoot)
        val result = packRunner(host, packRoot, su = { shellId })
            .execute(entry, TempRootChainSource.Imported(pragueManifest(sha))) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.NonZeroExit, (result as TempRootState.Failed).reason)
        assertEquals("失败也不能动包", before, packDigests(packRoot))
        assertFalse(File(packRoot.parentFile, "run/" + entry.id).exists())
    }

    @Test
    fun importedPackSurvivesWhenTheHostThrows() {
        val packRoot = stagedPackRoot()
        val exploit = File(File(packRoot, "prague"), "exploit")
        val sha = TempRootPack.sha256(exploit)
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val before = packDigests(packRoot)
        val result = packRunner(ThrowingHost(), packRoot, su = { shellId })
            .execute(entry, TempRootChainSource.Imported(pragueManifest(sha))) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.ProcessStartFailed, (result as TempRootState.Failed).reason)
        assertEquals("起进程失败也不能动包", before, packDigests(packRoot))
        assertFalse(File(packRoot.parentFile, "run/" + entry.id).exists())
    }

    @Test
    fun packIsLeftUntouchedWhenTheRunCopyCannotBeCreated() {
        // 运行副本根目录被一个同名文件占住 → 复制失败：绝不能去执行，也绝不能动包
        val packRoot = stagedPackRoot()
        val exploit = File(File(packRoot, "prague"), "exploit")
        val sha = TempRootPack.sha256(exploit)
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val before = packDigests(packRoot)
        val host = EnvHost(TempRootRunResult(exitCode = 0))
        val blocked = File(packRoot.parentFile, "run").also { it.writeText("not a directory") }
        val result = packRunner(host, packRoot, su = { shellId }, packRunRoot = blocked)
            .execute(entry, TempRootChainSource.Imported(pragueManifest(sha))) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.StageFailed, (result as TempRootState.Failed).reason)
        assertNull("复制失败时绝不能执行", host.capturedArgv)
        assertEquals(before, packDigests(packRoot))
        assertTrue(blocked.isFile)
    }

    @Test
    fun builtinSourceOnExternalFamilyIsRejected() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val result = packRunner(host, stagedPackRoot())
            .execute(entry, TempRootChainSource.Builtin) { _, _ -> }
        assertTrue(result is TempRootState.Failed)
        assertEquals(TempRootFailureReason.PackMissing, (result as TempRootState.Failed).reason)
        assertNull(host.captured)
    }

    @Test
    fun outputIsEmittedPerLineWithStreamPrefix() {
        val host = FakeHost(
            TempRootRunResult(exitCode = 1),
            listOf(
                TempRootStream.Stdout to "[+] stage 1",
                TempRootStream.Stderr to "warn: something",
            ),
        )
        val lines = mutableListOf<String>()
        runner(host).execute(profile) { stream, text ->
            lines += TempRootLog.line(stream, text)
        }
        assertTrue(lines.contains("[stdout] [+] stage 1"))
        assertTrue(lines.contains("[stderr] warn: something"))
        assertTrue(lines.any { it.startsWith("[app] 执行：") })
        assertTrue(lines.any { it.startsWith("[app] 已导出 2 个文件") })
    }
}
