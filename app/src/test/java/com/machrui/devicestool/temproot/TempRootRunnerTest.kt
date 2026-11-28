package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

class TempRootRunnerTest {

    private val profile = TempRootProfiles.byId("pyb110-61821")!!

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
        assertEquals("UnknownKernel", result.detail)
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
