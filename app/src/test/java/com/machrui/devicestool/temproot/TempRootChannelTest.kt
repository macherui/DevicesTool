package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Shizuku 执行通道的纯 JVM 测试：门禁矩阵、远端布局（路径 / argv / env）、
 * 发布流程、以及 [ShizukuShellHost] 的整条「发布 → 改写 → 执行 → 清理」。
 *
 * 需要真机才能验证的部分（`Shizuku.pingBinder()`、真正的 shell 进程）不在这里，
 * 这里全部用假的 [ShizukuRuntime] / [TempRootRemotePublisher] 驱动。
 */
class TempRootChannelTest {

    // ———— 1. 通道决策矩阵 ————

    private val nonAuthorized = listOf(
        ShizukuStatus.NotInstalled,
        ShizukuStatus.NotRunning,
        ShizukuStatus.PermissionDenied,
    )

    @Test
    fun profileMismatchIsAlwaysRejected() {
        // profile 不匹配时，Shizuku 装没装、授权没授权、勾没勾都无关：一律拒绝
        for (status in nonAuthorized + ShizukuStatus.Authorized) {
            for (fallback in listOf(true, false)) {
                val decision = TempRootChannelPolicy.decide(
                    profileSupported = false,
                    shizuku = status,
                    allowInAppFallback = fallback,
                )
                assertTrue("应拒绝：status=" + status, decision is TempRootChannelDecision.Rejected)
                assertEquals(
                    TempRootFailureReason.UnsupportedProfile,
                    (decision as TempRootChannelDecision.Rejected).reason,
                )
                assertNull(decision.channelOrNull)
                assertFalse(decision.isAllowed)
            }
        }
    }

    @Test
    fun authorizedUsesShizukuRegardlessOfFallbackCheckbox() {
        for (fallback in listOf(true, false)) {
            val decision = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = ShizukuStatus.Authorized,
                allowInAppFallback = fallback,
            )
            assertEquals(
                TempRootChannelDecision.Allowed(ExecutionChannel.Shizuku),
                decision,
            )
            assertTrue(decision.isAllowed)
            assertEquals(ExecutionChannel.Shizuku, decision.channelOrNull)
        }
    }

    @Test
    fun supportedButUnauthorizedWithoutCheckboxIsRejectedWithReason() {
        for (status in nonAuthorized) {
            val decision = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = status,
                allowInAppFallback = false,
            )
            assertTrue("应拒绝：status=" + status, decision is TempRootChannelDecision.Rejected)
            val rejected = decision as TempRootChannelDecision.Rejected
            assertEquals(TempRootFailureReason.ShizukuUnavailable, rejected.reason)
            // 详情必须说清是哪一种「不可用」，否则用户不知道该装、该启动还是该授权
            assertEquals(status.logText, rejected.detail)
        }
    }

    @Test
    fun supportedUnauthorizedWithCheckboxFallsBackToInApp() {
        for (status in nonAuthorized) {
            val decision = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = status,
                allowInAppFallback = true,
            )
            assertEquals(TempRootChannelDecision.Allowed(ExecutionChannel.InApp), decision)
            assertEquals(ExecutionChannel.InApp, decision.channelOrNull)
        }
    }

    @Test
    fun channelLogTagsMatchTheRequiredLines() {
        // 日志里必须是这两行之一（需求原话：通道=Shizuku / 通道=应用内）
        assertEquals("Shizuku", ExecutionChannel.Shizuku.logTag)
        assertEquals("应用内", ExecutionChannel.InApp.logTag)
        assertTrue(ExecutionChannel.Shizuku.isShell)
        assertFalse(ExecutionChannel.InApp.isShell)
    }

    // ———— 2. 远端路径选择 ————

    @Test
    fun remotePathsLiveUnderDataLocalTmp() {
        // shell（uid 2000）读不到 /data/user/0/<pkg>，唯一可写可执行的地方是 /data/local/tmp
        assertEquals(
            "/data/local/tmp/devicestool-temproot/pyb110-61821",
            TempRootShellLayout.remoteDir("pyb110-61821"),
        )
        assertEquals(
            "/data/local/tmp/devicestool-temproot/pyb110-61821/exp",
            TempRootShellLayout.remoteFile("pyb110-61821", "exp"),
        )
        assertTrue(TempRootShellLayout.REMOTE_ROOT.startsWith("/data/local/tmp/"))
        assertTrue(TempRootShellLayout.isRemote(TempRootShellLayout.remoteFile("x", "exp")))
        assertFalse(TempRootShellLayout.isRemote("/data/user/0/com.machrui.devicestool/files/temproot/x/exp"))
    }

    @Test
    fun pathSegmentsAreSanitizedAgainstTraversalAndShellMetacharacters() {
        // `..` / 空串一律替换成固定名，绝不允许出现穿越
        assertEquals("file", TempRootShellLayout.safeSegment(".."))
        assertEquals("file", TempRootShellLayout.safeSegment(""))
        assertEquals("file", TempRootShellLayout.safeSegment("."))
        assertEquals("exp", TempRootShellLayout.safeSegment("exp"))
        // 绝对路径 / 穿越串都会被压平，绝不会跳出 REMOTE_ROOT
        val escaped = TempRootShellLayout.remoteDir("../../data/data/com.machrui.devicestool")
        assertTrue(escaped, escaped.startsWith(TempRootShellLayout.REMOTE_ROOT + "/"))
        assertFalse(escaped.contains(".."))
        // 分号 / 空格 / 引号之类的 shell 元字符被替换
        val file = TempRootShellLayout.remoteFile("x", "a;rm -rf /")
        assertTrue(file, file.startsWith(TempRootShellLayout.REMOTE_ROOT + "/"))
        assertFalse(file.contains(";"))
        assertFalse(file.contains(" "))
    }

    @Test
    fun translatePathOnlyTouchesOurOwnDirectory() {
        val local = "/data/user/0/com.machrui.devicestool/files/temproot/pyb110-61821"
        val remote = TempRootShellLayout.remoteDir("pyb110-61821")
        assertEquals(remote, TempRootShellLayout.translatePath(local, local, remote))
        assertEquals(
            remote + "/profile.json",
            TempRootShellLayout.translatePath(local + "/profile.json", local, remote),
        )
        // 本来就在别处的路径（例如上游默认的 /data/local/tmp/cve99491）原样保留
        assertEquals(
            "/data/local/tmp/cve99491/profile.json",
            TempRootShellLayout.translatePath("/data/local/tmp/cve99491/profile.json", local, remote),
        )
    }

    // ———— 3. 命令构造：argv / env / workDir ————

    @Test
    fun planRewritesArgvAndEnvToRemotePaths() {
        val local = "/data/user/0/com.machrui.devicestool/files/temproot/prague-99491"
        val argv = listOf(
            local + "/exploit-prague-99491",
            "--auto",
            "--profile=" + local + "/profile.json",
            "--workdir=" + local,
        )
        val env = linkedMapOf(
            "KSU_MODULE" to local + "/kernelsu-prague.ko",
            "KSUD_SRC" to local + "/ksud",
            "KSU_LABEL" to "REDMI K90 Max",
        )
        val launch = TempRootShellLayout.plan(argv, env, local, "prague-99491")
        val remote = TempRootShellLayout.remoteDir("prague-99491")

        // argv[0] 必须是远端路径（应用私有目录 shell 读不到）
        assertEquals(remote + "/exploit-prague-99491", launch.argv[0])
        assertEquals("--auto", launch.argv[1])
        assertEquals("--profile=" + remote + "/profile.json", launch.argv[2])
        assertEquals("--workdir=" + remote, launch.argv[3])

        // env：基础 PATH / HOME / TMPDIR + 翻译过的链路变量，非路径变量原样保留
        assertEquals(
            "/sbin:/system/sbin:/system/bin:/system/xbin",
            launch.env["PATH"],
        )
        assertEquals(remote, launch.env["HOME"])
        assertEquals(remote, launch.env["TMPDIR"])
        assertEquals(remote + "/kernelsu-prague.ko", launch.env["KSU_MODULE"])
        assertEquals(remote + "/ksud", launch.env["KSUD_SRC"])
        assertEquals("REDMI K90 Max", launch.env["KSU_LABEL"])

        // workDir 也是远端目录：二进制在 cwd 里写临时文件才不会落到 "/"
        assertEquals(remote, launch.workDir)
        assertEquals(remote, launch.remoteDir)
        assertEquals(remote + "/exploit-prague-99491", launch.remoteEntry)
    }

    @Test
    fun planKeepsRealcredStyleProfileArguments() {
        val local = "/data/user/0/com.machrui.devicestool/files/temproot/pyb110-61821"
        val launch = TempRootShellLayout.plan(
            argv = listOf(local + "/exp", "--mode=real_cred"),
            env = emptyMap(),
            localDir = local,
            entryId = "pyb110-61821",
        )
        val remote = TempRootShellLayout.remoteDir("pyb110-61821")
        assertEquals(listOf(remote + "/exp", "--mode=real_cred"), launch.argv)
        assertEquals("''", TempRootCommand.quote(""))
        // 直接拼出来的命令行也要能读（日志里就是它）
        assertTrue(launch.shellLine().startsWith(remote + "/exp --mode=real_cred"))
    }

    @Test
    fun helperCommandsAreShellSafe() {
        assertEquals(
            listOf("sh", "-c", "mkdir -p /data/local/tmp/devicestool-temproot/x"),
            TempRootShellLayout.mkdirArgv(TempRootShellLayout.remoteDir("x")),
        )
        assertEquals(
            listOf("sh", "-c", "cat > /data/local/tmp/devicestool-temproot/x/exp"),
            TempRootShellLayout.writeArgv(TempRootShellLayout.remoteFile("x", "exp")),
        )
        assertEquals(
            listOf("sh", "-c", "chmod 755 /data/local/tmp/devicestool-temproot/x/exp"),
            TempRootShellLayout.chmodArgv(TempRootShellLayout.remoteFile("x", "exp")),
        )
        assertEquals(
            listOf("sh", "-c", "wc -c < /data/local/tmp/devicestool-temproot/x/exp"),
            TempRootShellLayout.sizeArgv(TempRootShellLayout.remoteFile("x", "exp")),
        )
        assertEquals(
            listOf("sh", "-c", "rm -rf /data/local/tmp/devicestool-temproot/x"),
            TempRootShellLayout.removeArgv(TempRootShellLayout.remoteDir("x")),
        )
        // 带 shell 元字符的路径必须被单引号包住（否则等于给 shell 注入）
        val quoted = TempRootShellLayout.writeArgv("/tmp/a;rm -rf /")
        assertEquals("cat > '/tmp/a;rm -rf /'", quoted[2])
    }

    // ———— 4. 发布流程（假 runtime 记录每条 shell 命令）————

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile().also { it.deleteOnExit() }

    private fun localStagingDir(): File {
        val dir = File(tempDir("temproot-stage"), "pyb110-61821")
        assertTrue(dir.mkdirs())
        File(dir, "exp").writeBytes("ELF".toByteArray())
        File(dir, "profile.json").writeBytes("JSON".toByteArray())
        return dir
    }

    @Test
    fun publisherWritesEveryFileAndVerifiesSize() {
        val local = localStagingDir()
        val runtime = RecordingRuntime(
            respond = { calls, script ->
                if (script.contains("wc -c <")) {
                    (calls.lastOrNull { it.stdin != null }?.stdin?.size ?: 0).toString() + "\n"
                } else {
                    ""
                }
            },
        )
        val result = ShizukuRemotePublisher(runtime).publish("pyb110-61821", local, "exp") { }
        assertTrue(result.toString(), result is TempRootPublishResult.Ok)
        val ok = result as TempRootPublishResult.Ok
        assertEquals(2, ok.files)
        assertEquals(7L, ok.totalBytes)
        assertEquals(
            TempRootShellLayout.remoteFile("pyb110-61821", "exp"),
            ok.remoteEntry,
        )

        val scripts = runtime.calls.map { it.script }
        assertTrue(scripts.toString(), scripts.any { it.startsWith("mkdir -p ") })
        assertTrue(scripts.toString(), scripts.any { it == "cat > " + TempRootShellLayout.remoteFile("pyb110-61821", "exp") })
        assertTrue(scripts.toString(), scripts.any { it == "cat > " + TempRootShellLayout.remoteFile("pyb110-61821", "profile.json") })
        assertTrue(scripts.toString(), scripts.any { it.startsWith("wc -c < ") })
        assertTrue(scripts.toString(), scripts.any { it == "chmod 755 " + TempRootShellLayout.remoteFile("pyb110-61821", "exp") })

        // 字节确实是从应用进程写进 stdin 的（不是让 shell 去读私有目录）
        val written = runtime.calls.filter { it.stdin != null }
        assertEquals(listOf(3, 4), written.map { it.stdin!!.size })

        // 所有辅助命令都在 /data/local/tmp 下执行
        assertTrue(runtime.calls.all { it.workDir == TempRootShellLayout.REMOTE_ROOT })
    }

    @Test
    fun publisherRejectsSizeMismatch() {
        val local = localStagingDir()
        // 模拟「cat 静默失败 / 被截断」：远端回读的字节数永远比本地多 1
        val runtime = RecordingRuntime(
            respond = { calls, script ->
                if (script.contains("wc -c <")) {
                    ((calls.lastOrNull { it.stdin != null }?.stdin?.size ?: 0) + 1).toString() + "\n"
                } else {
                    ""
                }
            },
        )
        val result = ShizukuRemotePublisher(runtime).publish("pyb110-61821", local, "exp") { }
        assertTrue(result.toString(), result is TempRootPublishResult.Failed)
        assertTrue(
            (result as TempRootPublishResult.Failed).message.contains("大小不一致"),
        )
    }

    @Test
    fun publisherRefusesEmptyDirectory() {
        val empty = File(tempDir("temproot-empty"), "pyb110-61821")
        assertTrue(empty.mkdirs())
        val result = ShizukuRemotePublisher(RecordingRuntime()).publish("pyb110-61821", empty, "exp") { }
        assertTrue(result.toString(), result is TempRootPublishResult.Failed)
        assertTrue((result as TempRootPublishResult.Failed).message.contains("没有可发布"))
    }

    // ———— 5. ShizukuShellHost：整条链路 ————

    @Test
    fun hostPublishesRewritesRunsAndCleansUp() {
        val local = localStagingDir()
        val entry = File(local, "exp")
        val remoteDir = TempRootShellLayout.remoteDir("pyb110-61821")

        val runtime = RecordingRuntime(
            respond = { _, script -> if (script.contains("/exp")) "uid=0(root) context=u:r:ksu:s0" else "" },
        )
        val publisher = FakePublisher(
            TempRootPublishResult.Ok(remoteDir, remoteDir + "/exp", 2, 7L),
        )
        val host = ShizukuShellHost(publisher = publisher, bridge = runtime, graceMs = 50L)

        val lines = mutableListOf<String>()
        val result = host.run(
            argv = listOf(entry.absolutePath, "--workdir=" + local.absolutePath),
            timeoutMs = 2_000L,
            env = linkedMapOf("KSU_WORKDIR" to local.absolutePath),
        ) { _, text -> lines += text }

        // 1) 日志里必须有「通道=Shizuku」（需求：便于排查）
        assertTrue(lines.toString(), lines.contains("通道=Shizuku"))

        // 2) 发布用的是入口所在目录 + 入口名
        assertEquals("pyb110-61821", publisher.seen?.first)
        assertEquals(entry.name, publisher.seen?.third)

        // 3) 真正执行的 argv 全部是远端路径，workDir 也是远端目录
        val exec = runtime.calls.first { it.argv.any { arg -> arg.endsWith("/exp") } }
        assertEquals(remoteDir + "/exp", exec.argv[0])
        assertEquals("--workdir=" + remoteDir, exec.argv[1])
        assertEquals(remoteDir, exec.workDir)
        assertEquals(remoteDir, exec.env["KSU_WORKDIR"])
        assertNotNull(exec.env["PATH"])

        // 4) 跑完把远端目录删掉（不在设备上留 exploit）
        assertTrue(
            runtime.calls.toString(),
            runtime.calls.any { it.script == "rm -rf " + remoteDir },
        )
        assertTrue(lines.toString(), lines.any { it.startsWith("已清理远端目录") })

        // 5) 退出码原样透传
        assertEquals(0, result.exitCode)
        assertFalse(result.timedOut)
        assertNull(result.startError)
    }

    @Test
    fun hostFailsWhenPublisherFails() {
        val local = localStagingDir()
        val publisher = FakePublisher(TempRootPublishResult.Failed("创建远端目录失败"))
        val runtime = RecordingRuntime()
        val host = ShizukuShellHost(publisher = publisher, bridge = runtime, graceMs = 50L)
        val lines = mutableListOf<String>()
        val result = host.run(listOf(File(local, "exp").absolutePath), 2_000L) { _, text -> lines += text }

        assertEquals(127, result.exitCode)
        assertEquals("创建远端目录失败", result.startError)
        assertTrue(lines.toString(), lines.contains("通道=Shizuku"))
        // 发布都没成功，绝不应该去 spawn
        assertTrue(runtime.calls.isEmpty())
    }

    @Test
    fun hostReportsStartErrorWhenShizukuRefuses() {
        val local = localStagingDir()
        val runtime = RecordingRuntime(failWith = ShizukuError("Shizuku 服务未连接"))
        val host = ShizukuShellHost(
            publisher = FakePublisher(
                TempRootPublishResult.Ok(
                    TempRootShellLayout.remoteDir("pyb110-61821"),
                    TempRootShellLayout.remoteFile("pyb110-61821", "exp"),
                    2,
                    7L,
                ),
            ),
            bridge = runtime,
            graceMs = 50L,
        )
        val result = host.run(listOf(File(local, "exp").absolutePath), 2_000L) { _, _ -> }
        assertEquals(127, result.exitCode)
        assertEquals("Shizuku 服务未连接", result.startError)
    }

    @Test
    fun hostKillsTimedOutProcess() {
        val local = localStagingDir()
        val runtime = RecordingRuntime(
            aliveMs = { script -> if (script.startsWith("rm -rf")) 0L else 60_000L },
        )
        val host = ShizukuShellHost(
            publisher = FakePublisher(
                TempRootPublishResult.Ok(
                    TempRootShellLayout.remoteDir("pyb110-61821"),
                    TempRootShellLayout.remoteFile("pyb110-61821", "exp"),
                    2,
                    7L,
                ),
            ),
            bridge = runtime,
            graceMs = 50L,
        )
        val result = host.run(listOf(File(local, "exp").absolutePath), 80L) { _, _ -> }
        assertTrue(result.timedOut)
        assertEquals(124, result.exitCode)
    }

    // ———— 6. 导入包：Shizuku 通道同样是「先拷贝到 run 目录再执行」————

    @Test
    fun shizukuChannelRunsAnImportedPackFromARunCopy() {
        val temproot = tempDir("temproot-shizuku-pack")
        val packRoot = File(temproot, "packs")
        val dir = File(packRoot, "prague").also { it.mkdirs() }
        File(dir, TempRootPackFormat.EXPLOIT).writeText("EXPLOIT")
        File(dir, TempRootPackFormat.MODULE).writeText("KO")
        File(dir, TempRootPackFormat.KSUD).writeText("KSUD")
        val entry = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
        val sha = TempRootPack.sha256(File(dir, TempRootPackFormat.EXPLOIT))
        val before = dir.listFiles().orEmpty().sortedBy { it.name }
            .associate { it.name to TempRootPack.sha256(it) }
        val remoteDir = TempRootShellLayout.remoteDir(entry.id)
        val runtime = RecordingRuntime()
        val publisher = FakePublisher(
            TempRootPublishResult.Ok(remoteDir, remoteDir + "/exploit", 3, 16L),
        )
        val host = ShizukuShellHost(publisher = publisher, bridge = runtime, graceMs = 50L)
        var probes = 0
        val runner = TempRootRunner(
            assetSource = object : TempRootAssetSource {
                override fun list(dir: String): List<String> = emptyList()
                override fun read(path: String): ByteArray = throw java.io.FileNotFoundException(path)
            },
            host = host,
            stageRoot = temproot,
            factsProvider = {
                DeviceFacts(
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
            channel = ExecutionChannel.Shizuku,
        )

        val state = runner.execute(
            entry,
            TempRootChainSource.Imported(
                TempRootPackManifest(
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

        assertTrue("应当成功，实际=" + state, state is TempRootState.Succeeded)
        val runDir = File(temproot, "run/" + entry.id)
        // 发布的是 run 副本，不是包目录
        assertEquals(runDir, publisher.seen?.second)
        assertEquals(TempRootPackFormat.EXPLOIT, publisher.seen?.third)
        assertEquals("包必须原样保留", before, dir.listFiles().orEmpty().sortedBy { it.name }
            .associate { it.name to TempRootPack.sha256(it) })
        assertFalse("跑完只清理 run 目录", runDir.exists())
        assertTrue(runtime.calls.any { it.script == "rm -rf " + remoteDir })
    }

    // ———— 假实现 ————

    /** 记录一次 shell 调用（argv / env / workDir / 写进 stdin 的字节）。 */
    private class Call(
        val argv: List<String>,
        val env: Map<String, String>,
        val workDir: String,
    ) {
        var stdin: ByteArray? = null

        /** `sh -c "<script>"` 里的脚本部分；不是 sh -c 形态时为空串。 */
        val script: String get() = argv.getOrNull(2).orEmpty()
    }

    /**
     * 假的 [ShizukuRuntime]：像真 Shizuku 一样返回一个 `Process`（带 stdout / stdin / 退出码），
     * 并把每次调用记下来，于是「发布了什么、用什么 argv / env 执行」都能断言。
     */
    private class RecordingRuntime(
        private val respond: (List<Call>, String) -> String = { _, _ -> "" },
        private val exit: (String) -> Int = { 0 },
        private val aliveMs: (String) -> Long = { 0L },
        private val failWith: Throwable? = null,
    ) : ShizukuRuntime {

        val calls = mutableListOf<Call>()

        override fun newShellProcess(
            argv: List<String>,
            env: Map<String, String>,
            workDir: String,
        ): Process {
            failWith?.let { throw it }
            val call = Call(argv, env, workDir)
            val stdout = respond(calls, call.script)
            calls += call
            return FakeProcess(
                stdout = stdout,
                exit = exit(call.script),
                aliveMs = aliveMs(call.script),
            ) { bytes -> if (bytes.isNotEmpty()) call.stdin = bytes }
        }
    }

    /** 假进程：按构造参数给 stdout / 退出码 / 存活时长，并记录写进 stdin 的字节。 */
    private class FakeProcess(
        private val stdout: String,
        private val exit: Int,
        private val aliveMs: Long,
        private val onStdin: (ByteArray) -> Unit,
    ) : Process() {

        private val startedAt = System.currentTimeMillis()
        private var destroyed = false
        private val stdin = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                onStdin(toByteArray())
            }
        }

        override fun getOutputStream(): OutputStream = stdin
        override fun getInputStream(): InputStream = ByteArrayInputStream(stdout.toByteArray())
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = exit
        override fun exitValue(): Int = if (isAlive()) throw IllegalThreadStateException() else exit
        override fun destroy() { destroyed = true }

        override fun isAlive(): Boolean =
            !destroyed && System.currentTimeMillis() - startedAt < aliveMs

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val deadline = System.nanoTime() + unit.toNanos(timeout)
            while (isAlive()) {
                if (System.nanoTime() >= deadline) return false
                Thread.sleep(5L)
            }
            return true
        }
    }

    /** 假发布器：不碰磁盘，直接返回预设结果并记录入参。 */
    private class FakePublisher(private val result: TempRootPublishResult) : TempRootRemotePublisher {

        var seen: Triple<String, File, String>? = null

        override fun publish(
            entryId: String,
            localDir: File,
            entryName: String,
            log: (String) -> Unit,
        ): TempRootPublishResult {
            seen = Triple(entryId, localDir, entryName)
            return result
        }
    }
}
