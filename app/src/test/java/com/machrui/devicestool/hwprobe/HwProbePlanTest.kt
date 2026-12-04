package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 探测计划：顺序、覆盖面，以及「绝不写入 /proc/mv」这条硬约束。 */
class HwProbePlanTest {

    private val specById = HwProbePlan.byId

    @Test
    fun idsAreUniqueAndResolvable() {
        assertEquals(HwProbePlan.specs.size, specById.size)
        assertEquals(HwProbePlan.specs.size - 1, HwProbePlan.probeSpecs.size)
        for (spec in HwProbePlan.specs) {
            assertEquals(spec, specById[spec.id])
        }
    }

    @Test
    fun timeoutIsFiveSeconds() {
        assertEquals(5_000L, HwProbePlan.TIMEOUT_MS)
        assertEquals(5, HwProbePlan.TIMEOUT_SECONDS)
    }

    @Test
    fun procMvIsProbedWithFourReadMethodsInOrder() {
        assertEquals(
            listOf(
                HwProbePlan.PROC_MV_CAT_ID,
                HwProbePlan.PROC_MV_SHCAT_ID,
                HwProbePlan.PROC_MV_DD_ID,
                HwProbePlan.PROC_MV_OD_ID,
            ),
            HwProbePlan.PROC_MV_READ_IDS,
        )
        assertEquals(
            HwReadMethod.Cat,
            requireNotNull(specById[HwProbePlan.PROC_MV_CAT_ID]).method,
        )
        assertEquals(
            HwReadMethod.ShCat,
            requireNotNull(specById[HwProbePlan.PROC_MV_SHCAT_ID]).method,
        )
        assertEquals(HwReadMethod.Dd, requireNotNull(specById[HwProbePlan.PROC_MV_DD_ID]).method)
        assertEquals(HwReadMethod.Od, requireNotNull(specById[HwProbePlan.PROC_MV_OD_ID]).method)
        // ls 必须排在四种读法之前：存在性是后面判定「read 返回 ENOENT」的依据
        val order = HwProbePlan.specs.map { it.id }
        assertTrue(order.indexOf(HwProbePlan.PROC_MV_LS_ID) < order.indexOf(HwProbePlan.PROC_MV_CAT_ID))
    }

    @Test
    fun nothingEverWritesToProcMv() {
        val touching = HwProbePlan.specs.filter { it.command.contains(HwProbePlan.PROC_MV) }
        assertEquals(5, touching.size)
        val allowed = setOf(
            "ls -l /proc/mv",
            "cat /proc/mv",
            "sh -c 'cat /proc/mv'",
            "dd if=/proc/mv bs=4096 count=1",
            "od -c /proc/mv",
        )
        for (spec in touching) {
            assertTrue("这条命令不是只读读法：" + spec.command, spec.command in allowed)
        }
    }

    @Test
    fun noCommandWritesRedirectsOrChainsAnything() {
        val forbidden = listOf(">", ">>", "tee", "dd of=", "|", ";", "&&", "rm -", "mv /", "cp /", "chmod", "echo", "dd if=/dev")
        for (spec in HwProbePlan.specs) {
            for (token in forbidden) {
                assertFalse("命令里出现了 '" + token + "'：" + spec.command, spec.command.contains(token))
            }
        }
    }

    @Test
    fun everyCommandStartsWithAKnownReadOnlyTool() {
        val tools = listOf("id -u", "ls ", "cat ", "sh -c 'cat ", "dd if=", "od ", "dmesg", "blockdev --getsize64 ")
        for (spec in HwProbePlan.specs) {
            assertTrue("未知工具：" + spec.command, tools.any { spec.command.startsWith(it) })
        }
    }

    @Test
    fun sysfsAttributesCoverTheRequiredSet() {
        val ids = listOf(
            HwProbePlan.SDA_VENDOR_ID,
            HwProbePlan.SDA_MODEL_ID,
            HwProbePlan.SDA_REV_ID,
            HwProbePlan.SDA_FWREV_ID,
            HwProbePlan.SDA_SERIAL_ID,
            HwProbePlan.SDA_INQUIRY_ID,
        )
        for (id in ids) {
            val spec = requireNotNull(specById[id])
            assertEquals(HwProbeKind.Rom, spec.kind)
            assertEquals(HwProbeRole.Read, spec.role)
            assertEquals(HwProbePlan.SDA_DEVICE_LS_ID, spec.existsFrom)
            assertTrue(spec.path.startsWith(HwProbePlan.SDA_DEVICE_DIR))
        }
        val dir = requireNotNull(specById[HwProbePlan.SDA_DEVICE_LS_ID])
        assertTrue("sda 设备目录要整份 ls 进诊断", dir.directory)
        assertEquals("ls -l /sys/block/sda/device/", dir.command)
    }

    @Test
    fun mmcHostIsListedBeforeAnyMmcGlobProbe() {
        val order = HwProbePlan.specs.map { it.id }
        assertTrue(order.indexOf(HwProbePlan.MMC_HOST_LS_ID) < order.indexOf(HwProbePlan.MMC_LS_ID))
        val host = requireNotNull(specById[HwProbePlan.MMC_HOST_LS_ID])
        assertEquals("ls -l /sys/class/mmc_host", host.command)
        assertEquals(HwProbeRole.List, host.role)
        assertTrue(host.directory)
        // 通配探测全部登记在 MMC_IDS 里：mmc_host 不在时一条都不跑
        assertEquals(6, HwProbePlan.MMC_IDS.size)
        assertFalse(HwProbePlan.MMC_IDS.contains(HwProbePlan.MMC_HOST_LS_ID))
        assertTrue(HwProbePlan.MMC_IDS.all { requireNotNull(specById[it]).path.contains("mmc*") })
    }

    @Test
    fun mmcAttributesCoverTheRequiredSet() {
        val ids = listOf(
            HwProbePlan.MMC_NAME_ID,
            HwProbePlan.MMC_MANFID_ID,
            HwProbePlan.MMC_FWREV_ID,
            HwProbePlan.MMC_SERIAL_ID,
            HwProbePlan.MMC_DATE_ID,
        )
        for (id in ids) {
            val spec = requireNotNull(specById[id])
            assertTrue(spec.path.startsWith(HwProbePlan.MMC_GLOB))
            assertEquals(HwProbePlan.MMC_LS_ID, spec.existsFrom)
        }
        assertEquals("ls -l " + HwProbePlan.MMC_GLOB, requireNotNull(specById[HwProbePlan.MMC_LS_ID]).command)
    }

    @Test
    fun serialProbesAreSensitive() {
        assertTrue(requireNotNull(specById[HwProbePlan.SDA_SERIAL_ID]).sensitive)
        assertTrue(requireNotNull(specById[HwProbePlan.MMC_SERIAL_ID]).sensitive)
        // 其余属性不是敏感字段
        assertFalse(requireNotNull(specById[HwProbePlan.SDA_MODEL_ID]).sensitive)
        assertFalse(requireNotNull(specById[HwProbePlan.SDA_VENDOR_ID]).sensitive)
    }

    @Test
    fun everyReadHasAnExistenceSourceExceptDmesg() {
        for (spec in HwProbePlan.probeSpecs) {
            if (spec.role != HwProbeRole.Read || spec.id == HwProbePlan.DMESG_ID) {
                assertNull(spec.existsFrom)
            } else {
                assertNotNull(spec.id + " 缺存在性依据", spec.existsFrom)
            }
        }
    }

    @Test
    fun capacityProbesCoverBothSources() {
        assertEquals("cat /sys/block/sda/size", requireNotNull(specById[HwProbePlan.SDA_SIZE_ID]).command)
        assertEquals(
            "blockdev --getsize64 /dev/block/sda",
            requireNotNull(specById[HwProbePlan.BLOCKDEV_ID]).command,
        )
    }

    @Test
    fun ramFallbacksArePresent() {
        assertEquals("cat /proc/meminfo", requireNotNull(specById[HwProbePlan.MEMINFO_ID]).command)
        assertEquals("dmesg", requireNotNull(specById[HwProbePlan.DMESG_ID]).command)
        assertEquals("cat /proc/emmc", requireNotNull(specById[HwProbePlan.PROC_EMMC_ID]).command)
    }
}
