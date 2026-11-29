package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 载荷包（`.dtpack`）单测：清单校验、路径穿越、非 ELF、SHA256SUMS、解包。
 */
class PayloadPackTest {

    private val pixel7 = "libksu_google_pixel7_any_b0d4.so"
    private val vivoNeon = "libksu_vivo_neon10pp_6657_a.so"

    private fun tempArchive(bytes: ByteArray): File {
        val file = Files.createTempFile("payload-pack-", ".dtpack").toFile()
        file.writeBytes(bytes)
        file.deleteOnExit()
        return file
    }

    private fun nicePack(extra: List<Pair<String, ByteArray>> = emptyList()): File = tempArchive(
        PayloadFixtures.zip(
            listOf(
                PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                    PayloadFixtures.item(pixel7, cve = "CVE-2026-98260"),
                    PayloadFixtures.item(vivoNeon),
                ).toByteArray(),
                pixel7 to PayloadFixtures.elf(seed = 1),
                vivoNeon to PayloadFixtures.elf(seed = 2),
            ) + extra,
        ),
    )

    @Test
    fun inspectAcceptsWellFormedPack() {
        val inspection = PayloadPack.inspect(nicePack())
        assertTrue(inspection is PayloadPackInspection.Ok)
        val spec = (inspection as PayloadPackInspection.Ok).spec
        assertEquals(2, spec.items.size)
        assertEquals("CVE-2026-98260", spec.items.first { it.file == pixel7 }.cve)
        assertTrue(spec.totalBytes > 0)
        assertTrue(spec.packId.isNotBlank())
    }

    @Test
    fun inspectRejectsNonArchive() {
        val inspection = PayloadPack.inspect(tempArchive("not a zip".toByteArray()))
        assertEquals(
            PayloadPackIssue.NotAnArchive,
            (inspection as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsMissingManifest() {
        val archive = tempArchive(
            PayloadFixtures.zip(listOf(pixel7 to PayloadFixtures.elf())),
        )
        assertEquals(
            PayloadPackIssue.ManifestMissing,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsUnknownSchema() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item(pixel7),
                        schema = "someone-else/9",
                    ).toByteArray(),
                    pixel7 to PayloadFixtures.elf(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.UnknownSchema,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsEmptyList() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest().toByteArray(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.NoPayloads,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsPathTraversal() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item("../evil.so"),
                    ).toByteArray(),
                    "../evil.so" to PayloadFixtures.elf(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.PathTraversal,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsUnknownFile() {
        val archive = nicePack(extra = listOf("sneaky.txt" to "hi".toByteArray()))
        assertEquals(
            PayloadPackIssue.UnknownFile,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsListedFileMissing() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item(pixel7),
                    ).toByteArray(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.ListedFileMissing,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsBadFileName() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item("payload.so"),
                    ).toByteArray(),
                    "payload.so" to PayloadFixtures.elf(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.BadFileName,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun inspectRejectsNonElfPayload() {
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item(pixel7),
                    ).toByteArray(),
                    pixel7 to "definitely not an elf".toByteArray(),
                ),
            ),
        )
        assertEquals(
            PayloadPackIssue.NotElf,
            (PayloadPack.inspect(archive) as PayloadPackInspection.Rejected).issue,
        )
    }

    @Test
    fun extractWritesFilesAndManifest() {
        val archive = nicePack()
        val spec = (PayloadPack.inspect(archive) as PayloadPackInspection.Ok).spec
        val dest = Files.createTempDirectory("payload-extract-").toFile()
        val result = PayloadPack.extract(archive, spec, dest)
        assertTrue(result is PayloadPackExtract.Ok)
        val ok = result as PayloadPackExtract.Ok
        assertEquals(2, ok.files.size)
        assertTrue(File(dest, pixel7).isFile)
        assertTrue(File(dest, PayloadPackFormat.MANIFEST).isFile)
        assertEquals(4096L, ok.totalBytes)
    }

    @Test
    fun extractReplacesExistingDirectory() {
        val archive = nicePack()
        val spec = (PayloadPack.inspect(archive) as PayloadPackInspection.Ok).spec
        val dest = Files.createTempDirectory("payload-replace-").toFile()
        File(dest, "stale.so").writeBytes(ByteArray(8))
        val result = PayloadPack.extract(archive, spec, dest)
        assertTrue(result is PayloadPackExtract.Ok)
        assertTrue("旧文件必须被清掉", !File(dest, "stale.so").exists())
    }

    @Test
    fun extractRejectsChecksumMismatch() {
        val wrong = "0".repeat(64)
        val archive = tempArchive(
            PayloadFixtures.zip(
                listOf(
                    PayloadPackFormat.MANIFEST to PayloadFixtures.manifest(
                        PayloadFixtures.item(pixel7),
                    ).toByteArray(),
                    pixel7 to PayloadFixtures.elf(),
                    "SHA256SUMS" to (wrong + "  " + pixel7 + "\n").toByteArray(),
                ),
            ),
        )
        val spec = (PayloadPack.inspect(archive) as PayloadPackInspection.Ok).spec
        assertNotNull(spec.checksumOf(pixel7))
        val dest = Files.createTempDirectory("payload-sums-").toFile()
        val result = PayloadPack.extract(archive, spec, dest)
        assertEquals(
            PayloadPackIssue.ChecksumMismatch,
            (result as PayloadPackExtract.Failed).issue,
        )
    }

    @Test
    fun packIdIsSlugOfLabel() {
        val archive = nicePack()
        val spec = (PayloadPack.inspect(archive) as PayloadPackInspection.Ok).spec
        assertEquals("单测载荷包", spec.label)
        // 中文 label 归一化后全是 `-`，会被裁掉 → 回落到压缩包名
        assertTrue(spec.packId.isNotBlank())
        assertTrue(spec.packId.none { it.isWhitespace() })
    }
}
