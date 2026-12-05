package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

class TempRootAssetsTest {

    /**
     * 注册表里已经没有内置族了（v2.13 起 pyb110 也改成导入包），但这一组用例要验证的正是
     * 「内置资产导出」这条路径，所以在这里自己造一个内置 entry（入口名仍是上游的 `exp`）。
     */
    private val profile = TempRootProfiles.byId("pyb110-61821")!!.copy(
        exploit = "exp",
        packaging = TempRootPackaging.Builtin,
    )

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-assets").toFile().also { it.deleteOnExit() }

    private class MapSource(private val files: Map<String, ByteArray>) : TempRootAssetSource {
        override fun list(dir: String): List<String> =
            files.keys.filter { it.startsWith(dir + "/") }.map { it.substring(dir.length + 1) }

        override fun read(path: String): ByteArray =
            files[path] ?: throw FileNotFoundException(path)
    }

    @Test
    fun stagesBinaryAndProfile() {
        val dir = tempDir()
        val source = MapSource(
            mapOf(
                "temproot/pyb110-61821/exp" to "BINARY".toByteArray(),
                "temproot/pyb110-61821/profile.json" to "JSON".toByteArray(),
            ),
        )
        val chmodded = mutableListOf<String>()
        val result = TempRootAssets.stage(
            entry = profile,
            source = source,
            destDir = dir,
            chmod = { target -> chmodded += target.name; true },
        )
        assertTrue("导出应当成功，实际 " + result, result is TempRootStageResult.Ok)
        val staged = (result as TempRootStageResult.Ok).staged
        assertEquals("exp", staged.entry.name)
        assertEquals(2, staged.files.size)
        // "BINARY" 6 字节 + "JSON" 4 字节：合计必须按实际写入量算
        assertEquals(("BINARY".length + "JSON".length).toLong(), staged.totalBytes)
        assertEquals("BINARY", staged.entry.readText())
        assertTrue(File(dir, "profile.json").isFile)
        assertEquals(listOf("exp"), chmodded)
    }

    @Test
    fun restageOverwritesPreviousContent() {
        val dir = tempDir()
        File(dir, "exp").writeText("stale")
        val source = MapSource(mapOf("temproot/pyb110-61821/exp" to "fresh".toByteArray()))
        val result = TempRootAssets.stage(profile, source, dir, chmod = { true })
        assertTrue(result is TempRootStageResult.Missing)
        assertEquals("fresh", File(dir, "exp").readText())
    }

    @Test
    fun missingAssetsAreAllReported() {
        val dir = tempDir()
        val result = TempRootAssets.stage(profile, MapSource(emptyMap()), dir, chmod = { true })
        assertTrue(result is TempRootStageResult.Missing)
        assertEquals(
            listOf(
                "temproot/pyb110-61821/exp",
                "temproot/pyb110-61821/profile.json",
            ),
            (result as TempRootStageResult.Missing).assetPaths,
        )
    }

    @Test
    fun allZeroContentIsRejected() {
        val dir = tempDir()
        val source = MapSource(mapOf("temproot/pyb110-61821/exp" to ByteArray(64)))
        val result = TempRootAssets.stage(profile, source, dir, chmod = { true })
        assertTrue(result is TempRootStageResult.Failed)
        assertTrue((result as TempRootStageResult.Failed).message.contains("exp"))
    }

    @Test
    fun profileWithoutBinaryIsMissing() {
        val dir = tempDir()
        val withoutBinary = TempRootProfiles.byId("vermeer-515178")!!
        val result = TempRootAssets.stage(withoutBinary, MapSource(emptyMap()), dir, chmod = { true })
        assertTrue(result is TempRootStageResult.Missing)
        assertEquals(
            listOf("temproot/vermeer-515178"),
            (result as TempRootStageResult.Missing).assetPaths,
        )
        assertFalse(File(dir, "exp").exists())
    }

    @Test
    fun unusableDestinationFails() {
        val root = tempDir()
        val blocked = File(root, "temproot/pyb110-61821")
        blocked.parentFile?.mkdirs()
        blocked.writeText("not a directory")
        val source = MapSource(mapOf("temproot/pyb110-61821/exp" to "BIN".toByteArray()))
        val result = TempRootAssets.stage(profile, source, blocked, chmod = { true })
        assertTrue("应当是 Failed，实际 " + result, result is TempRootStageResult.Failed)
    }

    @Test
    fun allZeroHelper() {
        assertTrue(TempRootAssets.isAllZero(ByteArray(0)))
        assertTrue(TempRootAssets.isAllZero(ByteArray(8)))
        assertFalse(TempRootAssets.isAllZero(byteArrayOf(0, 0, 1)))
    }

    @Test
    fun assetPathLayout() {
        assertEquals("temproot", TempRootAssets.ROOT_DIR)
        assertEquals("temproot/pyb110-61821", TempRootAssets.dirFor("pyb110-61821"))
        assertEquals(listOf("exp", "profile.json"), TempRootAssets.requiredFiles(profile))
    }
}
