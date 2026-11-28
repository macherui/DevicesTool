package com.mahcrui.devicestool.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bootloader 解锁判定回归测试（**纯 JVM**，不碰系统属性）。
 *
 * 判定顺序直接决定「能不能刷分区」，所以这里把 AOSP / Magisk 用的三条属性逐条钉住，
 * 并验证**属性层内部**的优先级：`ro.boot.flash.locked` 最可信，其次是
 * `ro.boot.verifiedbootstate`，最后才是老设备的 `ro.secureboot.lockstate`。
 * 三条都读不到时必须返回 **Unknown**——不猜「已解锁」，由上层决定是否放行（本应用放行但给警告）。
 *
 * 注意：属性只是**最后一层兜底**。属性会被 resetprop 类模块伪装，所以完整判定先看内核
 * `/proc/bootconfig` / `/proc/cmdline`（见 [BootloaderProbe.resolve] 与
 * `BootloaderBootconfigTest`）；本文件只钉属性层的取值映射。
 */
class BootloaderStateTest {

    @Test
    fun flashLockedWinsOverEverything() {
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_FLASH_LOCKED to "0")),
        )
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_FLASH_LOCKED to "1")),
        )
        // 优先级：flash.locked 与 verifiedbootstate 冲突时以 flash.locked 为准
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(
                mapOf(
                    BootloaderProbe.PROP_FLASH_LOCKED to "1",
                    BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "orange",
                ),
            ),
        )
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(
                mapOf(
                    BootloaderProbe.PROP_FLASH_LOCKED to "0",
                    BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "green",
                ),
            ),
        )
    }

    @Test
    fun verifiedBootStateIsTheSecondChoice() {
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "orange")),
        )
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "green")),
        )
        // yellow：带自签 key 的锁定态，AOSP 允许写分区 —— 与 bootconfig 的取值映射保持一致，按「已解锁」处理
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "yellow")),
        )
        // red（校验失败）不是「已解锁」，继续往下看
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(
                mapOf(
                    BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "red",
                    BootloaderProbe.PROP_LOCK_STATE to "locked",
                ),
            ),
        )
    }

    @Test
    fun legacyLockStateIsTheFallback() {
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_LOCK_STATE to "unlocked")),
        )
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_LOCK_STATE to "locked")),
        )
    }

    @Test
    fun valuesAreTrimmedAndCaseInsensitive() {
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_VERIFIED_BOOT_STATE to " ORANGE ")),
        )
        assertEquals(
            BootloaderState.Unlocked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_LOCK_STATE to "UnLocked")),
        )
        assertEquals(
            BootloaderState.Locked,
            BootloaderProbe.evaluate(mapOf(BootloaderProbe.PROP_FLASH_LOCKED to " 1\n")),
        )
    }

    @Test
    fun unknownWhenNothingIsReadable() {
        assertEquals(BootloaderState.Unknown, BootloaderProbe.evaluate(emptyMap()))
        assertEquals(
            BootloaderState.Unknown,
            BootloaderProbe.evaluate(
                mapOf(
                    BootloaderProbe.PROP_FLASH_LOCKED to "",
                    BootloaderProbe.PROP_VERIFIED_BOOT_STATE to "?",
                    BootloaderProbe.PROP_LOCK_STATE to "",
                ),
            ),
        )
    }

    @Test
    fun onlyLockedBlocksFlashing() {
        assertFalse(BootloaderInfo(BootloaderState.Locked).canFlash)
        assertTrue(BootloaderInfo(BootloaderState.Unlocked).canFlash)
        // 读不到时放行但由 UI 警告：部分 ROM 会隐藏这些属性，硬拦会误伤
        assertTrue(BootloaderInfo(BootloaderState.Unknown).canFlash)
    }

    @Test
    fun propsListOrderMatchesPriority() {
        assertEquals(
            listOf("ro.boot.flash.locked", "ro.boot.verifiedbootstate", "ro.secureboot.lockstate"),
            BootloaderProbe.PROPS,
        )
    }
}
