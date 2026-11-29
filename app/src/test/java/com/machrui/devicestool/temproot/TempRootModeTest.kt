package com.machrui.devicestool.temproot

import com.machrui.devicestool.temproot.payload.PayloadLibrary
import com.machrui.devicestool.temproot.payload.PayloadMatcher
import com.machrui.devicestool.temproot.payload.PayloadFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模式可用性判定单测：root 有 / 无、Android 版本、Shizuku 状态、载荷库空不空。
 *
 * 这张矩阵就是工作台顶部选择器的「禁用 + 说明原因」逻辑，逐格钉死。
 */
class TempRootModeTest {

    private fun inputs(
        root: Boolean = false,
        sdk: Int = 34,
        shizuku: ShizukuStatus = ShizukuStatus.NotInstalled,
        payloads: Int = 0,
    ): ModeInputs = ModeInputs(
        rootAvailable = root,
        sdkInt = sdk,
        shizuku = shizuku,
        payloadCount = payloads,
    )

    // ---------------------------------------------------------------- Root

    @Test
    fun rootEnabledWhenSuAvailable() {
        val availability = TempRootModes.availability(TempRootMode.Root, inputs(root = true))
        assertTrue(availability.isEnabled)
        assertEquals(ModeBlocker.None, availability.blocker)
    }

    @Test
    fun rootDisabledWithoutRoot() {
        val availability = TempRootModes.availability(TempRootMode.Root, inputs(root = false))
        assertFalse(availability.isEnabled)
        assertEquals(ModeBlocker.NoRoot, availability.blocker)
    }

    // ---------------------------------------------------------------- 无线调试

    @Test
    fun wirelessEnabledFromAndroid11() {
        assertTrue(
            TempRootModes.availability(TempRootMode.Wireless, inputs(sdk = 30)).isEnabled,
        )
        assertTrue(
            TempRootModes.availability(TempRootMode.Wireless, inputs(sdk = 35)).isEnabled,
        )
    }

    @Test
    fun wirelessDisabledBelowAndroid11() {
        val availability = TempRootModes.availability(TempRootMode.Wireless, inputs(sdk = 29))
        assertFalse(availability.isEnabled)
        assertEquals(ModeBlocker.AndroidTooOld, availability.blocker)
        assertEquals("API 29 < 30", availability.detail)
    }

    @Test
    fun wirelessDisabledWhenSdkUnknown() {
        val availability = TempRootModes.availability(TempRootMode.Wireless, inputs(sdk = -1))
        assertFalse(availability.isEnabled)
        assertEquals(ModeBlocker.AndroidTooOld, availability.blocker)
    }

    // ---------------------------------------------------------------- Shizuku

    @Test
    fun shizukuEnabledWhenAuthorized() {
        val availability = TempRootModes.availability(
            TempRootMode.Shizuku,
            inputs(shizuku = ShizukuStatus.Authorized),
        )
        assertTrue(availability.isEnabled)
    }

    @Test
    fun shizukuBlockersMapToStatus() {
        assertEquals(
            ModeBlocker.ShizukuNotInstalled,
            TempRootModes.availability(TempRootMode.Shizuku, inputs(shizuku = ShizukuStatus.NotInstalled)).blocker,
        )
        assertEquals(
            ModeBlocker.ShizukuNotRunning,
            TempRootModes.availability(TempRootMode.Shizuku, inputs(shizuku = ShizukuStatus.NotRunning)).blocker,
        )
        assertEquals(
            ModeBlocker.ShizukuDenied,
            TempRootModes.availability(TempRootMode.Shizuku, inputs(shizuku = ShizukuStatus.PermissionDenied)).blocker,
        )
    }

    // ---------------------------------------------------------------- 外部载荷包

    @Test
    fun payloadModeDisabledWhenLibraryEmpty() {
        val availability = TempRootModes.availability(
            TempRootMode.ExternalPayload,
            inputs(root = true, payloads = 0),
        )
        assertFalse(availability.isEnabled)
        assertEquals(ModeBlocker.PayloadLibraryEmpty, availability.blocker)
    }

    @Test
    fun payloadModeDisabledWithoutExecutionIdentity() {
        val availability = TempRootModes.availability(
            TempRootMode.ExternalPayload,
            inputs(root = false, sdk = 29, shizuku = ShizukuStatus.NotInstalled, payloads = 3),
        )
        assertFalse(availability.isEnabled)
        assertEquals(ModeBlocker.NoExecutionIdentity, availability.blocker)
    }

    @Test
    fun payloadModeEnabledWithEachIdentity() {
        assertTrue(
            TempRootModes.availability(
                TempRootMode.ExternalPayload,
                inputs(root = true, payloads = 3),
            ).isEnabled,
        )
        assertTrue(
            TempRootModes.availability(
                TempRootMode.ExternalPayload,
                inputs(shizuku = ShizukuStatus.Authorized, payloads = 3),
            ).isEnabled,
        )
        // 无线调试**不算**载荷的可执行身份（没有 stdin 管道搬不动 .so）
        assertEquals(
            ModeBlocker.NoExecutionIdentity,
            TempRootModes.availability(
                TempRootMode.ExternalPayload,
                inputs(sdk = 34, payloads = 3),
            ).blocker,
        )
    }

    // ---------------------------------------------------------------- 汇总 / 默认

    @Test
    fun allReturnsFourModesInFixedOrder() {
        val all = TempRootModes.all(inputs(root = true))
        assertEquals(
            listOf(
                TempRootMode.Root,
                TempRootMode.Wireless,
                TempRootMode.Shizuku,
                TempRootMode.ExternalPayload,
            ),
            all.map { it.mode },
        )
    }

    @Test
    fun defaultModePrefersRoot() {
        assertEquals(
            TempRootMode.Root,
            TempRootModes.defaultMode(inputs(root = true, shizuku = ShizukuStatus.Authorized)),
        )
    }

    @Test
    fun defaultModeFallsBackToShizuku() {
        assertEquals(
            TempRootMode.Shizuku,
            TempRootModes.defaultMode(inputs(root = false, shizuku = ShizukuStatus.Authorized)),
        )
    }

    @Test
    fun defaultModeFallsBackToWireless() {
        assertEquals(
            TempRootMode.Wireless,
            TempRootModes.defaultMode(inputs(root = false, sdk = 34)),
        )
    }

    @Test
    fun defaultModeFallsBackToRootWhenNothingUsable() {
        assertEquals(
            TempRootMode.Root,
            TempRootModes.defaultMode(inputs(root = false, sdk = 29, payloads = 0)),
        )
    }

    @Test
    fun modeIdsRoundTrip() {
        TempRootMode.entries.forEach { mode ->
            assertEquals(mode, TempRootMode.fromId(mode.id))
        }
        assertNull(TempRootMode.fromId("nope"))
        assertEquals(ExecutionChannel.Root, TempRootMode.Root.executionChannel)
        assertEquals(ExecutionChannel.Shizuku, TempRootMode.Shizuku.executionChannel)
        assertNull(TempRootMode.Wireless.executionChannel)
        assertNull(TempRootMode.ExternalPayload.executionChannel)
    }

    // ---------------------------------------------------------------- 前置条件

    private val matchedFacts = DeviceFacts(
        kernelRelease = "6.6.57-android16-6-gdf8d34cadbf7-abogki584560711-4k",
        buildId = "BP2A",
        productDevice = "pixel7",
        boardPlatform = "tensor",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private fun matchedPayload() = PayloadMatcher.match(
        PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(PayloadFixtures.file("libksu_google_pixel7_any_b0d4.so")),
                ),
            ),
        ),
        matchedFacts,
    )

    @Test
    fun prerequisitesAllSatisfiedForMatchingDevice() {
        val checks = TempRootPrerequisites.checks(
            mode = TempRootMode.ExternalPayload,
            facts = matchedFacts,
            inputs = inputs(root = true, payloads = 1),
            payloadMatch = matchedPayload(),
        )
        assertTrue(checks.all { it.satisfied })
        assertTrue(TempRootPrerequisites.allSatisfied(checks))
        assertEquals(
            listOf(
                PrerequisiteKind.Kernel,
                PrerequisiteKind.System,
                PrerequisiteKind.Abi,
                PrerequisiteKind.PageSize,
                PrerequisiteKind.Tool,
                PrerequisiteKind.Tool,
            ),
            checks.map { it.kind },
        )
        assertEquals("any", checks.first().requirement)
    }

    @Test
    fun prerequisitesFlagAbiAndPageSize() {
        val facts = matchedFacts.copy(abi = "x86_64", pageSize = 16384)
        val checks = TempRootPrerequisites.checks(
            mode = TempRootMode.Root,
            facts = facts,
            inputs = inputs(root = true),
        )
        assertFalse(checks.first { it.kind == PrerequisiteKind.Abi }.satisfied)
        assertFalse(checks.first { it.kind == PrerequisiteKind.PageSize }.satisfied)
        assertFalse(TempRootPrerequisites.allSatisfied(checks))
    }

    @Test
    fun prerequisitesFlagOldAndroidForWireless() {
        val checks = TempRootPrerequisites.checks(
            mode = TempRootMode.Wireless,
            facts = matchedFacts,
            inputs = inputs(sdk = 29),
        )
        val system = checks.first { it.kind == PrerequisiteKind.System }
        assertFalse(system.satisfied)
        assertEquals("API 30+", system.requirement)
        assertEquals("API 29", system.actual)
    }

    @Test
    fun prerequisitesRequireSuForRootMode() {
        val checks = TempRootPrerequisites.checks(
            mode = TempRootMode.Root,
            facts = matchedFacts,
            inputs = inputs(root = false),
        )
        val tool = checks.first { it.kind == PrerequisiteKind.Tool }
        assertEquals("su", tool.requirement)
        assertFalse(tool.satisfied)
    }

    @Test
    fun prerequisitesReportEmptyLibraryForPayloadMode() {
        val checks = TempRootPrerequisites.checks(
            mode = TempRootMode.ExternalPayload,
            facts = matchedFacts,
            inputs = inputs(root = true, payloads = 0),
            payloadMatch = com.machrui.devicestool.temproot.payload.PayloadMatch.NoPayload,
        )
        val payloadCheck = checks.first { it.kind == PrerequisiteKind.Tool && it.requirement == "payload" }
        assertFalse(payloadCheck.satisfied)
        assertEquals("empty library", checks.first { it.kind == PrerequisiteKind.Kernel }.requirement)
    }
}
