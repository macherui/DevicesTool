package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多机型族注册表的匹配规则。
 *
 * 六个机型各一条（PYB110 / vermeer / PD2505 / prague / yili / violin），
 * 外加 jinghu / dijun 共用 xring 那一份内核、XRING 旧 build 判「已知不兼容」、
 * 页大小 / ABI 不符、以及「内核命中但机型不对」。
 */
class TempRootProfileTest {

    private val pyb110Kernel = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k"
    private val vermeerKernel = "5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987"
    private val pd2505Kernel = "6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k"
    private val pragueKernel = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k"
    private val xringKernel = "6.18.21-android17-5-g284297031c53-abogki553682993-4k"
    private val xringOldKernel = "6.18.21-android17-5-g284297031c53-abogki538445360-4k"

    private fun facts(
        kernel: String,
        device: String,
        pageSize: Int = 4096,
        abi: String = "arm64-v8a",
        platform: String = "sun",
    ) = DeviceFacts(
        kernelRelease = kernel,
        buildId = "BP2A.250705.008",
        productDevice = device,
        boardPlatform = platform,
        pageSize = pageSize,
        abi = abi,
    )

    private fun supported(facts: DeviceFacts): TempRootMatch.Supported {
        val match = TempRootProfiles.match(facts)
        assertTrue("应当命中，实际 " + match + "（code=" + match.code + "）", match is TempRootMatch.Supported)
        return match as TempRootMatch.Supported
    }

    // ---------------------------------------------------------------- 六个机型

    @Test
    fun pyb110MatchesImportPackFamily() {
        val hit = supported(facts(pyb110Kernel, "PYB110"))
        assertEquals("pyb110-61821", hit.entry.id)
        assertEquals(TempRootFamily.Pyb110, hit.entry.family)
        // v2.13 起 pyb110 的 exp（GPL-2.0-only）不再随 APK 内置，改为导入链路包
        assertEquals(TempRootPackaging.ExternalPack, hit.entry.packaging)
        assertTrue("pyb110 也需要导入链路包", hit.entry.needsPack)
        assertEquals(TempRootPackFormat.EXPLOIT, hit.entry.exploit)
        assertEquals(listOf("--mode=real_cred"), hit.entry.arguments)
        assertTrue(hit.entry.extras.contains("profile.json"))
        assertTrue("机型号也核对上了", hit.deviceConfirmed)
        assertEquals(TempRootChain.RealCred, hit.entry.chain)
        assertEquals(TempRootEntryDomain.Shell, hit.entry.domain)
        assertEquals(4096, hit.entry.pageSize)
        assertEquals(TempRootAbi.Arm64, hit.entry.abi)
    }

    @Test
    fun vermeerMatchesSourceOnlyFamily() {
        val hit = supported(facts(vermeerKernel, "vermeer"))
        assertEquals("vermeer-515178", hit.entry.id)
        assertEquals(TempRootFamily.Vermeer, hit.entry.family)
        assertEquals(TempRootPackaging.SourceOnly, hit.entry.packaging)
        assertTrue("仓库只有源码，不能有二进制", hit.entry.isSourceOnly)
        assertNull(hit.entry.exploit)
    }

    @Test
    fun pd2505MatchesSourceOnlyFamily() {
        val hit = supported(facts(pd2505Kernel, "PD2505"))
        assertEquals("pd2505-61258", hit.entry.id)
        assertEquals(TempRootFamily.Pd2505, hit.entry.family)
        assertTrue(hit.entry.isSourceOnly)
    }

    @Test
    fun pragueMatchesJanusFamily() {
        val hit = supported(facts(pragueKernel, "prague"))
        assertEquals("prague-61269", hit.entry.id)
        assertEquals(TempRootFamily.Prague, hit.entry.family)
        assertEquals(TempRootPackaging.ExternalPack, hit.entry.packaging)
        assertTrue("prague 需要导入链路包", hit.entry.needsPack)
        assertEquals("exploit", hit.entry.exploit)
        assertEquals("ksu.ko", hit.entry.module)
        assertEquals("ksud", hit.entry.ksud)
        assertEquals(TempRootChain.JanusKsu, hit.entry.chain)
    }

    @Test
    fun yiliSharesPragueKernel() {
        val hit = supported(facts(pragueKernel, "yili"))
        assertEquals("prague-61269", hit.entry.id)
        assertTrue(hit.deviceConfirmed)
        assertEquals(listOf("prague", "yili"), hit.entry.codenames)
    }

    @Test
    fun violinMatchesXringFamily() {
        val hit = supported(facts(xringKernel, "violin"))
        assertEquals("xring-61821", hit.entry.id)
        assertEquals(TempRootFamily.Xring, hit.entry.family)
        assertEquals(TempRootPackaging.ExternalPack, hit.entry.packaging)
        assertEquals(TempRootChain.XringKsu, hit.entry.chain)
        assertTrue(hit.deviceConfirmed)
    }

    @Test
    fun jinghuAndDijunShareTheSameXringKernel() {
        listOf("jinghu", "dijun").forEach { codename ->
            val hit = supported(facts(xringKernel, codename))
            assertEquals("xring-61821", hit.entry.id)
            assertTrue(codename + " 应当核对上", hit.deviceConfirmed)
        }
        assertEquals(listOf("violin", "jinghu", "dijun"), TempRootProfiles.byId("xring-61821")!!.codenames)
    }

    // ---------------------------------------------------------------- 已知不兼容

    @Test
    fun xringOldBuildIsKnownIncompatible() {
        val match = TempRootProfiles.match(facts(xringOldKernel, "violin"))
        assertTrue("应当是 KnownIncompatibleBuild，实际 " + match, match is TempRootMatch.KnownIncompatibleBuild)
        val incompatible = match as TempRootMatch.KnownIncompatibleBuild
        assertEquals(TempRootFamily.Xring, incompatible.family)
        assertEquals("命中规则带 * 前缀（后缀形态）", "*-abogki538445360-4k", incompatible.matched)
        assertTrue("说明里要提到符号表 / panic", incompatible.note.contains("panic"))
        assertEquals("KnownIncompatibleBuild", match.code)
    }

    // ---------------------------------------------------------------- 不匹配的各种原因

    @Test
    fun unknownKernelIsKernelMismatch() {
        val match = TempRootProfiles.match(facts("6.1.99-android14-11-gdeadbeef-ab12345678", "nuwa"))
        assertTrue(match is TempRootMatch.KernelMismatch)
        val mismatch = match as TempRootMatch.KernelMismatch
        assertEquals("6.1.99-android14-11-gdeadbeef-ab12345678", mismatch.actual)
        assertTrue("expected 要列出注册表里的内核", mismatch.expected.contains("*-abogki536749445-4k"))
        assertTrue(mismatch.expected.contains("*-abogki553682993-4k"))
        assertTrue(mismatch.expected.contains(pyb110Kernel))
    }

    @Test
    fun kernelHitWithOtherDeviceIsDeviceMismatch() {
        val match = TempRootProfiles.match(facts(pragueKernel, "nuwa"))
        assertTrue(match is TempRootMatch.DeviceMismatch)
        val mismatch = match as TempRootMatch.DeviceMismatch
        assertEquals(TempRootFamily.Prague, mismatch.family)
        assertEquals("nuwa", mismatch.actual)
        assertEquals(listOf("prague", "yili"), mismatch.expected)
    }

    @Test
    fun emptyDeviceStillMatchesOnKernelOnly() {
        val hit = supported(facts(pragueKernel, ""))
        assertEquals("prague-61269", hit.entry.id)
        assertFalse("设备没报机型时只算内核命中", hit.deviceConfirmed)
    }

    @Test
    fun emptyKernelIsEmptyKernel() {
        val match = TempRootProfiles.match(facts("   ", "prague"))
        assertEquals(TempRootMatch.EmptyKernel, match)
        assertEquals("EmptyKernel", match.code)
    }

    @Test
    fun pageSizeMismatchIsReported() {
        val match = TempRootProfiles.match(facts(pyb110Kernel, "PYB110", pageSize = 16384))
        assertTrue(match is TempRootMatch.PageSizeMismatch)
        val mismatch = match as TempRootMatch.PageSizeMismatch
        assertEquals(4096, mismatch.expected)
        assertEquals(16384, mismatch.actual)
    }

    @Test
    fun abiMismatchIsReported() {
        val arm = TempRootProfiles.match(facts(pyb110Kernel, "PYB110", abi = "armeabi-v7a"))
        assertTrue(arm is TempRootMatch.AbiMismatch)
        assertEquals("arm64", (arm as TempRootMatch.AbiMismatch).expected)
        assertEquals("armeabi-v7a", arm.actual)

        val x86 = TempRootProfiles.match(facts(pyb110Kernel, "PYB110", abi = "x86_64"))
        assertTrue(x86 is TempRootMatch.AbiMismatch)
    }

    @Test
    fun environmentChecksRunBeforeKernelMatch() {
        // 内核完全陌生 + 16 KiB 页：先报页大小（这才是根因）
        val match = TempRootProfiles.match(facts("9.9.9-unknown", "who", pageSize = 16384))
        assertTrue(match is TempRootMatch.PageSizeMismatch)
    }

    @Test
    fun kernelSuffixMustMatchExactly() {
        // 后缀差一个字符就不能命中（预编译二进制是按 build 精确适配的）
        val almost = "6.12.69-android16-6-g586bfab1b9c5-abogki536749446-4k"
        assertTrue(TempRootProfiles.match(facts(almost, "prague")) is TempRootMatch.KernelMismatch)
        // 只有后缀、没有前缀的「内核」也不算命中
        assertTrue(
            TempRootProfiles.match(facts("-abogki536749445-4k", "prague")) is TempRootMatch.KernelMismatch,
        )
    }

    // ---------------------------------------------------------------- 注册表本身

    @Test
    fun registryCoversFiveFamiliesAndKeepsReleasesVerbatim() {
        assertEquals(
            listOf(
                TempRootFamily.Pyb110,
                TempRootFamily.Vermeer,
                TempRootFamily.Pd2505,
                TempRootFamily.Prague,
                TempRootFamily.Xring,
            ),
            TempRootProfiles.all.map { it.family },
        )
        assertEquals(
            listOf(
                pyb110Kernel,
                vermeerKernel,
                pd2505Kernel,
                "*-abogki536749445-4k",
                "*-abogki553682993-4k",
            ),
            TempRootProfiles.kernelDisplays,
        )
        assertEquals(0, TempRootProfiles.all.count { it.packaging == TempRootPackaging.Builtin })
        assertEquals(3, TempRootProfiles.all.count { it.packaging == TempRootPackaging.ExternalPack })
        assertEquals(2, TempRootProfiles.all.count { it.packaging == TempRootPackaging.SourceOnly })
        assertEquals("pyb110-61821", TempRootProfiles.byId("pyb110-61821")?.id)
        assertNull(TempRootProfiles.byId("nope"))
        assertEquals("prague-61269", TempRootProfiles.byFamily(TempRootFamily.Prague)?.id)
    }

    @Test
    fun everyEntryDeclaresAUsableBinaryList() {
        TempRootProfiles.all.forEach { entry ->
            assertTrue(entry.id + " 说明为空", entry.notes.isNotBlank())
            assertTrue(entry.id + " 没有机型", entry.devices.isNotEmpty())
            if (entry.isSourceOnly) {
                assertNull(entry.id + " 不应有二进制", entry.exploit)
            } else {
                assertTrue(entry.id + " 没有入口二进制", !entry.exploit.isNullOrBlank())
            }
            if (entry.needsPack) {
                assertEquals(TempRootPackFormat.EXPLOIT, entry.exploit)
                // 只有 KSU 系链路要 ksu.ko + ksud；RealCred（pyb110）要的是 profile.json。
                if (entry.module != null || entry.ksud != null) {
                    assertTrue(entry.binaries.contains(TempRootPackFormat.MODULE))
                    assertTrue(entry.binaries.contains(TempRootPackFormat.KSUD))
                } else {
                    assertTrue(entry.binaries.contains("profile.json"))
                }
            }
        }
    }
}
