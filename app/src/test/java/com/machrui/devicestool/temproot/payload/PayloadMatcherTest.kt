package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 匹配矩阵单测：设备命中 / 内核不符 / ABI 不符 / 无载荷。
 */
class PayloadMatcherTest {

    private fun indexOf(vararg names: String): PayloadIndex = PayloadLibrary.index(
        listOf(
            PayloadFixtures.dir(
                files = names.mapIndexed { index, name ->
                    PayloadFixtures.file(name, seed = index)
                },
            ),
        ),
    )

    @Test
    fun noPayloadWhenLibraryEmpty() {
        assertEquals(PayloadMatch.NoPayload, PayloadMatcher.match(PayloadLibrary.empty(), "6.6.57", "pixel7", "arm64-v8a"))
        assertEquals("NoPayload", PayloadMatcher.match(PayloadLibrary.empty(), "6.6.57", "pixel7", "arm64-v8a").code)
        assertNull(PayloadMatch.NoPayload.entryOrNull)
    }

    @Test
    fun matchedByAnyKernelHint() {
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        val match = PayloadMatcher.match(index, "6.1.2-whatever", "pixel7", "arm64-v8a")
        assertTrue(match is PayloadMatch.Matched)
        assertEquals("google_pixel7_any_b0d4", (match as PayloadMatch.Matched).entry.id)
        assertNotNull(match.entryOrNull)
    }

    @Test
    fun matchedByExactKernelVersion() {
        val index = indexOf("libksu_vivo_neon10pp_6657_a.so")
        assertTrue(PayloadMatcher.match(index, "6.6.57-android16-6-gabc", "neon10pp", "arm64-v8a") is PayloadMatch.Matched)
    }

    @Test
    fun prefersSpecificKernelHintOverAny() {
        val index = indexOf(
            "libksu_google_pixel7_any_b0d4.so",
            "libksu_google_pixel7_6657_a.so",
        )
        val match = PayloadMatcher.match(index, "6.6.57-android16-6-gabc", "pixel7", "arm64-v8a")
        assertTrue(match is PayloadMatch.Matched)
        assertEquals("google_pixel7_6657_a", (match as PayloadMatch.Matched).entry.id)
        assertEquals(2, match.candidates)
    }

    @Test
    fun kernelMismatchWhenNoHintFits() {
        val index = indexOf("libksu_vivo_neon10pp_6657_a.so")
        val match = PayloadMatcher.match(index, "6.7.1-android16-1-gabc", "neon10pp", "arm64-v8a")
        assertTrue(match is PayloadMatch.KernelMismatch)
        match as PayloadMatch.KernelMismatch
        assertEquals(listOf("6657"), match.expected)
        assertEquals("6.7.1-android16-1-gabc", match.actual)
        assertEquals(listOf("neon10pp"), match.devices)
        assertEquals("KernelMismatch", match.code)
    }

    @Test
    fun deviceMismatchWhenKernelIgnored() {
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        val match = PayloadMatcher.match(index, "6.6.57-android16-6-gabc", "pixel8", "arm64-v8a")
        assertTrue(match is PayloadMatch.DeviceMismatch)
        match as PayloadMatch.DeviceMismatch
        assertEquals(listOf("pixel7"), match.expected)
        assertEquals("pixel8", match.actual)
        assertEquals("DeviceMismatch", match.code)
    }

    @Test
    fun abiMismatchWhenDeviceIsNotArm64() {
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        val match = PayloadMatcher.match(index, "6.6.57", "pixel7", "x86_64")
        assertTrue(match is PayloadMatch.AbiMismatch)
        match as PayloadMatch.AbiMismatch
        assertEquals(listOf("arm64-v8a"), match.expected)
        assertEquals("x86_64", match.actual)
        assertEquals("AbiMismatch", match.code)
    }

    @Test
    fun abiMismatchTakesPrecedenceOverDeviceMismatch() {
        // 载荷只支持 arm64，设备 x86_64 + 机型也对不上 —— 结论必须先是 ABI（不是机型）
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        assertEquals(
            "AbiMismatch",
            PayloadMatcher.match(index, "6.6.57", "no-such-device", "x86").code,
        )
    }

    @Test
    fun deviceWildcardPayloadMatchesAnyDevice() {
        val index = indexOf("libksu_google_any_any_01.so")
        assertTrue(PayloadMatcher.match(index, "6.6.57", "pixel9", "arm64-v8a") is PayloadMatch.Matched)
    }

    @Test
    fun blankProductDeviceFallsBackToMismatch() {
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        val match = PayloadMatcher.match(index, "6.6.57", "", "arm64-v8a")
        assertTrue(match is PayloadMatch.DeviceMismatch)
        assertEquals("—", (match as PayloadMatch.DeviceMismatch).actual)
    }

    @Test
    fun deviceFactOverloadWorks() {
        val index = indexOf("libksu_google_pixel7_any_b0d4.so")
        val facts = com.machrui.devicestool.temproot.DeviceFacts(
            kernelRelease = "6.6.57-android16-6-gabc",
            productDevice = "pixel7",
            abi = "arm64-v8a",
        )
        assertTrue(PayloadMatcher.match(index, facts) is PayloadMatch.Matched)
    }
}
