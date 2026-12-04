package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **内置 + 导入的合并去重**（[PayloadLibrary.withBuiltin]）。
 *
 * 规则与「同一目录内的去重」完全一致，只是顺序变成「内置在前」：
 *  - 同 id 同 sha256 → 只留一条，留下的是**内置**那条（source=builtin）；
 *  - 同 id 不同 sha256 → 两条都留，后者 id 追加 `#2`（不静默合并，否则运行前复核会失去意义）；
 *  - 页面的「内置 N 个 / 导入 M 个」由 [PayloadIndex.builtinCount] / [PayloadIndex.importedCount] 给。
 */
class PayloadBuiltinMergeTest {

    private fun entry(
        file: String,
        sha: String = "a".repeat(64),
        kind: PayloadSourceKind = PayloadSourceKind.Builtin,
        size: Long = 2048L,
    ): PayloadEntry {
        val parsed = PayloadName.parse(file) as PayloadNameResult.Ok
        return PayloadEntry(
            id = parsed.id,
            vendor = parsed.vendor,
            device = parsed.device,
            kernelHint = parsed.hint.token,
            cve = "",
            abi = PayloadAbi.DEFAULT,
            size = size,
            sha256 = sha,
            source = PayloadSource(
                kind = kind,
                label = if (kind == PayloadSourceKind.Builtin) PayloadBuiltin.SOURCE_LABEL else "pack · test",
                fileName = file,
            ),
            tag = parsed.tag,
            kind = PayloadKind.PreloadSharedObject,
            command = PayloadLaunch.DEFAULT_PRELOAD_COMMAND,
        )
    }

    private fun builtinOf(vararg files: String): BuiltinPayloads =
        BuiltinPayloads(entries = files.map { entry(it) }, declaredCount = files.size, totalBytes = files.size * 2048L)

    private fun importedOf(vararg files: String): PayloadIndex = PayloadLibrary.index(
        listOf(
            PayloadDir(
                kind = PayloadSourceKind.ImportedPack,
                label = "pack · test",
                files = files.map { PayloadFile(it, PayloadFixtures.elf(size = 2048, seed = 7)) },
            ),
        ),
    )

    @Test
    fun identicalImportIsDedupedAndStaysBuiltin() {
        val builtin = builtinOf("libksu_google_pixel7_any_b0d4.so")
        // 导入一份「同 id 同 sha256」的副本
        val copy = entry(
            "libksu_google_pixel7_any_b0d4.so",
            sha = builtin.entries.single().sha256,
            kind = PayloadSourceKind.ImportedPack,
        )
        val imported = PayloadIndex(entries = listOf(copy))
        val merged = PayloadLibrary.withBuiltin(builtin, imported)
        assertEquals(1, merged.size)
        assertEquals(PayloadSourceKind.Builtin, merged.entries.single().source.kind)
        assertEquals(1, merged.builtinCount)
        assertEquals(0, merged.importedCount)
        assertEquals(1, merged.duplicates)
    }

    @Test
    fun sameIdDifferentContentKeepsBoth() {
        val builtin = builtinOf("libksu_google_pixel7_any_b0d4.so")
        val other = entry(
            "libksu_google_pixel7_any_b0d4.so",
            sha = "b".repeat(64),
            kind = PayloadSourceKind.ImportedPack,
        )
        val merged = PayloadLibrary.withBuiltin(builtin, PayloadIndex(entries = listOf(other)))
        assertEquals(2, merged.size)
        assertEquals(setOf("google_pixel7_any_b0d4", "google_pixel7_any_b0d4#2"), merged.entries.map { it.id }.toSet())
        assertEquals(1, merged.builtinCount)
        assertEquals(1, merged.importedCount)
    }

    @Test
    fun builtinAndImportedAreCountedSeparately() {
        val builtin = builtinOf(
            "libksu_google_pixel7_any_b0d4.so",
            "libksu_vivo_iqoo13_6630_a.so",
        )
        val imported = importedOf("libksu_samsung_dm1q_any_1a2b.so")
        val merged = PayloadLibrary.withBuiltin(builtin, imported)
        assertEquals(3, merged.size)
        assertEquals(2, merged.builtinCount)
        assertEquals(1, merged.importedCount)
        assertEquals(2, merged.builtinEntries().size)
        assertEquals(1, merged.importedEntries().size)
        // 顺序：厂商 → 机型 → 内核提示 → id（内置与导入一起排，页面才稳定）
        assertEquals(sortedByName(merged.entries), merged.entries)
    }

    private fun sortedByName(entries: List<PayloadEntry>): List<PayloadEntry> =
        entries.sortedWith(PayloadLibrary.ENTRY_ORDER)

    @Test
    fun emptyBuiltinKeepsImportedIndexUntouched() {
        val imported = importedOf("libksu_samsung_dm1q_any_1a2b.so")
        val merged = PayloadLibrary.withBuiltin(PayloadBuiltin.empty(), imported)
        assertEquals(imported, merged)
    }

    @Test
    fun emptyImportedIndexStillHasBuiltins() {
        val builtin = builtinOf("libksu_google_pixel7_any_b0d4.so")
        val merged = PayloadLibrary.withBuiltin(builtin, PayloadLibrary.empty())
        assertEquals(1, merged.size)
        assertEquals(1, merged.builtinCount)
        assertEquals(0, merged.importedCount)
        assertTrue(merged.rejections.isEmpty())
    }

    /** 内置清单里的坏条目也要跟着进索引（页面「未纳入索引」那一栏要显示得出来）。 */
    @Test
    fun builtinRejectionsAreCarriedIntoTheIndex() {
        val rejection = PayloadRejection(
            fileName = "libksu_broken.so",
            sourceLabel = PayloadBuiltin.SOURCE_LABEL,
            issue = PayloadNameIssue.TooFewSegments,
        )
        val builtin = BuiltinPayloads(
            entries = listOf(entry("libksu_google_pixel7_any_b0d4.so")),
            rejections = listOf(rejection),
            declaredCount = 2,
        )
        val merged = PayloadLibrary.withBuiltin(builtin, PayloadLibrary.empty())
        assertEquals(1, merged.size)
        assertEquals(1, merged.rejections.size)
        assertEquals("libksu_broken.so", merged.rejections.single().fileName)
        assertEquals(PayloadBuiltin.SOURCE_LABEL, merged.rejections.single().sourceLabel)
    }
}
