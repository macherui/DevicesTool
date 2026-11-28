package com.mahcrui.devicestool.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bootloader 判定：内核 bootconfig / cmdline 优先于 getprop（**纯 JVM**，用假的 file reader）。
 *
 * 背景是真机上的一条铁证（Xiaomi 13 Pro / nuwa）：
 *
 *  - getprop 三条全指向「锁定」：`ro.boot.flash.locked=1`、`ro.boot.verifiedbootstate=green`、
 *    `ro.secureboot.lockstate=locked`；
 *  - 内核 bootconfig 却是 `androidboot.verifiedbootstate = "orange"`。
 *
 * getprop 被 resetprop 类模块伪装过，改不到的内核启动参数才是真话。旧实现只看 getprop，
 * 于是把这台已解锁的机器判成 Locked、把刷机拦住了 —— 这组用例钉住新的优先级与冲突处理。
 */
class BootloaderBootconfigTest {

    /** 真机上被伪装过的 getprop（三条都指向「锁定」）。 */
    private val spoofedProps = mapOf(
        BootloaderProbe.PROP_FLASH_LOCKED to "1",
        BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "green",
        BootloaderProbe.PROP_LOCK_STATE to "locked",
    )

    /** 真机 /proc/bootconfig 的节选（格式：`key = "value"`）。 */
    private val orangeBootconfig = """
        androidboot.hardware = "nuwa"
        androidboot.verifiedbootstate = "orange"
        androidboot.veritymode = "enforcing"
    """.trimIndent()

    /** 拼一行 bootconfig（等号两侧有空格、值带引号，与真机格式一致）。 */
    private fun bootconfigOf(state: String): String =
        "androidboot.verifiedbootstate = " + '"' + state + '"'

    /** 拼一行 cmdline（空格分隔的 `key=value`）。 */
    private fun cmdlineOf(state: String): String =
        "console=ttyMSM0 androidboot.verifiedbootstate=" + state + " androidboot.selinux=permissive"

    /** 假 file reader：按路径返回预置内容，并记录读过哪些路径。 */
    private class FakeReader(private val files: Map<String, String>) : BootloaderFileReader {

        val pathsRead = mutableListOf<String>()

        override fun read(path: String): String? {
            pathsRead += path
            return files[path]
        }
    }

    // ---------------------------------------------------------- bootconfig 解析

    @Test
    fun bootconfigParsesQuotedValuesWithSpacesAroundEquals() {
        assertEquals("orange", BootloaderProbe.findBootconfigValue(orangeBootconfig))
        assertEquals("green", BootloaderProbe.findBootconfigValue(bootconfigOf("green")))
        // 等号两侧没空格、值也不带引号的老写法同样认
        assertEquals(
            "orange",
            BootloaderProbe.findBootconfigValue("androidboot.verifiedbootstate=orange"),
        )
        assertEquals(
            "orange",
            BootloaderProbe.findBootconfigValue("androidboot.verifiedbootstate   =   " + '"' + "orange" + '"'),
        )
    }

    @Test
    fun bootconfigToleratesCrLfCommentsAndMissingKey() {
        val crlf = "androidboot.hardware = " + '"' + "nuwa" + '"' + "\r\n" +
            "\r\n" +
            "# 注释行\r\n" +
            bootconfigOf("green") + "\r\n"
        assertEquals("green", BootloaderProbe.findBootconfigValue(crlf))
        // 前缀相同但键名不同的行不能误命中
        assertNull(
            BootloaderProbe.findBootconfigValue(
                "androidboot.verifiedbootstate.extra = " + '"' + "orange" + '"',
            ),
        )
        // 缺行 / 空文本 / 读不到
        assertNull(BootloaderProbe.findBootconfigValue("androidboot.hardware = " + '"' + "nuwa" + '"'))
        assertNull(BootloaderProbe.findBootconfigValue(""))
        assertNull(BootloaderProbe.findBootconfigValue(null))
    }

    @Test
    fun verifiedBootStateMappingCoversAllFourColors() {
        assertEquals(BootloaderState.Unlocked, BootloaderProbe.stateOfVerifiedBootState("orange"))
        assertEquals(BootloaderState.Unlocked, BootloaderProbe.stateOfVerifiedBootState("yellow"))
        assertEquals(BootloaderState.Locked, BootloaderProbe.stateOfVerifiedBootState(" GREEN "))
        // red = 校验失败：异常态，既不当解锁也不当锁定
        assertEquals(BootloaderState.Unknown, BootloaderProbe.stateOfVerifiedBootState("red"))
        assertNull(BootloaderProbe.stateOfVerifiedBootState("purple"))
        assertNull(BootloaderProbe.stateOfVerifiedBootState(null))
    }

    @Test
    fun bootconfigOrangeMeansUnlocked() {
        val info = BootloaderProbe.resolve(props = emptyMap(), bootconfig = orangeBootconfig)
        assertEquals(BootloaderState.Unlocked, info.state)
        assertEquals(BootloaderSource.Bootconfig, info.source)
        assertFalse(info.spoofed)
        assertTrue(info.canFlash)
    }

    @Test
    fun bootconfigGreenMeansLocked() {
        val info = BootloaderProbe.resolve(props = emptyMap(), bootconfig = bootconfigOf("green"))
        assertEquals(BootloaderState.Locked, info.state)
        assertEquals(BootloaderSource.Bootconfig, info.source)
        assertFalse(info.spoofed)
        assertFalse(info.canFlash)
    }

    @Test
    fun bootconfigRedIsAbnormalButNeverBlocks() {
        // red：校验失败。不知道该放行还是该拦，按 Unknown 处理（放行，由 UI 警告）
        val info = BootloaderProbe.resolve(props = emptyMap(), bootconfig = bootconfigOf("red"))
        assertEquals(BootloaderState.Unknown, info.state)
        assertTrue(info.canFlash)
    }

    // -------------------------------------------------------------- cmdline 兜底

    @Test
    fun cmdlineIsTheFallbackWhenBootconfigIsUnreadable() {
        // 老内核没有 /proc/bootconfig：退回 /proc/cmdline（同样是内核启动参数）
        val reader = FakeReader(mapOf(BootloaderProbe.CMDLINE_PATH to cmdlineOf("orange")))
        val info = BootloaderProbe.detect(reader, spoofedProps)
        // 属性说锁定、cmdline 说 orange：以内核为准 + 标记属性被伪装
        assertEquals(BootloaderState.SpoofedUnlocked, info.state)
        assertEquals(BootloaderSource.Cmdline, info.source)
        assertTrue("属性说锁定、内核说 orange：必须识别成伪装", info.spoofed)
        assertTrue(info.canFlash)
    }

    @Test
    fun cmdlineIsSkippedWhenBootconfigHasAVerdict() {
        val reader = FakeReader(
            mapOf(
                BootloaderProbe.BOOTCONFIG_PATH to orangeBootconfig,
                BootloaderProbe.CMDLINE_PATH to cmdlineOf("green"),
            ),
        )
        val info = BootloaderProbe.detect(reader, emptyMap())
        assertEquals(BootloaderState.Unlocked, info.state)
        // bootconfig 已经能下结论，不该再去读 cmdline
        assertEquals(listOf(BootloaderProbe.BOOTCONFIG_PATH), reader.pathsRead)
    }

    @Test
    fun cmdlineValueIsFoundInAnyPosition() {
        assertEquals("orange", BootloaderProbe.findCmdlineValue(cmdlineOf("orange")))
        assertEquals("green", BootloaderProbe.findCmdlineValue("androidboot.verifiedbootstate=green"))
        assertNull(BootloaderProbe.findCmdlineValue("console=ttyMSM0 androidboot.selinux=permissive"))
        assertNull(BootloaderProbe.findCmdlineValue(null))
    }

    @Test
    fun bootconfigWinsOverCmdline() {
        val info = BootloaderProbe.resolve(
            props = emptyMap(),
            bootconfig = bootconfigOf("orange"),
            cmdline = cmdlineOf("green"),
        )
        assertEquals(BootloaderState.Unlocked, info.state)
        assertEquals(BootloaderSource.Bootconfig, info.source)
    }

    // ------------------------------------------------------------------ 冲突检测

    @Test
    fun spoofedPropertiesAreDetectedAndKernelWins() {
        // 真机场景：getprop 说锁定、bootconfig 说 orange → 以 bootconfig 为准 + spoofed
        val info = BootloaderProbe.resolve(props = spoofedProps, bootconfig = orangeBootconfig)
        assertEquals(BootloaderState.SpoofedUnlocked, info.state)
        assertEquals(BootloaderSource.Bootconfig, info.source)
        assertTrue(info.spoofed)
        assertTrue(info.state.isUnlocked)
        assertTrue("被伪装的机器必须放行", info.canFlash)
        // detail 里要能同时看出「谁说了什么」，排查时一眼定位
        assertTrue(info.detail, info.detail.contains("verifiedbootstate=orange"))
        assertTrue(info.detail, info.detail.contains("ro.boot.flash.locked=1"))
    }

    @Test
    fun propertiesClaimingUnlockedCannotOverrideLockedKernel() {
        // 反向冲突：属性说已解锁、内核说 green（锁定）→ 仍按锁定拦下，并标记 spoofed
        val info = BootloaderProbe.resolve(
            props = mapOf(
                BootloaderProbe.PROP_FLASH_LOCKED to "0",
                BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "orange",
                BootloaderProbe.PROP_LOCK_STATE to "unlocked",
            ),
            bootconfig = bootconfigOf("green"),
        )
        assertEquals(BootloaderState.Locked, info.state)
        assertTrue(info.spoofed)
        assertFalse(info.canFlash)
    }

    // ---------------------------------------------------------- 全读不到 → Unknown

    @Test
    fun nothingReadableIsUnknown() {
        val reader = FakeReader(emptyMap())
        val info = BootloaderProbe.detect(reader, emptyMap())
        assertEquals(BootloaderState.Unknown, info.state)
        assertEquals(BootloaderSource.None, info.source)
        assertFalse(info.spoofed)
        assertTrue("读不到不能拦刷写（由 UI 警告）", info.canFlash)
        assertEquals(
            listOf(BootloaderProbe.BOOTCONFIG_PATH, BootloaderProbe.CMDLINE_PATH),
            reader.pathsRead,
        )
    }

    @Test
    fun propertiesAreTheLastResort() {
        val info = BootloaderProbe.resolve(
            props = mapOf(BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "orange"),
            bootconfig = null,
            cmdline = null,
        )
        assertEquals(BootloaderState.Unlocked, info.state)
        assertEquals(BootloaderSource.Properties, info.source)
        assertFalse(info.spoofed)
    }

    @Test
    fun spoofedFlagFollowsTheState() {
        assertTrue(BootloaderInfo(BootloaderState.SpoofedUnlocked).spoofed)
        assertFalse(BootloaderInfo(BootloaderState.Unlocked).spoofed)
        assertFalse(BootloaderInfo(BootloaderState.Locked).spoofed)
    }

    // ------------------------------------------------------------ 只在 Locked 拦

    @Test
    fun onlyConfirmedLockedReturnsTheFlashBlockReason() {
        // 明确锁定 → 拦
        assertEquals(
            FlashError.BOOTLOADER_LOCKED,
            flashBlockReasonFor(rootGranted = true, bootloader = BootloaderInfo(BootloaderState.Locked)),
        )
        // 未知 / 属性被伪装 / 已解锁 / 还没探测完 → 放行
        assertNull(flashBlockReasonFor(rootGranted = true, bootloader = BootloaderInfo(BootloaderState.Unknown)))
        assertNull(flashBlockReasonFor(rootGranted = true, bootloader = BootloaderInfo(BootloaderState.SpoofedUnlocked)))
        assertNull(flashBlockReasonFor(rootGranted = true, bootloader = BootloaderInfo(BootloaderState.Unlocked)))
        assertNull(flashBlockReasonFor(rootGranted = true, bootloader = null))
        // 无 root 优先挡
        assertEquals(
            FlashError.NO_ROOT,
            flashBlockReasonFor(rootGranted = false, bootloader = BootloaderInfo(BootloaderState.Unlocked)),
        )
    }

    @Test
    fun realDeviceEvidenceIsJudgedUnlocked() {
        // 把真机三条 getprop + bootconfig 节选整体喂给判定：必须放行且标 spoofed
        val info = BootloaderProbe.detect(
            FakeReader(mapOf(BootloaderProbe.BOOTCONFIG_PATH to orangeBootconfig)),
            spoofedProps,
        )
        assertNull(flashBlockReasonFor(rootGranted = true, bootloader = info))
    }
}
