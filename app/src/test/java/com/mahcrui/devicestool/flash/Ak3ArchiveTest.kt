package com.mahcrui.devicestool.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * AK3 压缩包处理的纯函数单测（不需要设备 / 不需要 Robolectric）：
 * zip 解压、zip slip 路径校验、必需文件校验、脚本 DEVICE 解析。
 */
class Ak3ArchiveTest {

    @get:Rule
    val temp = TemporaryFolder()

    // —— 路径校验 ——

    @Test
    fun sanitize_keepsNormalPaths() {
        assertEquals("anykernel.sh", Ak3Archive.sanitizeEntryName("anykernel.sh"))
        assertEquals("META-INF/com/google/android/update-binary", Ak3Archive.sanitizeEntryName("META-INF/com/google/android/update-binary"))
        // Windows 打出来的包用反斜杠，归一化成 /（这不是越界）
        assertEquals("tools/ak3-core.sh", Ak3Archive.sanitizeEntryName("tools\\ak3-core.sh"))
        // 前导 ./ 与重复斜杠归一化
        assertEquals("anykernel.sh", Ak3Archive.sanitizeEntryName("./anykernel.sh"))
        assertEquals("tools/ak3-core.sh", Ak3Archive.sanitizeEntryName("tools//ak3-core.sh"))
    }

    @Test
    fun sanitize_rejectsTraversal() {
        assertNull(Ak3Archive.sanitizeEntryName("../evil.sh"))
        assertNull(Ak3Archive.sanitizeEntryName("a/../../b"))
        assertNull(Ak3Archive.sanitizeEntryName("tools/../../etc/passwd"))
        assertNull(Ak3Archive.sanitizeEntryName("/etc/passwd"))
        assertNull(Ak3Archive.sanitizeEntryName("C:/Windows/system32/drivers/etc/hosts"))
        assertNull(Ak3Archive.sanitizeEntryName(".."))
        assertNull(Ak3Archive.sanitizeEntryName(""))
    }

    // —— 解压 + 校验 ——

    @Test
    fun extractAndValidate_acceptsRealAk3Layout() {
        val zip = zipOf(
            "anykernel.sh" to "#!/sbin/sh\nDEVICE=fuxi\nkernel.string=TestKernel\n",
            "Image" to "fake-kernel-payload",
            "tools/ak3-core.sh" to "echo core",
            "META-INF/com/google/android/update-binary" to "#!/sbin/sh\n",
        )
        val dest = temp.newFolder("extract")

        Ak3Archive.extract(zip, dest)
        assertTrue(File(dest, "anykernel.sh").isFile)
        assertTrue(File(dest, "Image").isFile)
        assertTrue(File(dest, "tools/ak3-core.sh").isFile)

        val layout = Ak3Archive.validate(dest)
        assertEquals("anykernel.sh", layout.script.name)
        assertEquals("Image", layout.kernelImage.name)
        assertEquals(dest.canonicalPath, layout.workDir.canonicalPath)
    }

    @Test
    fun extract_rejectsZipSlipAndWritesNothingOutside() {
        val zip = zipOf("../evil.sh" to "pwned")
        val dest = temp.newFolder("slip")
        try {
            Ak3Archive.extract(zip, dest)
            fail("zip slip 条目必须被拒绝")
        } catch (e: Ak3Exception) {
            assertEquals(Ak3Failure.ZipSlip, e.failure)
        }
        // 父目录里不能出现被写出来的文件
        assertFalse(File(dest.parentFile, "evil.sh").exists())
    }

    @Test
    fun validate_reportsMissingAnykernelScript() {
        val dir = temp.newFolder("no-script")
        File(dir, "Image").writeText("payload")
        try {
            Ak3Archive.validate(dir)
            fail("缺少 anykernel.sh 必须报错")
        } catch (e: Ak3Exception) {
            assertEquals(Ak3Failure.MissingFile, e.failure)
            assertTrue(e.message!!.contains("anykernel.sh"))
        }
    }

    @Test
    fun validate_reportsMissingKernelImage() {
        val dir = temp.newFolder("no-image")
        File(dir, "anykernel.sh").writeText("#!/sbin/sh\n")
        File(dir, "tools").mkdirs()
        try {
            Ak3Archive.validate(dir)
            fail("缺少内核镜像必须报错")
        } catch (e: Ak3Exception) {
            assertEquals(Ak3Failure.MissingFile, e.failure)
            assertTrue(e.message!!.contains("内核镜像"))
        }
    }

    @Test
    fun validate_acceptsCompressedKernelNames() {
        for (name in listOf("Image.gz", "zImage", "Image.gz-dtb")) {
            val dir = temp.newFolder("kernel-" + name.replace('.', '_'))
            File(dir, "anykernel.sh").writeText("#!/sbin/sh\n")
            File(dir, name).writeText("payload")
            val layout = Ak3Archive.validate(dir)
            assertEquals(name, layout.kernelImage.name)
        }
    }

    @Test
    fun extract_reportsCorruptArchiveAsExtractFailed() {
        val broken = File(temp.newFolder("broken"), "not-a-zip.zip")
        broken.writeText("this is not a zip")
        try {
            Ak3Archive.extract(broken, temp.newFolder("broken-dest"))
            fail("非 zip 必须报错")
        } catch (e: Ak3Exception) {
            assertEquals(Ak3Failure.ExtractFailed, e.failure)
        }
    }

    // —— anykernel.sh 的 DEVICE 解析 ——

    @Test
    fun parseDevices_readsSingleAndMultipleDeclarations() {
        val script = """
            #!/sbin/sh
            # DEVICE=commented
            DEVICE=fuxi
            kernel.string=Pipa Kernel
        """.trimIndent()
        assertEquals(listOf("fuxi"), Ak3Archive.parseDeclaredDevices(script))

        val multi = """
            DEVICE="pipa, ishtar"
            DEVICE = nuwa
        """.trimIndent()
        assertEquals(listOf("pipa", "ishtar", "nuwa"), Ak3Archive.parseDeclaredDevices(multi))
    }

    @Test
    fun parseDevices_returnsEmptyWhenNotDeclared() {
        val script = "#!/sbin/sh\nkernel.string=No device check\n"
        assertTrue(Ak3Archive.parseDeclaredDevices(script).isEmpty())
    }

    @Test
    fun findScript_fallsBackToNestedDirectory() {
        val dir = temp.newFolder("nested")
        val inner = File(dir, "ak3")
        inner.mkdirs()
        File(inner, "anykernel.sh").writeText("#!/sbin/sh\n")
        File(inner, "Image").writeText("payload")
        val layout = Ak3Archive.validate(dir)
        assertNotNull(layout.script)
        assertEquals(inner.canonicalPath, layout.workDir.canonicalPath)
    }

    /** 造一个 zip：按 name to content 写条目（name 可以故意写 ../ 用来测 zip slip）。 */
    private fun zipOf(vararg entries: Pair<String, String>): File {
        val file = File(temp.newFolder("zips-" + System.nanoTime()), "ak3.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }
}
