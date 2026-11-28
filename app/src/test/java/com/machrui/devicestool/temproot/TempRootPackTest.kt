package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 链路包的**格式、校验与解包**（纯 JVM：zip 用 java.util.zip，假 zip 全部现场生成）。
 *
 * 覆盖需求里点名的每一类失败：结构缺失、非 ELF、路径穿越、超限、SHA256 不符、符号链接，
 * 以及「pack.json 字段缺失容忍」。
 */
class TempRootPackTest {

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-pack").toFile().also { it.deleteOnExit() }

    /** 造一个 ELF64 / AArch64 的假二进制（头 20 字节是真的，后面填非零内容）。 */
    private fun elfBytes(size: Int = 512, machine: Int = 0xB7, elfClass: Int = 2): ByteArray {
        val bytes = ByteArray(size)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = elfClass.toByte()
        bytes[5] = 1
        bytes[6] = 1
        bytes[18] = (machine and 0xFF).toByte()
        bytes[19] = ((machine shr 8) and 0xFF).toByte()
        for (index in 64 until size) bytes[index] = (index % 251).toByte()
        return bytes
    }

    private val goodManifest = """{"family":"prague","devices":["prague","yili"],"kernelSuffix":"-abogki536749445-4k","pageSize":4096,"abi":"arm64","entry":"shell","label":"JANUS-KSU · KernelSU","builtAt":"2026-11-28T12:00:00Z"}"""

    /** 造 zip（保持写入顺序）。 */
    private fun zip(file: File, entries: List<Pair<String, ByteArray>>): File {
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun sha256(bytes: ByteArray): String = TempRootPack.sha256(bytes.inputStream())

    private fun sums(vararg pairs: Pair<String, ByteArray>): ByteArray =
        pairs.joinToString("\n") { (name, bytes) -> sha256(bytes) + "  " + name }.toByteArray()

    private fun pack(entries: List<Pair<String, ByteArray>>): File = zip(File(tempDir(), "pack.dtpack"), entries)

    private fun rejected(archive: File): TempRootPackIssue {
        val result = TempRootPack.inspect(archive)
        assertTrue("应当被拒绝，实际 " + result, result is TempRootPackInspection.Rejected)
        return (result as TempRootPackInspection.Rejected).issue
    }

    // ------------------------------------------------------------------ 正常包

    @Test
    fun inspectAcceptsWellFormedPack() {
        val exploit = elfBytes()
        val module = "KO".toByteArray()
        val ksud = "KSUD".toByteArray()
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to exploit,
                "ksu.ko" to module,
                "ksud" to ksud,
                "SHA256SUMS" to sums(
                    "exploit" to exploit,
                    "ksu.ko" to module,
                    "ksud" to ksud,
                ),
            ),
        )
        val result = TempRootPack.inspect(archive)
        assertTrue("应当通过，实际 " + result, result is TempRootPackInspection.Ok)
        val ok = result as TempRootPackInspection.Ok
        assertEquals(TempRootFamily.Prague, ok.spec.family)
        assertEquals(listOf("prague", "yili"), ok.spec.devices)
        assertEquals("-abogki536749445-4k", ok.spec.kernelSuffix)
        assertEquals(TempRootEntryDomain.Shell, ok.spec.entry)
        assertEquals("JANUS-KSU · KernelSU", ok.spec.label)
        assertEquals("2026-11-28T12:00:00Z", ok.spec.builtAt)
        assertTrue(ok.info.hasModule)
        assertTrue(ok.info.hasKsud)
        assertTrue(ok.info.hasSums)
        assertEquals(sha256(exploit), ok.info.exploitSha256)
        assertEquals(64, ok.info.exploitSha256.length)
    }

    @Test
    fun inspectAcceptsPackWithoutOptionalFiles() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
            ),
        )
        val result = TempRootPack.inspect(archive)
        assertTrue(result is TempRootPackInspection.Ok)
        val ok = result as TempRootPackInspection.Ok
        assertFalse("缺省时页面要提示「需自备 ksud/.ko」", ok.info.hasModule)
        assertFalse(ok.info.hasKsud)
        assertFalse(ok.info.hasSums)
    }

    // ------------------------------------------------------------------ 结构缺失

    @Test
    fun notAnArchiveIsRejected() {
        val file = File(tempDir(), "not-a-pack.zip")
        file.writeText("this is definitely not a zip file")
        assertEquals(TempRootPackIssue.NotAnArchive, rejected(file))
    }

    @Test
    fun missingFileIsIoError() {
        val missing = File(tempDir(), "nope.dtpack")
        assertEquals(TempRootPackIssue.IoError, rejected(missing))
    }

    @Test
    fun missingManifestIsRejected() {
        val archive = pack(listOf("exploit" to elfBytes()))
        assertEquals(TempRootPackIssue.ManifestMissing, rejected(archive))
    }

    @Test
    fun missingExploitIsRejected() {
        val archive = pack(listOf("pack.json" to goodManifest.toByteArray()))
        assertEquals(TempRootPackIssue.ExploitMissing, rejected(archive))
    }

    @Test
    fun unreadableManifestIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to "not json at all".toByteArray(),
                "exploit" to elfBytes(),
            ),
        )
        assertEquals(TempRootPackIssue.ManifestUnreadable, rejected(archive))
    }

    @Test
    fun unknownFamilyIsRejected() {
        val manifest = """{"family":"nuwa","kernelSuffix":"-abogki536749445-4k"}"""
        val archive = pack(
            listOf("pack.json" to manifest.toByteArray(), "exploit" to elfBytes()),
        )
        assertEquals(TempRootPackIssue.UnknownFamily, rejected(archive))
    }

    // ------------------------------------------------------------------ ELF

    @Test
    fun nonElfExploitIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to "#!/bin/sh\necho hi\n".toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.ExploitNotElf, rejected(archive))
    }

    @Test
    fun elf32ExploitIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(elfClass = 1),
            ),
        )
        assertEquals(TempRootPackIssue.ExploitNotElf64, rejected(archive))
    }

    @Test
    fun x86ExploitIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(machine = 0x3E),
            ),
        )
        assertEquals(TempRootPackIssue.ExploitNotAarch64, rejected(archive))
    }

    @Test
    fun checkElfCoversEveryBranch() {
        assertEquals(TempRootElf.NotElf, TempRootPack.checkElf(ByteArray(0)))
        assertEquals(TempRootElf.NotElf, TempRootPack.checkElf(ByteArray(64)))
        assertEquals(TempRootElf.Aarch64, TempRootPack.checkElf(elfBytes()))
        assertEquals(TempRootElf.NotElf64, TempRootPack.checkElf(elfBytes(elfClass = 1)))
        assertEquals(TempRootElf.OtherMachine, TempRootPack.checkElf(elfBytes(machine = 0x3E)))
    }

    // ------------------------------------------------------------------ 路径穿越 / 非法条目

    @Test
    fun pathTraversalNameIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
                "../evil.sh" to "x".toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.PathTraversal, rejected(archive))
    }

    @Test
    fun absolutePathIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
                "/system/bin/sh" to "x".toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.PathTraversal, rejected(archive))
    }

    @Test
    fun subdirectoryIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
                "lib/exploit" to elfBytes(),
            ),
        )
        assertEquals(TempRootPackIssue.UnexpectedFile, rejected(archive))
    }

    @Test
    fun unexpectedFileIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
                "README.md" to "hello".toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.UnexpectedFile, rejected(archive))
    }

    @Test
    fun symlinkEntryIsRejected() {
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to elfBytes(),
            ),
        )
        markAsSymlink(archive, "exploit")
        assertEquals(TempRootPackIssue.SymlinkRejected, rejected(archive))
    }

    @Test
    fun isSafeNameRejectsTraversal() {
        assertTrue(TempRootPack.isSafeName("exploit"))
        assertTrue(TempRootPack.isSafeName("ksu.ko"))
        assertTrue(TempRootPack.isSafeName("SHA256SUMS"))
        assertFalse(TempRootPack.isSafeName(".."))
        assertFalse(TempRootPack.isSafeName("../exploit"))
        assertFalse(TempRootPack.isSafeName("/exploit"))
        assertFalse(TempRootPack.isSafeName("lib/exploit"))
        assertFalse(TempRootPack.isSafeName("c:\\exploit"))
        assertFalse(TempRootPack.isSafeName(""))
    }

    // ------------------------------------------------------------------ 超限

    @Test
    fun oversizeArchiveIsRejected() {
        val huge = File(tempDir(), "huge.dtpack")
        RandomAccessFile(huge, "rw").use { raf -> raf.setLength(TempRootPackFormat.MAX_ARCHIVE_BYTES + 1) }
        assertEquals(TempRootPackIssue.TooLarge, rejected(huge))
    }

    @Test
    fun tooManyEntriesIsRejected() {
        val entries = (1..20).map { index -> "junk" + index to "x".toByteArray() }
        val archive = pack(entries)
        assertEquals(TempRootPackIssue.TooManyEntries, rejected(archive))
    }

    // ------------------------------------------------------------------ SHA256SUMS

    @Test
    fun checksumMismatchIsRejected() {
        val exploit = elfBytes()
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to exploit,
                // 故意写一个别的哈希
                "SHA256SUMS" to ("0".repeat(64) + "  exploit\n").toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.ChecksumMismatch, rejected(archive))
    }

    @Test
    fun checksumMissingFileIsRejected() {
        val exploit = elfBytes()
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to exploit,
                "SHA256SUMS" to (sha256(exploit) + "  exploit\n" + "0".repeat(64) + "  ghost.ko\n").toByteArray(),
            ),
        )
        assertEquals(TempRootPackIssue.ChecksumMissingFile, rejected(archive))
    }

    @Test
    fun parseSumsUnderstandsSha256sumFormat() {
        val hash = "a".repeat(64)
        val text = "# comment\n" + hash + "  exploit\n" + hash.uppercase() + " *ksud\n" + "short  bad\n"
        val sums = TempRootPack.parseSums(text)
        assertEquals(hash, sums["exploit"])
        assertEquals("小写归一化", hash, sums["ksud"])
        assertEquals("非法行要丢弃", 2, sums.size)
    }

    // ------------------------------------------------------------------ pack.json 缺字段容忍

    @Test
    fun parseSpecToleratesMissingOptionalFields() {
        val parsed = TempRootPack.parseSpec("""{"family":"prague","kernelSuffix":"-abogki536749445-4k"}""")
        assertTrue(parsed is TempRootSpecParse.Ok)
        val spec = (parsed as TempRootSpecParse.Ok).spec
        assertEquals(TempRootFamily.Prague, spec.family)
        assertEquals("缺省 = 该族全部机型", listOf("prague", "yili"), spec.devices)
        assertEquals(4096, spec.pageSize)
        assertEquals("arm64", spec.abi)
        assertEquals(TempRootEntryDomain.Shell, spec.entry)
        assertEquals("缺省 = 该族展示名", TempRootProfiles.byFamily(TempRootFamily.Prague)!!.label, spec.label)
    }

    @Test
    fun parseSpecIgnoresUnknownFields() {
        val json = """{"family":"xring","kernelSuffix":"-abogki553682993-4k","builtAt":"2026-11-01","ksudVariant":"sukisu","futureField":{"a":1},"devices":["violin"]}"""
        val parsed = TempRootPack.parseSpec(json)
        assertTrue(parsed is TempRootSpecParse.Ok)
        val spec = (parsed as TempRootSpecParse.Ok).spec
        assertEquals(TempRootFamily.Xring, spec.family)
        assertEquals(listOf("violin"), spec.devices)
        assertEquals("2026-11-01", spec.builtAt)
        assertEquals("sukisu", spec.ksudVariant)
    }

    @Test
    fun parseSpecRejectsBadFields() {
        fun issue(json: String): TempRootPackIssue {
            val parsed = TempRootPack.parseSpec(json)
            assertTrue("应当失败：" + json, parsed is TempRootSpecParse.Failed)
            return (parsed as TempRootSpecParse.Failed).issue
        }
        assertEquals(TempRootPackIssue.ManifestUnreadable, issue("[1,2,3]"))
        assertEquals(
            TempRootPackIssue.ManifestInvalid,
            issue("""{"kernelSuffix":"-abogki536749445-4k"}"""),
        )
        assertEquals(
            TempRootPackIssue.UnknownFamily,
            issue("""{"family":"nuwa","kernelSuffix":"-abogki536749445-4k"}"""),
        )
        assertEquals(
            TempRootPackIssue.KernelSuffixInvalid,
            issue("""{"family":"prague","kernelSuffix":"abogki"}"""),
        )
        assertEquals(
            TempRootPackIssue.PageSizeUnsupported,
            issue("""{"family":"prague","kernelSuffix":"-abogki536749445-4k","pageSize":16384}"""),
        )
        assertEquals(
            TempRootPackIssue.AbiUnsupported,
            issue("""{"family":"prague","kernelSuffix":"-abogki536749445-4k","abi":"x86_64"}"""),
        )
        assertEquals(
            TempRootPackIssue.EntryDomainUnsupported,
            issue("""{"family":"prague","kernelSuffix":"-abogki536749445-4k","entry":"app"}"""),
        )
    }

    // ------------------------------------------------------------------ 解包

    @Test
    fun extractWritesFilesAndChmods() {
        val exploit = elfBytes()
        val ksud = "KSUD".toByteArray()
        val archive = pack(
            listOf(
                "pack.json" to goodManifest.toByteArray(),
                "exploit" to exploit,
                "ksud" to ksud,
            ),
        )
        val parsed = TempRootPack.parseSpec(goodManifest) as TempRootSpecParse.Ok
        val dest = File(tempDir(), "packs/prague")
        val chmodDirs = mutableListOf<String>()
        val chmodFiles = mutableListOf<String>()
        val result = TempRootPack.extract(
            archive = archive,
            spec = parsed.spec,
            destDir = dest,
            chmodDir = { chmodDirs += it.name },
            chmodFile = { chmodFiles += it.name },
        )
        assertTrue("应当成功，实际 " + result, result is TempRootPackExtraction.Ok)
        val ok = result as TempRootPackExtraction.Ok
        assertEquals(listOf("prague"), chmodDirs)
        assertEquals("只有入口与 ksud 要可执行位", listOf("exploit", "ksud"), chmodFiles)
        assertTrue(File(dest, "exploit").isFile)
        assertEquals(sha256(exploit), ok.exploitSha256)
        assertTrue(ok.hasKsud)
        assertFalse(ok.hasModule)
    }

    @Test
    fun extractReplacesStaleFiles() {
        val dest = File(tempDir(), "packs/prague")
        dest.mkdirs()
        File(dest, "stale.bin").writeText("old")
        val parsed = TempRootPack.parseSpec(goodManifest) as TempRootSpecParse.Ok
        TempRootPack.extract(
            archive = pack(
                listOf(
                    "pack.json" to goodManifest.toByteArray(),
                    "exploit" to elfBytes(),
                ),
            ),
            spec = parsed.spec,
            destDir = dest,
        )
        assertFalse("上一次导入的残留文件必须清掉", File(dest, "stale.bin").exists())
        assertTrue(File(dest, "exploit").isFile)
    }

    @Test
    fun extractWithoutExploitIsRejected() {
        val parsed = TempRootPack.parseSpec(goodManifest) as TempRootSpecParse.Ok
        val result = TempRootPack.extract(
            archive = pack(listOf("pack.json" to goodManifest.toByteArray())),
            spec = parsed.spec,
            destDir = File(tempDir(), "packs/prague"),
        )
        assertTrue(result is TempRootPackExtraction.Rejected)
        assertEquals(TempRootPackIssue.ExploitMissing, (result as TempRootPackExtraction.Rejected).issue)
    }

    @Test
    fun deleteInstalledRemovesFiles() {
        val packRoot = tempDir()
        val dir = File(packRoot, "prague")
        dir.mkdirs()
        File(dir, "exploit").writeText("x")
        assertTrue(TempRootPack.deleteInstalled(packRoot, "prague"))
        assertFalse(dir.exists())
        assertNotNull(packRoot)
    }

    // ------------------------------------------------------------------ 中央目录（符号链接）辅助

    /**
     * 把 zip 里某个条目的 external attributes 改成 unix 的符号链接（S_IFLNK = 0xA000）。
     *
     * java.util.zip 不提供设置该字段的 API，但它就在中央目录记录的第 38 字节处，
     * 而长度字段不变 → 原地改写是安全的。
     */
    private fun markAsSymlink(archive: File, entryName: String) {
        val bytes = archive.readBytes()
        var eocd = -1
        for (index in bytes.size - 22 downTo 0) {
            if (readU32(bytes, index) == 0x06054b50L) {
                eocd = index
                break
            }
        }
        assertTrue("找不到 EOCD", eocd >= 0)
        val cdOffset = readU32(bytes, eocd + 16).toInt()
        val cdSize = readU32(bytes, eocd + 12).toInt()
        var cursor = cdOffset
        var patched = false
        while (cursor < cdOffset + cdSize) {
            if (readU32(bytes, cursor) != 0x02014b50L) break
            val nameLength = readU16(bytes, cursor + 28)
            val extraLength = readU16(bytes, cursor + 30)
            val commentLength = readU16(bytes, cursor + 32)
            val name = String(bytes, cursor + 46, nameLength, Charsets.UTF_8)
            if (name == entryName) {
                // 0xA1FF0000 → mode = 0xA1FF（S_IFLNK | 0777）
                writeU32(bytes, cursor + 38, 0xA1FF0000L)
                patched = true
            }
            cursor += 46 + nameLength + extraLength + commentLength
        }
        assertTrue("没找到条目 " + entryName, patched)
        archive.writeBytes(bytes)
    }

    private fun readU16(buffer: ByteArray, offset: Int): Int =
        (buffer[offset].toInt() and 0xFF) or ((buffer[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32(buffer: ByteArray, offset: Int): Long =
        (buffer[offset].toLong() and 0xFF) or
            ((buffer[offset + 1].toLong() and 0xFF) shl 8) or
            ((buffer[offset + 2].toLong() and 0xFF) shl 16) or
            ((buffer[offset + 3].toLong() and 0xFF) shl 24)

    private fun writeU32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
