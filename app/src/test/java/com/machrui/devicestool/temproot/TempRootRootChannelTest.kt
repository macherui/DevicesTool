package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/**
 * v2.7「Root 执行通道」的纯 JVM 测试。
 *
 * 覆盖四块：
 *  1. **通道优先级矩阵**（root 可用 / root 不可用 + Shizuku 已授权 / 两者都无 + 勾选兜底 / profile 不匹配）；
 *  2. **root 通道的命令构造**（su -c "<env 前缀 + 入口 + 参数>"，POSIX 转义）；
 *  3. **导出路径与清理**（filesDir/temproot/run/<id>/，跑完删掉）；
 *  4. **执行器整条链路**（RootShellHost 用 fake host 驱动）+ **判定规则**（root 通道的成功依据是链路
 *     退出码，而不是「设备本来就有 root」）。
 *
 * 需要真机才能验证的部分（真正的 su、SELinux 域、链路二进制）不在这里。
 */
class TempRootRootChannelTest {

    /**
     * 注册表里已经没有内置族了（v2.13 起 pyb110 也改成导入包），但这一组用例要验证的正是
     * 「内置导出 + root 通道执行」这条路径，所以在这里自己造一个内置 entry（入口名仍是 `exp`）。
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

    private val rootId = "uid=0(root) gid=0(root) groups=0(root) context=u:r:ksu:s0"
    private val shellId = "uid=2000(shell) gid=2000(shell) context=u:r:shell:s0"

    private val allShizukuStates = listOf(
        ShizukuStatus.NotInstalled,
        ShizukuStatus.NotRunning,
        ShizukuStatus.PermissionDenied,
        ShizukuStatus.Authorized,
    )

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-root").toFile().also { it.deleteOnExit() }

    // ———— 1. 通道优先级矩阵 ————

    @Test
    fun rootWinsOverShizukuAndOverTheFallbackCheckbox() {
        // root 是 shell 的严格超集：只要 su 可用，无论 Shizuku 什么状态、勾没勾兜底，都走 Root
        for (status in allShizukuStates) {
            for (fallback in listOf(true, false)) {
                val decision = TempRootChannelPolicy.decide(
                    profileSupported = true,
                    shizuku = status,
                    allowInAppFallback = fallback,
                    rootAvailable = true,
                )
                assertEquals(
                    "status=" + status + " fallback=" + fallback,
                    TempRootChannelDecision.Allowed(ExecutionChannel.Root),
                    decision,
                )
                assertEquals(ExecutionChannel.Root, decision.channelOrNull)
                assertFalse(decision.channelOrNull!!.needsShizuku)
            }
        }
    }

    @Test
    fun withoutRootAuthorizedShizukuIsStillUsed() {
        for (fallback in listOf(true, false)) {
            val decision = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = ShizukuStatus.Authorized,
                allowInAppFallback = fallback,
                rootAvailable = false,
            )
            assertEquals(TempRootChannelDecision.Allowed(ExecutionChannel.Shizuku), decision)
        }
    }

    @Test
    fun neitherRootNorShizukuIsRejectedUnlessFallbackTicked() {
        for (status in listOf(ShizukuStatus.NotInstalled, ShizukuStatus.NotRunning, ShizukuStatus.PermissionDenied)) {
            val rejected = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = status,
                allowInAppFallback = false,
                rootAvailable = false,
            )
            assertTrue(rejected is TempRootChannelDecision.Rejected)
            assertEquals(
                TempRootFailureReason.ShizukuUnavailable,
                (rejected as TempRootChannelDecision.Rejected).reason,
            )
            // 详情仍要能区分「没装 / 没运行 / 没授权」
            assertEquals(status.logText, rejected.detail)

            val fallback = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = status,
                allowInAppFallback = true,
                rootAvailable = false,
            )
            assertEquals(TempRootChannelDecision.Allowed(ExecutionChannel.InApp), fallback)
        }
    }

    @Test
    fun profileMismatchIsRejectedEvenWhenRootExists() {
        val decision = TempRootChannelPolicy.decide(
            profileSupported = false,
            shizuku = ShizukuStatus.NotInstalled,
            allowInAppFallback = true,
            rootAvailable = true,
        )
        assertEquals(
            TempRootChannelDecision.Rejected(TempRootFailureReason.UnsupportedProfile, "profile 不匹配"),
            decision,
        )
    }

    @Test
    fun defaultArgumentKeepsTheV26Matrix() {
        // 不传 rootAvailable 时行为必须与 2.6 完全一致（老调用点 / 老测试不受影响）
        assertEquals(
            TempRootChannelDecision.Allowed(ExecutionChannel.Shizuku),
            TempRootChannelPolicy.decide(true, ShizukuStatus.Authorized, false),
        )
        assertEquals(
            TempRootChannelDecision.Allowed(ExecutionChannel.InApp),
            TempRootChannelPolicy.decide(true, ShizukuStatus.NotInstalled, true),
        )
    }

    @Test
    fun channelMetadata() {
        assertEquals("Root", ExecutionChannel.Root.logTag)
        assertTrue(ExecutionChannel.Root.isRoot)
        assertTrue(ExecutionChannel.Root.isShell)
        assertFalse(ExecutionChannel.Root.needsShizuku)
        assertTrue(ExecutionChannel.Shizuku.needsShizuku)
        assertFalse(ExecutionChannel.Shizuku.isRoot)
        assertFalse(ExecutionChannel.InApp.isShell)
    }

    // ———— 2. 命令构造 ————

    @Test
    fun rootCommandIsSuDashCWithOneQuotedLine() {
        val entry = "/data/user/0/com.machrui.devicestool/files/temproot/run/pyb110-61821/exp"
        val command = TempRootCommand(
            argv = listOf(entry, "--mode=real_cred", "--workdir=/data/user/0/a b"),
            profileId = "pyb110-61821",
        )
        assertEquals(
            listOf("su", "-c", entry + " --mode=real_cred '--workdir=/data/user/0/a b'"),
            RootShellCommand.build(command),
        )
        // su 的位置可覆盖（KernelSU 的 su 不一定在 PATH 里）
        assertEquals("ksu-su", RootShellCommand.build(command, "ksu-su").first())
    }

    @Test
    fun environmentVariablesArePrefixedIntoTheSameLine() {
        // KSU_MODULE / KSUD_SRC 只能靠 sh 的行内赋值传：su -c 只收一行字符串
        val command = TempRootCommand(
            argv = listOf("/data/user/0/x/packs/prague/exploit", "--go"),
            profileId = "prague-618",
            env = linkedMapOf(
                "KSU_MODULE" to "/data/user/0/x/packs/prague/ksu.ko",
                "KSU_LABEL" to "内核 su",
            ),
        )
        assertEquals(
            "KSU_MODULE=/data/user/0/x/packs/prague/ksu.ko KSU_LABEL='内核 su' " +
                "/data/user/0/x/packs/prague/exploit --go",
            RootShellCommand.line(command),
        )
        val argv = RootShellCommand.build(command)
        assertEquals("su", argv[0])
        assertEquals("-c", argv[1])
        assertTrue(argv[2].startsWith("KSU_MODULE="))
    }

    @Test
    fun cleanupCommandRemovesThePrivateDirectory() {
        assertEquals(
            listOf("su", "-c", "rm -rf '/data/user/0/x/files/temproot/run/p y'"),
            RootShellCommand.removeArgv("/data/user/0/x/files/temproot/run/p y"),
        )
    }

    // ———— 3. 导出路径与清理 ————

    @Test
    fun runDirectoryLivesUnderTemprootRun() {
        val stageRoot = File("/tmp/temproot")
        assertEquals(
            File(File(stageRoot, "run"), "pyb110-61821").absolutePath,
            TempRootRootLayout.runDir(stageRoot, "pyb110-61821").absolutePath,
        )
        assertEquals(File(stageRoot, "run").absolutePath, TempRootRootLayout.runRoot(stageRoot).absolutePath)
        // 段名过安全化：.. 不会穿出去
        assertEquals(
            File(File(stageRoot, "run"), "file").absolutePath,
            TempRootRootLayout.runDir(stageRoot, "..").absolutePath,
        )
    }

    @Test
    fun cleanupDeletesEveryFileAndReportsTheSize() {
        val dir = File(tempDir(), "run/pyb110-61821")
        assertTrue(dir.mkdirs())
        File(dir, "exp").writeBytes(ByteArray(8))
        File(dir, "profile.json").writeBytes(ByteArray(4))

        val cleanup = TempRootRootLayout.cleanup(dir)
        assertTrue(cleanup.ok)
        assertEquals(2, cleanup.files)
        assertEquals(12L, cleanup.bytes)
        assertFalse("跑完必须删掉，不在设备上留 exploit", dir.exists())
    }

    @Test
    fun cleanupIsIdempotentAndReportsFailure() {
        val missing = File(tempDir(), "run/none")
        val first = TempRootRootLayout.cleanup(missing)
        assertTrue(first.ok)
        assertEquals(0, first.files)

        val dir = File(tempDir(), "run/x").also { it.mkdirs() }
        File(dir, "exp").writeBytes(ByteArray(3))
        val refused = TempRootRootLayout.cleanup(dir) { false }
        assertEquals(1, refused.files)
        assertFalse("删除被拒要如实上报", refused.ok)
        assertTrue(dir.exists())
    }

    // ———— 4. 执行器（RootShellHost）————

    private class FakeHost(private val result: TempRootRunResult) : TempRootProcessHost {
        var capturedArgv: List<String>? = null
        var capturedEnv: Map<String, String>? = null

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
            capturedArgv = argv
            capturedEnv = env
            return result
        }
    }

    @Test
    fun rootHostWrapsInSuAndWipesTheRunDirectory() {
        val runDir = File(tempDir(), "run/pyb110-61821").also { it.mkdirs() }
        val entry = File(runDir, "exp").also { it.writeBytes(ByteArray(5)) }
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val logs = mutableListOf<String>()

        val result = RootShellHost(host = host).run(
            argv = listOf(entry.absolutePath, "--mode=real_cred"),
            timeoutMs = 1_000L,
            env = mapOf("KSU_LABEL" to "pyb110"),
        ) { _, text -> logs += text }

        assertEquals(0, result.exitCode)
        val argv = host.capturedArgv!!
        assertEquals("su", argv[0])
        assertEquals("-c", argv[1])
        assertTrue(argv[2].startsWith("KSU_LABEL=pyb110 "))
        assertTrue(argv[2].contains(entry.absolutePath))
        // 环境变量已经拼进命令行，不再单独传给子环境
        assertTrue(host.capturedEnv!!.isEmpty())
        assertTrue(logs.any { it.contains("通道=Root") })
        assertTrue(logs.any { it.contains("无需 Shizuku") })
        assertTrue(logs.any { it.startsWith("已清理运行目录") })
        assertFalse("root 通道也必须跑完就删", runDir.exists())
    }

    @Test
    fun rootHostCanKeepFilesForDebugging() {
        val runDir = File(tempDir(), "run/keep").also { it.mkdirs() }
        val entry = File(runDir, "exp").also { it.writeBytes(ByteArray(2)) }
        RootShellHost(host = FakeHost(TempRootRunResult(exitCode = 0)), keepRunFiles = true)
            .run(listOf(entry.absolutePath), 1_000L) { _, _ -> }
        assertTrue(runDir.exists())
    }

    @Test
    fun rootHostRejectsEmptyArgv() {
        val result = RootShellHost(host = FakeHost(TempRootRunResult(exitCode = 0))).run(emptyList(), 1_000L) { _, _ -> }
        assertEquals(127, result.exitCode)
        assertNotNull(result.startError)
    }

    // ———— 5. 判定规则 ————

    @Test
    fun rootChannelSucceedsOnChainExitZero() {
        // root 通道的 root 在执行前就已经确认：成功依据只能是链路自己的退出码
        assertNull(
            TempRootVerdict.classify(
                channel = ExecutionChannel.Root,
                exitCode = 0,
                timedOut = false,
                startError = null,
                output = listOf("done"),
                rootGranted = true,
                inShellDomain = false,
            ),
        )
    }

    @Test
    fun rootChannelFailsOnChainErrors() {
        fun classify(exit: Int, output: List<String> = emptyList(), timedOut: Boolean = false, start: String? = null) =
            TempRootVerdict.classify(
                channel = ExecutionChannel.Root,
                exitCode = exit,
                timedOut = timedOut,
                startError = start,
                output = output,
                rootGranted = true,
                inShellDomain = false,
            )

        assertEquals(TempRootFailureReason.ProcessStartFailed, classify(127, start = "no such file"))
        assertEquals(TempRootFailureReason.Timeout, classify(124, timedOut = true))
        assertEquals(TempRootFailureReason.NonZeroExit, classify(1))
        assertEquals(
            TempRootFailureReason.PrecheckRefused,
            classify(0, listOf("refusing to run: tracefs is not usable")),
        )
        assertEquals(TempRootFailureReason.UnsupportedProfile, classify(32))
        assertEquals(TempRootFailureReason.UnsupportedProfile, classify(33))
    }

    @Test
    fun otherChannelsKeepTheOldVerdict() {
        // 非 root 通道：没有 uid=0 就不算成功（原来的规则不能被 root 通道改掉）
        assertEquals(
            TempRootFailureReason.RootNotGranted,
            TempRootVerdict.classify(
                channel = ExecutionChannel.InApp,
                exitCode = 0,
                timedOut = false,
                startError = null,
                output = emptyList(),
                rootGranted = false,
                inShellDomain = false,
            ),
        )
        assertNull(
            TempRootVerdict.classify(
                channel = ExecutionChannel.Shizuku,
                exitCode = 0,
                timedOut = false,
                startError = null,
                output = emptyList(),
                rootGranted = true,
                inShellDomain = true,
            ),
        )
    }

    // ———— 6. Runner 端到端（fake host，不碰真 su）————

    private class MapSource(private val files: Map<String, ByteArray>) : TempRootAssetSource {
        override fun list(dir: String): List<String> =
            files.keys.filter { it.startsWith(dir + "/") }.map { it.substring(dir.length + 1) }

        override fun read(path: String): ByteArray = files[path] ?: throw FileNotFoundException(path)
    }

    private val okAssets = MapSource(
        mapOf(
            "temproot/pyb110-61821/exp" to "ELF".toByteArray(),
            "temproot/pyb110-61821/profile.json" to "JSON".toByteArray(),
        ),
    )

    private fun runner(
        host: TempRootProcessHost,
        stageRoot: File = tempDir(),
        su: () -> String? = { rootId },
        channel: ExecutionChannel = ExecutionChannel.Root,
    ) = TempRootRunner(
        assetSource = okAssets,
        host = host,
        stageRoot = stageRoot,
        factsProvider = { facts },
        uidProvider = { 2000 },
        selinuxProvider = { "u:r:shell:s0" },
        suProbe = su,
        afterChmod = null,
        channel = channel,
    )

    @Test
    fun rootChannelRunnerIsNotBlockedByAlreadyRooted() {
        val host = FakeHost(TempRootRunResult(exitCode = 0))
        val logs = mutableListOf<String>()
        val state = runner(RootShellHost(host = host)).execute(profile) { _, text -> logs += text }

        assertTrue("root 通道应当执行并成功，实际=" + state, state is TempRootState.Succeeded)
        assertEquals(rootId, (state as TempRootState.Succeeded).rootIdLine)
        assertFalse(logs.any { it.contains("跳过执行") })
        assertTrue(logs.any { it.contains("无需 Shizuku") })
        assertTrue(host.capturedArgv!![2].contains("--mode=real_cred"))
    }

    @Test
    fun rootChannelRunnerFailsFastWhenRootIsGone() {
        val state = runner(
            RootShellHost(host = FakeHost(TempRootRunResult(exitCode = 0))),
            su = { shellId },
        ).execute(profile) { _, _ -> }

        assertTrue(state is TempRootState.Failed)
        assertEquals(TempRootFailureReason.RootUnavailable, (state as TempRootState.Failed).reason)
    }

    @Test
    fun nonRootChannelStillSkipsWhenDeviceIsRooted() {
        // 老行为保留：Shizuku / 应用内通道遇到「设备已经有 root」直接跳过（并建议改用 root 通道）
        val state = runner(
            host = FakeHost(TempRootRunResult(exitCode = 0)),
            channel = ExecutionChannel.InApp,
        ).execute(profile) { _, _ -> }

        assertTrue(state is TempRootState.Failed)
        assertEquals(TempRootFailureReason.AlreadyRooted, (state as TempRootState.Failed).reason)
    }

    @Test
    fun rootChannelStagesBinariesUnderTemprootRun() {
        val temproot = tempDir()
        val stageRoot = TempRootChannelFactory.stageRootFor(temproot, ExecutionChannel.Root)
        // root 通道的导出根是 filesDir/temproot/run，其它通道仍是 filesDir/temproot 本身
        assertEquals(File(temproot, TempRootRootLayout.RUN_DIR).absolutePath, stageRoot.absolutePath)
        assertEquals(
            temproot.absolutePath,
            TempRootChannelFactory.stageRootFor(temproot, ExecutionChannel.Shizuku).absolutePath,
        )
        assertEquals(
            File(temproot, "packs").absolutePath,
            TempRootChannelFactory.packRootFor(temproot).absolutePath,
        )

        val host = FakeHost(TempRootRunResult(exitCode = 0))
        // keepRunFiles = true：本用例要看的是「导出到哪个目录」，不是清理
        runner(RootShellHost(host = host, keepRunFiles = true), stageRoot = stageRoot)
            .execute(profile) { _, _ -> }

        val runDir = File(stageRoot, profile.id)
        assertTrue("导出目录应存在：" + runDir.absolutePath, runDir.isDirectory)
        assertTrue(File(runDir, "exp").isFile)
        // 用 contains 而不是 startsWith：Windows 上临时目录路径含 `\`，会被 quote() 包上单引号
        assertTrue(host.capturedArgv!![2].contains(File(runDir, "exp").absolutePath))
    }

    // ———— 7. 导入包：先拷贝到 run 目录再执行，跑完只清 run 目录（包一个字节都不动）————

    private class ThrowingHost : TempRootProcessHost {
        override fun run(
            argv: List<String>,
            timeoutMs: Long,
            onLine: (TempRootStream, String) -> Unit,
        ): TempRootRunResult = throw IllegalStateException("spawn failed")
    }

    /** 三族各一条：机型族、内核事实、清单里的内核后缀。 */
    private class FamilyCase(val family: TempRootFamily, val facts: DeviceFacts, val kernelSuffix: String)

    private fun factsFor(kernelRelease: String, device: String) = DeviceFacts(
        kernelRelease = kernelRelease,
        buildId = "BP2A.250705.008",
        productDevice = device,
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private val familyCases = listOf(
        FamilyCase(
            TempRootFamily.Prague,
            factsFor("6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k", "prague"),
            "-abogki536749445-4k",
        ),
        FamilyCase(
            TempRootFamily.Xring,
            factsFor("6.18.21-android17-5-g7fcbffcad3e1-abogki553682993-4k", "violin"),
            "-abogki553682993-4k",
        ),
        FamilyCase(
            TempRootFamily.Pyb110,
            factsFor("6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k", "PYB110"),
            "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        ),
    )

    /** 造一个已导入的包目录（入口 / ko / ksud / profile.json 都有）。 */
    private fun stagedPack(packRoot: File, family: TempRootFamily): File {
        val dir = File(packRoot, family.id).also { it.mkdirs() }
        File(dir, TempRootPackFormat.EXPLOIT).writeText("EXPLOIT-" + family.id)
        File(dir, TempRootPackFormat.MODULE).writeText("KO")
        File(dir, TempRootPackFormat.KSUD).writeText("KSUD")
        File(dir, "profile.json").writeText("{}")
        return dir
    }

    /** 目录里每个文件的 sha256（钉住「跑完包一个字节都不变」）。 */
    private fun digests(dir: File): Map<String, String> =
        dir.listFiles().orEmpty().sortedBy { it.name }.associate { it.name to TempRootPack.sha256(it) }

    private fun manifestFor(case: FamilyCase, sha: String) = TempRootPackManifest(
        family = case.family.id,
        label = case.family.label,
        sizeBytes = 64L,
        archiveBytes = 64L,
        importedAt = 1_700_000_000_000L,
        sha256 = sha,
        devices = TempRootProfiles.byFamily(case.family)!!.codenames,
        kernelSuffix = case.kernelSuffix,
        pageSize = 4096,
        abi = "arm64",
        entry = "shell",
    )

    private fun packRunner(host: TempRootProcessHost, packRoot: File, facts: DeviceFacts) = TempRootRunner(
        assetSource = okAssets,
        host = host,
        // root 通道的导出根 = filesDir/temproot/run
        stageRoot = File(packRoot.parentFile, TempRootRootLayout.RUN_DIR),
        factsProvider = { facts },
        uidProvider = { 2000 },
        selinuxProvider = { "u:r:shell:s0" },
        suProbe = { rootId },
        afterChmod = null,
        packRoot = packRoot,
        channel = ExecutionChannel.Root,
    )

    @Test
    fun rootChannelRunsImportedPacksFromARunCopyAndNeverDeletesThem() {
        for (case in familyCases) {
            val temproot = tempDir()
            val packRoot = File(temproot, "packs")
            val dir = stagedPack(packRoot, case.family)
            val sha = TempRootPack.sha256(File(dir, TempRootPackFormat.EXPLOIT))
            val before = digests(dir)
            val entry = TempRootProfiles.byFamily(case.family)!!
            val host = FakeHost(TempRootRunResult(exitCode = 0))
            val logs = mutableListOf<String>()

            val state = packRunner(RootShellHost(host = host, packRoot = packRoot), packRoot, case.facts)
                .execute(entry, TempRootChainSource.Imported(manifestFor(case, sha))) { _, text -> logs += text }

            assertTrue(case.family.id + " 应当成功，实际=" + state, state is TempRootState.Succeeded)
            val runDir = File(temproot, "run/" + entry.id)
            val suLine = host.capturedArgv!![2]
            assertTrue("入口必须指向 run 目录：" + suLine, suLine.contains(File(runDir, TempRootPackFormat.EXPLOIT).absolutePath))
            assertFalse("绝不能指向包目录", suLine.contains(File(dir, TempRootPackFormat.EXPLOIT).absolutePath))
            if (entry.extras.contains("profile.json")) {
                assertTrue(suLine.contains("--profile=" + File(runDir, "profile.json").absolutePath))
                assertTrue(suLine.contains("--workdir=" + runDir.absolutePath))
            }
            assertEquals(case.family.id + " 的包必须原样保留", before, digests(dir))
            assertFalse("跑完只清理 run 目录", runDir.exists())
            assertTrue(logs.any { it.contains("已复制运行副本") })
        }
    }

    @Test
    fun rootChannelKeepsThePackWhenTheChainFails() {
        for (case in familyCases) {
            val temproot = tempDir()
            val packRoot = File(temproot, "packs")
            val dir = stagedPack(packRoot, case.family)
            val sha = TempRootPack.sha256(File(dir, TempRootPackFormat.EXPLOIT))
            val before = digests(dir)
            val entry = TempRootProfiles.byFamily(case.family)!!
            val host = FakeHost(TempRootRunResult(exitCode = 1))

            val state = packRunner(RootShellHost(host = host, packRoot = packRoot), packRoot, case.facts)
                .execute(entry, TempRootChainSource.Imported(manifestFor(case, sha))) { _, _ -> }

            assertTrue(state is TempRootState.Failed)
            assertEquals(TempRootFailureReason.NonZeroExit, (state as TempRootState.Failed).reason)
            assertEquals("失败也不能动包", before, digests(dir))
            assertFalse(File(temproot, "run/" + entry.id).exists())
        }
    }

    @Test
    fun rootChannelKeepsThePackWhenTheProcessCannotStart() {
        val temproot = tempDir()
        val packRoot = File(temproot, "packs")
        val dir = stagedPack(packRoot, TempRootFamily.Prague)
        val sha = TempRootPack.sha256(File(dir, TempRootPackFormat.EXPLOIT))
        val before = digests(dir)
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!

        val state = packRunner(RootShellHost(host = ThrowingHost(), packRoot = packRoot), packRoot, familyCases[0].facts)
            .execute(entry, TempRootChainSource.Imported(manifestFor(familyCases[0], sha))) { _, _ -> }

        assertTrue(state is TempRootState.Failed)
        assertEquals(TempRootFailureReason.ProcessStartFailed, (state as TempRootState.Failed).reason)
        assertEquals("起进程失败也不能动包", before, digests(dir))
        assertFalse(File(temproot, "run/" + entry.id).exists())
    }

    /** 兜底：即使有人把入口直接指到 packs/ 下，root 通道也绝不删包目录。 */
    @Test
    fun rootHostRefusesToDeleteAnImportedPackDirectory() {
        val packRoot = File(tempDir(), "packs")
        val dir = stagedPack(packRoot, TempRootFamily.Prague)
        val entry = File(dir, TempRootPackFormat.EXPLOIT)
        val logs = mutableListOf<String>()

        RootShellHost(host = FakeHost(TempRootRunResult(exitCode = 0)), packRoot = packRoot)
            .run(listOf(entry.absolutePath), 1_000L) { _, text -> logs += text }

        assertTrue("包目录必须还在", dir.isDirectory)
        assertTrue(File(dir, "profile.json").isFile)
        assertTrue(File(dir, TempRootPackFormat.KSUD).isFile)
        assertTrue(logs.any { it.contains("已跳过清理") })
        assertFalse(logs.any { it.startsWith("已清理运行目录") })
    }
}
