package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 导入清单的持久化、删除、以及「当前设备能不能跑」的合成结论与**运行前复核**。
 *
 * 全部纯 JVM：清单用 [TempRootMemoryPackStore]（等价于 SharedPreferences 的键值语义），
 * 文件用临时目录。
 */
class TempRootPacksTest {

    private fun tempDir(): File =
        Files.createTempDirectory("temproot-packs").toFile().also { it.deleteOnExit() }

    private fun manifest(
        family: String = "prague",
        label: String = "JANUS-KSU · KernelSU",
        sha256: String = "a".repeat(64),
        kernelSuffix: String = "-abogki536749445-4k",
        hasModule: Boolean = true,
        hasKsud: Boolean = true,
        importedAt: Long = 1_700_000_000_000L,
    ) = TempRootPackManifest(
        family = family,
        label = label,
        sizeBytes = 2_600_000L,
        archiveBytes = 2_500_000L,
        importedAt = importedAt,
        sha256 = sha256,
        devices = listOf("prague", "yili"),
        kernelSuffix = kernelSuffix,
        pageSize = 4096,
        abi = "arm64",
        entry = "shell",
        builtAt = "2026-11-28T12:00:00Z",
        ksudVariant = "kernelsu",
        hasModule = hasModule,
        hasKsud = hasKsud,
        sourceName = "janus.dtpack",
    )

    private val prague = TempRootProfiles.byFamily(TempRootFamily.Prague)!!
    private val xring = TempRootProfiles.byFamily(TempRootFamily.Xring)!!
    private val pyb110 = TempRootProfiles.byFamily(TempRootFamily.Pyb110)!!
    private val vermeer = TempRootProfiles.byFamily(TempRootFamily.Vermeer)!!

    // ------------------------------------------------------------------ 清单持久化

    @Test
    fun encodeDecodeRoundTrip() {
        val encoded = TempRootPacks.encode(manifest())
        val decoded = TempRootPacks.decode(encoded)
        assertEquals("编码后应当能原样解出来", manifest(), decoded)
        assertTrue("清单是 JSON 对象", encoded.startsWith("{"))
    }

    @Test
    fun decodeToleratesMissingFields() {
        val decoded = TempRootPacks.decode("""{"family":"xring"}""")
        assertEquals("xring", decoded?.family)
        assertEquals(0L, decoded?.sizeBytes)
        assertEquals(TempRootProfiles.REQUIRED_PAGE_SIZE, decoded?.pageSize)
        assertEquals("arm64", decoded?.abi)
        assertEquals("shell", decoded?.entry)
        assertFalse(decoded!!.hasModule)
        assertEquals(emptyList<String>(), decoded.devices)
    }

    @Test
    fun decodeRejectsBrokenEntries() {
        assertNull(TempRootPacks.decode("{not json"))
        assertNull(TempRootPacks.decode("[]"))
        assertNull("没有 family 就不是一条合法清单", TempRootPacks.decode("""{"label":"x"}"""))
        assertNull(TempRootPacks.decode("""{"family":""}"""))
    }

    @Test
    fun putFindListAndRemove() {
        val store = TempRootMemoryPackStore()
        val packs = TempRootPacks(store)
        assertEquals(emptyList<TempRootPackManifest>(), packs.list())
        assertNull(packs.find("prague"))

        packs.put(manifest())
        packs.put(manifest(family = "xring", label = "XRING-KSU", kernelSuffix = "-abogki553682993-4k"))
        assertEquals(listOf("prague", "xring"), packs.list().map { it.family })
        assertEquals("JANUS-KSU · KernelSU", packs.find("prague")?.label)
        assertEquals(TempRootPacks.PREFIX + "prague", TempRootPacks.key("prague"))
        assertEquals(2, store.snapshot.size)

        assertTrue(packs.remove("prague"))
        assertFalse("重复删除返回 false", packs.remove("prague"))
        assertEquals(listOf("xring"), packs.list().map { it.family })
    }

    @Test
    fun listSkipsBrokenEntries() {
        val store = TempRootMemoryPackStore(
            mapOf(
                TempRootPacks.key("prague") to TempRootPacks.encode(manifest()),
                TempRootPacks.key("broken") to "not json",
                "unrelated.key" to "whatever",
            ),
        )
        assertEquals(listOf("prague"), TempRootPacks(store).list().map { it.family })
    }

    @Test
    fun pruneRemovesUnknownFamilies() {
        val store = TempRootMemoryPackStore(
            mapOf(
                TempRootPacks.key("prague") to TempRootPacks.encode(manifest()),
                TempRootPacks.key("nuwa") to TempRootPacks.encode(manifest(family = "nuwa")),
            ),
        )
        val removed = TempRootPacks(store).prune()
        assertEquals(listOf("nuwa"), removed)
        assertEquals(listOf("prague"), TempRootPacks(store).list().map { it.family })
    }

    // ------------------------------------------------------------------ 能否直接跑

    @Test
    fun readinessForPyb110NeedsImportedPack() {
        // v2.13 起 pyb110 也不再内置：没有导入包时与 prague / xring 一样是「需导入」。
        val readiness = TempRootPacks.readiness(pyb110, emptyList())
        assertTrue(readiness is TempRootReadiness.NeedsPack)
        assertEquals(pyb110.id, (readiness as TempRootReadiness.NeedsPack).entry.id)
        assertFalse(readiness.isReady)
    }

    @Test
    fun readinessForPyb110WithImportedPack() {
        val imported = manifest(
            family = "pyb110",
            label = "RealCred · OnePlus PYB110",
            kernelSuffix = "-ab16353812-4k",
            hasModule = false,
            hasKsud = false,
        )
        val readiness = TempRootPacks.readiness(pyb110, listOf(imported))
        assertTrue(readiness is TempRootReadiness.Ready)
        val ready = readiness as TempRootReadiness.Ready
        assertEquals(TempRootChainSource.Imported(imported), ready.source)
        assertTrue(ready.isReady)
        assertFalse("RealCred 不需要 ksu.ko / ksud，缺了不该提示「需自备」", imported.missingKsuFiles)
    }

    @Test
    fun readinessNeedsImportedPack() {
        val readiness = TempRootPacks.readiness(prague, emptyList())
        assertTrue(readiness is TempRootReadiness.NeedsPack)
        assertEquals(prague.id, (readiness as TempRootReadiness.NeedsPack).entry.id)
        assertFalse(readiness.isReady)
    }

    @Test
    fun readinessWithImportedPack() {
        val imported = manifest()
        val readiness = TempRootPacks.readiness(prague, listOf(imported))
        assertTrue(readiness is TempRootReadiness.Ready)
        val ready = readiness as TempRootReadiness.Ready
        assertEquals(TempRootChainSource.Imported(imported), ready.source)
        assertEquals("prague", ready.source.label)
        assertTrue(ready.source.display.contains("已导入"))
    }

    @Test
    fun readinessForSourceOnlyFamily() {
        val readiness = TempRootPacks.readiness(vermeer, emptyList())
        assertTrue(readiness is TempRootReadiness.SourceOnly)
        assertFalse(readiness.isReady)
    }

    @Test
    fun readinessIgnoresPackOfAnotherFamily() {
        val readiness = TempRootPacks.readiness(prague, listOf(manifest(family = "xring")))
        assertTrue("别的族的包不能顶替", readiness is TempRootReadiness.NeedsPack)
    }

    @Test
    fun manifestFlagsMissingKsuFiles() {
        assertFalse(manifest().missingKsuFiles)
        assertTrue(manifest(hasKsud = false).missingKsuFiles)
        assertTrue(manifest(hasModule = false).missingKsuFiles)
        // RealCred（pyb110）两个都不需要：不提示「需自备」。
        assertFalse(
            manifest(family = "pyb110", kernelSuffix = "-ab16353812-4k", hasModule = false, hasKsud = false)
                .missingKsuFiles,
        )
    }

    @Test
    fun verifyRejectsPyb110PackWithoutProfileJson() {
        val packRoot = stagedPack(family = "pyb110", module = false, ksud = false)
        // sha256 必须先对上：否则复核会先卡在 ChecksumMismatch，到不了「缺 profile.json」那一步。
        val sha = TempRootPack.sha256(File(File(packRoot, "pyb110"), "exploit"))
        val outcome = TempRootPackVerify.verify(
            entry = pyb110,
            manifest = manifest(
                family = "pyb110",
                sha256 = sha,
                kernelSuffix = "-ab16353812-4k",
                hasModule = false,
                hasKsud = false,
            ),
            packRoot = packRoot,
            kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        )
        assertEquals(
            TempRootPackIssue.ExtraMissing,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyAcceptsPyb110PackWithProfileJson() {
        val packRoot = stagedPack(family = "pyb110", module = false, ksud = false)
        File(File(packRoot, "pyb110"), "profile.json").writeText("{}")
        val sha = TempRootPack.sha256(File(File(packRoot, "pyb110"), "exploit"))
        val outcome = TempRootPackVerify.verify(
            entry = pyb110,
            manifest = manifest(
                family = "pyb110",
                sha256 = sha,
                kernelSuffix = "-ab16353812-4k",
                hasModule = false,
                hasKsud = false,
            ),
            packRoot = packRoot,
            kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        )
        assertTrue("应当通过，实际 " + outcome, outcome is TempRootPackVerify.Outcome.Ok)
        val ok = outcome as TempRootPackVerify.Outcome.Ok
        assertEquals("exploit", ok.exploit.name)
        assertEquals(listOf("profile.json"), ok.extras.map { it.name })
    }

    // ------------------------------------------------------------------ 运行前复核

    private fun stagedPack(
        family: String = "prague",
        exploitName: String = "exploit",
        content: String = "ELF-PAYLOAD",
        module: Boolean = true,
        ksud: Boolean = true,
    ): File {
        val packRoot = File(tempDir(), "packs")
        val dir = File(packRoot, family)
        dir.mkdirs()
        File(dir, exploitName).writeText(content)
        if (module) File(dir, "ksu.ko").writeText("KO")
        if (ksud) File(dir, "ksud").writeText("KSUD")
        return packRoot
    }

    @Test
    fun verifyAcceptsConsistentPack() {
        val packRoot = stagedPack()
        val entry = prague
        val sha = TempRootPack.sha256(File(File(packRoot, "prague"), "exploit"))
        val outcome = TempRootPackVerify.verify(
            entry = entry,
            manifest = manifest(sha256 = sha),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertTrue("应当通过，实际 " + outcome, outcome is TempRootPackVerify.Outcome.Ok)
        val ok = outcome as TempRootPackVerify.Outcome.Ok
        assertEquals("exploit", ok.exploit.name)
        assertEquals("ksu.ko", ok.module?.name)
        assertEquals("ksud", ok.ksud?.name)
    }

    @Test
    fun verifyWithoutOptionalKsuFilesStillOk() {
        val packRoot = stagedPack(module = false, ksud = false)
        val sha = TempRootPack.sha256(File(File(packRoot, "prague"), "exploit"))
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(sha256 = sha, hasModule = false, hasKsud = false),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertTrue(outcome is TempRootPackVerify.Outcome.Ok)
        val ok = outcome as TempRootPackVerify.Outcome.Ok
        assertNull(ok.module)
        assertNull(ok.ksud)
    }

    @Test
    fun verifyRejectsFamilyMismatch() {
        val outcome = TempRootPackVerify.verify(
            entry = xring,
            manifest = manifest(),
            packRoot = stagedPack(),
            kernelRelease = "6.18.21-android17-5-g284297031c53-abogki553682993-4k",
        )
        assertEquals(
            TempRootPackIssue.ManifestInvalid,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyRejectsKernelSuffixMismatch() {
        val packRoot = stagedPack()
        val sha = TempRootPack.sha256(File(File(packRoot, "prague"), "exploit"))
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(sha256 = sha),
            packRoot = packRoot,
            // 系统升级到另一个 build：包立刻作废
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki999999999-4k",
        )
        assertEquals(
            TempRootPackIssue.KernelSuffixInvalid,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyRejectsMissingDirectory() {
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(),
            packRoot = File(tempDir(), "packs"),
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertEquals(
            TempRootPackIssue.ManifestMissing,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyRejectsMissingExploit() {
        val packRoot = stagedPack()
        File(File(packRoot, "prague"), "exploit").delete()
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertEquals(
            TempRootPackIssue.ExploitMissing,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyRejectsChangedExploit() {
        val packRoot = stagedPack(content = "REPLACED")
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(sha256 = "b".repeat(64)),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertEquals(
            TempRootPackIssue.ChecksumMismatch,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyRejectsPageSizeMismatch() {
        val packRoot = stagedPack()
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest().copy(pageSize = 16384, sha256 = ""),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertEquals(
            TempRootPackIssue.PageSizeUnsupported,
            (outcome as TempRootPackVerify.Outcome.Rejected).issue,
        )
    }

    @Test
    fun verifyWithoutRecordedShaSkipsHashing() {
        val packRoot = stagedPack()
        val outcome = TempRootPackVerify.verify(
            entry = prague,
            manifest = manifest(sha256 = ""),
            packRoot = packRoot,
            kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        )
        assertTrue("没有 sha256 记录时不校验哈希（但仍校验存在性）", outcome is TempRootPackVerify.Outcome.Ok)
    }
}
