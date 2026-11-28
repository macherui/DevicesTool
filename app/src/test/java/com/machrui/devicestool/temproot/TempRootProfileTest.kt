package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TempRootProfileTest {

    private val pyb110 = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    @Test
    fun knownKernelWithDeviceIsSupported() {
        val match = TempRootProfiles.match(pyb110)
        assertTrue("应当命中 pyb110-61821，实际 " + match, match is TempRootMatch.Supported)
        val supported = match as TempRootMatch.Supported
        assertEquals("pyb110-61821", supported.profile.id)
        assertTrue("机型号也核对上了", supported.deviceConfirmed)
        assertEquals(TempRootChain.RealCred, supported.profile.chain)
        assertEquals("exp", supported.profile.binary)
        assertEquals(listOf("--mode=real_cred"), supported.profile.arguments)
        assertTrue(supported.profile.extras.contains("profile.json"))
    }

    @Test
    fun kernelHitWithOtherDeviceIsRejected() {
        val match = TempRootProfiles.match(pyb110.copy(productDevice = "OP5D3E"))
        assertTrue(match is TempRootMatch.Unsupported)
        val unsupported = match as TempRootMatch.Unsupported
        assertEquals(TempRootUnsupportedReason.DeviceMismatch, unsupported.reason)
        assertEquals("pyb110-61821", unsupported.candidate?.id)
    }

    @Test
    fun emptyDeviceStillMatchesOnKernelOnly() {
        val match = TempRootProfiles.match(pyb110.copy(productDevice = ""))
        assertTrue(match is TempRootMatch.Supported)
        assertFalse((match as TempRootMatch.Supported).deviceConfirmed)
    }

    @Test
    fun unknownKernelIsUnsupported() {
        val match = TempRootProfiles.match(pyb110.copy(kernelRelease = "6.1.99-android14-11-gdeadbeef-ab12345678"))
        assertTrue(match is TempRootMatch.Unsupported)
        assertEquals(
            TempRootUnsupportedReason.UnknownKernel,
            (match as TempRootMatch.Unsupported).reason,
        )
        assertNull(match.candidate)
    }

    @Test
    fun emptyKernelIsUnsupported() {
        val match = TempRootProfiles.match(pyb110.copy(kernelRelease = "   "))
        assertEquals(
            TempRootUnsupportedReason.EmptyKernel,
            (match as TempRootMatch.Unsupported).reason,
        )
    }

    @Test
    fun knownKernelWithoutPackagedBinaryIsUnsupported() {
        val match = TempRootProfiles.match(
            pyb110.copy(
                kernelRelease = "5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987",
                productDevice = "vermeer",
                boardPlatform = "taro",
            ),
        )
        assertTrue(match is TempRootMatch.Unsupported)
        val unsupported = match as TempRootMatch.Unsupported
        assertEquals(TempRootUnsupportedReason.NoPackagedBinary, unsupported.reason)
        assertEquals("vermeer-515178", unsupported.candidate?.id)
        assertNull("这条链路没有二进制，不能被当成可执行", unsupported.candidate?.binary)
    }

    @Test
    fun pd2505ProfileHasNoBinary() {
        val match = TempRootProfiles.match(
            pyb110.copy(
                kernelRelease = "6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k",
                productDevice = "PD2505",
            ),
        )
        assertEquals(
            TempRootUnsupportedReason.NoPackagedBinary,
            (match as TempRootMatch.Unsupported).reason,
        )
    }

    @Test
    fun nonFourKiloPageIsUnsupported() {
        val match = TempRootProfiles.match(pyb110.copy(pageSize = 16384))
        assertEquals(
            TempRootUnsupportedReason.UnsupportedPageSize,
            (match as TempRootMatch.Unsupported).reason,
        )
    }

    @Test
    fun nonArm64IsUnsupported() {
        val match = TempRootProfiles.match(pyb110.copy(abi = "armeabi-v7a"))
        assertEquals(
            TempRootUnsupportedReason.UnsupportedAbi,
            (match as TempRootMatch.Unsupported).reason,
        )
    }

    @Test
    fun environmentChecksRunBeforeKernelMatch() {
        val match = TempRootProfiles.match(pyb110.copy(pageSize = 2048))
        assertEquals(
            TempRootUnsupportedReason.UnsupportedPageSize,
            (match as TempRootMatch.Unsupported).reason,
        )
    }

    @Test
    fun profileTableKeepsRepoReleasesVerbatim() {
        val releases = TempRootProfiles.all.map { it.kernelRelease }.toSet()
        assertEquals(
            setOf(
                "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
                "5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987",
                "6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k",
            ),
            releases,
        )
        assertEquals(1, TempRootProfiles.all.count { !it.binary.isNullOrBlank() })
        assertEquals("pyb110-61821", TempRootProfiles.byId("pyb110-61821")?.id)
        assertNull(TempRootProfiles.byId("nope"))
    }
}
