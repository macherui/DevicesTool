package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 载荷库索引单测：索引、去重、把导入包与载荷库目录**合并**。
 */
class PayloadLibraryTest {

    private val pixel7 = "libksu_google_pixel7_any_b0d4.so"
    private val vivoNeon = "libksu_vivo_neon10pp_6657_a.so"

    @Test
    fun indexEmptyWhenNoDirs() {
        val index = PayloadLibrary.index(emptyList())
        assertTrue(index.isEmpty)
        assertEquals(0, index.size)
        assertEquals(0, index.duplicates)
    }

    @Test
    fun indexParsesNameAndElfTogether() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(
                        PayloadFixtures.file(pixel7),
                        PayloadFixtures.file(vivoNeon, seed = 7),
                    ),
                    manifest = mapOf(vivoNeon to PayloadManifestEntry(cve = "CVE-2026-98260")),
                ),
            ),
        )
        assertEquals(2, index.size)
        val vivo = index.find("vivo_neon10pp_6657_a")
        assertNotNull(vivo)
        assertEquals("vivo", vivo!!.vendor)
        assertEquals("neon10pp", vivo.device)
        assertEquals("6657", vivo.kernelHint)
        assertEquals("CVE-2026-98260", vivo.cve)
        assertEquals("arm64-v8a", vivo.abi)
        assertEquals(PayloadKind.PreloadSharedObject, vivo.kind)
        assertEquals(PayloadLaunch.DEFAULT_PRELOAD_COMMAND, vivo.command)
        assertEquals(2048L, vivo.size)
        assertEquals(64, vivo.sha256.length)
        assertEquals(PayloadSourceKind.LibraryDir, vivo.source.kind)
        // 来源标签来自扫描时给的目录名（PayloadDir.label），不是 PayloadSourceKind.label
        assertEquals("载荷库目录 / " + vivoNeon, vivo.source.display)
    }

    @Test
    fun indexSortsDeterministically() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(
                        PayloadFixtures.file(vivoNeon),
                        PayloadFixtures.file(pixel7),
                    ),
                ),
            ),
        )
        // google 在 vivo 前（按 vendor 排）
        assertEquals(listOf("google", "vivo"), index.entries.map { it.vendor })
    }

    @Test
    fun executablePayloadGetsExecCommand() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(
                        // 3 段：vendor=libdfroot / device=xiaomi / hint=any（hint 必须在第 3 段）
                        PayloadFixtures.file("libdfroot_xiaomi_any.so", type = PayloadFixtures.ET_EXEC),
                    ),
                ),
            ),
        )
        val entry = index.entries.single()
        assertEquals(PayloadKind.Executable, entry.kind)
        assertEquals(PayloadLaunch.DEFAULT_EXEC_COMMAND, entry.command)
        assertTrue(entry.sha256.isNotBlank())
    }

    @Test
    fun duplicateSameNameSameContentIsDropped() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(label = "载荷库目录", files = listOf(PayloadFixtures.file(pixel7))),
                PayloadFixtures.dir(
                    label = "导入包 · pack-a",
                    kind = PayloadSourceKind.ImportedPack,
                    files = listOf(PayloadFixtures.file(pixel7)),
                ),
            ),
        )
        assertEquals(1, index.size)
        assertEquals(1, index.duplicates)
        // 先扫到的来源优先
        assertEquals(PayloadSourceKind.LibraryDir, index.entries.single().source.kind)
    }

    @Test
    fun duplicateSameNameDifferentContentKeepsBoth() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(files = listOf(PayloadFixtures.file(pixel7, seed = 0))),
                PayloadFixtures.dir(
                    label = "导入包 · pack-b",
                    kind = PayloadSourceKind.ImportedPack,
                    files = listOf(PayloadFixtures.file(pixel7, seed = 3)),
                ),
            ),
        )
        assertEquals(2, index.size)
        assertEquals(listOf("google_pixel7_any_b0d4", "google_pixel7_any_b0d4#2"), index.entries.map { it.id })
        assertEquals(2, index.entries.map { it.sha256 }.distinct().size)
    }

    @Test
    fun rejectsNonPayloadFilesAndNonElf() {
        val index = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(
                        // 清单 / 校验和这类保留文件是被「跳过」而不是被拒绝的，所以这里用一个普通文件名
                        PayloadFile("notes.txt", ByteArray(64)),
                        PayloadFile("libksu_google_pixel7_any_b0d4.so", ByteArray(64) { 0x41 }),
                        PayloadFixtures.file(pixel7),
                    ),
                ),
            ),
        )
        assertEquals(1, index.size)
        assertTrue(index.rejections.any { it.fileName == "notes.txt" })
        assertTrue(index.rejections.any { it.fileName == "libksu_google_pixel7_any_b0d4.so" })
    }

    @Test
    fun mergeCombinesLibraryAndImportedPack() {
        val fromLibrary = PayloadLibrary.index(
            listOf(PayloadFixtures.dir(files = listOf(PayloadFixtures.file(pixel7)))),
        )
        val fromPack = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    label = "导入包 · vivo",
                    kind = PayloadSourceKind.ImportedPack,
                    files = listOf(PayloadFixtures.file(vivoNeon)),
                ),
            ),
        )
        val merged = PayloadLibrary.merge(fromLibrary, fromPack)
        assertEquals(2, merged.size)
        assertEquals(
            listOf(PayloadSourceKind.LibraryDir, PayloadSourceKind.ImportedPack),
            merged.entries.map { it.source.kind },
        )
    }

    @Test
    fun mergeDeduplicatesTheSameEntryTwice() {
        val one = PayloadLibrary.index(
            listOf(PayloadFixtures.dir(files = listOf(PayloadFixtures.file(pixel7)))),
        )
        val merged = PayloadLibrary.merge(one, one)
        assertEquals(1, merged.size)
        assertEquals(1, merged.duplicates)
    }

    @Test
    fun inspectElfReadsTypeAndMachine() {
        assertEquals(
            PayloadKind.PreloadSharedObject,
            PayloadLibrary.inspectElf(PayloadFixtures.elf(type = PayloadFixtures.ET_DYN))!!.kind,
        )
        assertEquals(
            PayloadKind.Executable,
            PayloadLibrary.inspectElf(PayloadFixtures.elf(type = PayloadFixtures.ET_EXEC))!!.kind,
        )
        assertEquals(
            "x86_64",
            PayloadLibrary.inspectElf(PayloadFixtures.elf(machine = PayloadFixtures.X86_64))!!.abi,
        )
        assertEquals(
            "armeabi-v7a",
            PayloadLibrary.inspectElf(PayloadFixtures.elf(machine = PayloadFixtures.ARM))!!.abi,
        )
        assertEquals(null, PayloadLibrary.inspectElf(ByteArray(8)))
        assertEquals(null, PayloadLibrary.inspectElf(ByteArray(64)))
    }

    @Test
    fun abiNormalisation() {
        assertEquals("arm64-v8a", PayloadAbi.normalize("arm64"))
        assertEquals("arm64-v8a", PayloadAbi.normalize("AARCH64"))
        assertEquals("armeabi-v7a", PayloadAbi.normalize("armeabi"))
        assertTrue(PayloadAbi.accepts("arm64-v8a", "arm64"))
        assertTrue(PayloadAbi.accepts("arm64", "arm64-v8a"))
        assertEquals(false, PayloadAbi.accepts("x86_64", "arm64-v8a"))
    }

    @Test
    fun sha256MatchesKnownValue() {
        // "abc" 的 sha256
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            PayloadLibrary.sha256("abc".toByteArray()),
        )
    }
}
