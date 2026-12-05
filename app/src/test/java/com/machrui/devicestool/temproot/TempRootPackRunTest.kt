package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 已导入包 → 运行副本（[TempRootPackRun]）的纯 JVM 用例。
 *
 * 钉住「先拷贝再执行、跑完只清副本」这条规则里**拷贝**这一半：
 *  - 整目录拷贝、字节一致、可执行位保留；
 *  - 上一次留下的残留先清掉；
 * - 包目录与运行目录互相包含时直接拒绝（否则清理副本会连带删掉包）；
 * - 段名过安全化，`..` 穿不出去。
 *
 * 「跑完包还在、sha256 不变、run 目录被清」由 Runner 端到端用例钉（TempRootRunnerTest /
 * TempRootRootChannelTest / TempRootChannelTest / WirelessAdbProcessHostTest）。
 */
class TempRootPackRunTest {

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-pack-run").toFile().also { it.deleteOnExit() }

    private fun pack(packRoot: File, family: String = "prague"): File {
        val dir = File(packRoot, family).also { it.mkdirs() }
        File(dir, TempRootPackFormat.EXPLOIT).writeText("EXPLOIT")
        File(dir, TempRootPackFormat.MODULE).writeText("KO")
        File(dir, TempRootPackFormat.KSUD).writeText("KSUD")
        File(dir, "profile.json").writeText("{}")
        File(dir, TempRootPackFormat.EXPLOIT).setExecutable(true, false)
        File(dir, TempRootPackFormat.KSUD).setExecutable(true, false)
        return dir
    }

    @Test
    fun stageCopiesEveryFileAndKeepsTheExecutableBit() {
        val root = tempDir()
        val dir = pack(File(root, "packs"))
        val runDir = TempRootPackRun.runDir(File(root, "run"), "prague-61269")

        val result = TempRootPackRun.stage(dir, runDir)

        assertTrue(result.toString(), result is TempRootPackRun.Result.Ok)
        val ok = result as TempRootPackRun.Result.Ok
        assertEquals(runDir, ok.dir)
        assertEquals(4, ok.files)
        assertEquals(dir.listFiles().orEmpty().sumOf { it.length() }, ok.bytes)
        for (name in listOf("exploit", "ksu.ko", "ksud", "profile.json")) {
            assertEquals(name + " 内容不一致", File(dir, name).readText(), File(runDir, name).readText())
        }
        assertTrue("入口要能直接 exec", File(runDir, TempRootPackFormat.EXPLOIT).canExecute())
        assertTrue("ksud 要能直接 exec", File(runDir, TempRootPackFormat.KSUD).canExecute())
        // 没有可执行位的文件不该被无差别置位（POSIX 上才有区别；Windows 上两边恒为 true）
        assertEquals(
            File(dir, TempRootPackFormat.MODULE).canExecute(),
            File(runDir, TempRootPackFormat.MODULE).canExecute(),
        )
        // 原包一个文件都没少
        assertEquals(4, dir.listFiles().orEmpty().size)
    }

    @Test
    fun stageReplacesALeftoverRunDirectory() {
        val root = tempDir()
        val dir = pack(File(root, "packs"))
        val runDir = TempRootPackRun.runDir(File(root, "run"), "prague-61269")
        runDir.mkdirs()
        File(runDir, "stale").writeText("上一次没清掉的残留")

        val result = TempRootPackRun.stage(dir, runDir)

        assertTrue(result is TempRootPackRun.Result.Ok)
        assertFalse(File(runDir, "stale").exists())
        assertTrue(File(runDir, TempRootPackFormat.EXPLOIT).isFile)
    }

    @Test
    fun stageRefusesWhenTheDirectoriesContainEachOther() {
        val root = tempDir()
        val dir = pack(File(root, "packs"))

        // 运行目录在包目录里面：清理副本会连带删包，必须拒绝
        val inside = TempRootPackRun.stage(dir, File(dir, "run"))
        assertTrue(inside.toString(), inside is TempRootPackRun.Result.Failed)
        assertTrue(dir.isDirectory)

        // 包目录在运行目录里面：同样拒绝
        val outer = File(root, "run").also { it.mkdirs() }
        val nested = pack(outer)
        val outside = TempRootPackRun.stage(nested, outer)
        assertTrue(outside.toString(), outside is TempRootPackRun.Result.Failed)
        assertTrue(nested.isDirectory)
    }

    @Test
    fun stageReportsAMissingPackDirectory() {
        val root = tempDir()
        val result = TempRootPackRun.stage(File(root, "packs/none"), File(root, "run/none"))
        assertTrue(result is TempRootPackRun.Result.Failed)
        assertTrue((result as TempRootPackRun.Result.Failed).message.contains("包目录不存在"))
        assertFalse(File(root, "run/none").exists())
    }

    @Test
    fun runDirSanitizesTheEntryId() {
        val runRoot = File("/tmp/temproot/run")
        assertEquals(
            File(runRoot, "prague-61269").absolutePath,
            TempRootPackRun.runDir(runRoot, "prague-61269").absolutePath,
        )
        assertEquals(File(runRoot, "file").absolutePath, TempRootPackRun.runDir(runRoot, "..").absolutePath)
        assertEquals("run", TempRootPackRun.RUN_DIR)
    }

    @Test
    fun isUnderHandlesEqualityAndPrefixes() {
        assertTrue(TempRootPackRun.isUnder(File("/a/b"), File("/a/b")))
        assertTrue(TempRootPackRun.isUnder(File("/a/b/c"), File("/a/b")))
        assertFalse("同前缀但不是子目录", TempRootPackRun.isUnder(File("/a/bc"), File("/a/b")))
        assertFalse(TempRootPackRun.isUnder(File("/a"), File("/a/b")))
    }
}
