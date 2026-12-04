package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 聚合器的纯函数：结论判定、存在性判定、ls 解析、跨域汇总。 */
class HwProbeAggregatorTest {

    private val byId = HwProbePlan.byId

    private fun results(vararg pairs: Pair<String, HwShellResult>): Map<Pair<HwProbeDomain, String>, HwShellResult> =
        pairs.associate { (HwProbeDomain.Su to it.first) to it.second }

    // ———— classify ————

    @Test
    fun okWhenExitZeroAndOutputIsNotBlank() {
        assertEquals(
            HwProbeStatus.Ok,
            HwProbeAggregator.classify(HwProbeResults.ok("KIOXIA\n"), true, true),
        )
    }

    @Test
    fun emptyWhenExitZeroButOutputIsBlank() {
        assertEquals(HwProbeStatus.Empty, HwProbeAggregator.classify(HwProbeResults.ok("\n  "), true, true))
    }

    @Test
    fun missingWhenListingSaysTheNodeIsAbsent() {
        assertEquals(
            HwProbeStatus.Missing,
            HwProbeAggregator.classify(HwProbeResults.enoent("/proc/mv"), false, true),
        )
    }

    @Test
    fun readEnoentWhenNodeExistsButReadSaysNoSuchFile() {
        // /proc/mv 在应用内 su 域的真实表现：ls 看得到，read 返回 ENOENT
        assertEquals(
            HwProbeStatus.ReadEnoent,
            HwProbeAggregator.classify(HwProbeResults.enoent("/proc/mv"), true, true),
        )
        assertEquals(
            HwProbeStatus.ReadEnoent,
            HwProbeAggregator.classify(HwShellResult(exitCode = 1, stderr = "read: ENOENT"), true, true),
        )
    }

    @Test
    fun enoentWithoutExistenceInformationMeansMissing() {
        assertEquals(
            HwProbeStatus.Missing,
            HwProbeAggregator.classify(HwProbeResults.enoent("/proc/emmc"), null, true),
        )
    }

    @Test
    fun readFailedForOtherErrors() {
        assertEquals(
            HwProbeStatus.ReadFailed,
            HwProbeAggregator.classify(HwProbeResults.denied("/proc/mv"), true, true),
        )
        // 没有任何错误输出时也要有可读的原文
        val attempt = HwProbeAttempt(
            byId.getValue(HwProbePlan.PROC_MV_CAT_ID),
            HwProbeDomain.Su,
            HwShellResult(exitCode = 3),
            true,
            HwProbeStatus.ReadFailed,
        )
        assertEquals("退出码 3，无错误输出", attempt.errorText)
    }

    @Test
    fun timeoutLaunchFailureAndNoRoot() {
        assertEquals(HwProbeStatus.Timeout, HwProbeAggregator.classify(HwShellResult(timedOut = true), true, true))
        assertEquals(
            HwProbeStatus.LaunchFailed,
            HwProbeAggregator.classify(HwShellResult(launchError = "su: not found"), null, true),
        )
        assertEquals(
            HwProbeStatus.NoRoot,
            HwProbeAggregator.classify(HwProbeResults.ok("x"), true, false),
        )
    }

    // ———— parseLsNames ————

    @Test
    fun parsesNamesFromLsLongOutput() {
        assertEquals(
            listOf("vendor", "model", "rev", "inquiry", "serial", "unit_descriptor", "subsystem"),
            HwProbeAggregator.parseLsNames(HwProbeScenarios.SDA_DEVICE_LS_13PRO),
        )
    }

    @Test
    fun parseLsNamesIgnoresTotalsHeadersAndDotEntries() {
        val output = """
/sys/class/mmc_host/mmc0/mmc0:0001:
total 0
drwxr-xr-x 2 root root 0 2026-12-04 21:22 .
drwxr-xr-x 3 root root 0 2026-12-04 21:22 ..
-r--r--r-- 1 root root 4096 2026-12-04 21:22 name
"""
        assertEquals(listOf("name"), HwProbeAggregator.parseLsNames(output))
        assertTrue(HwProbeAggregator.parseLsNames("").isEmpty())
        assertTrue(HwProbeAggregator.parseLsNames("total 0\n").isEmpty())
    }

    // ———— resolveExists ————

    @Test
    fun selfListingMeansTheNodeExists() {
        val r = results(
            HwProbePlan.PROC_MV_LS_ID to
                HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"),
        )
        assertEquals(
            true,
            HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.PROC_MV_CAT_ID), byId, r, HwProbeDomain.Su),
        )
    }

    @Test
    fun parentDirectoryListingDecidesAttributeExistence() {
        val r = results(HwProbePlan.SDA_DEVICE_LS_ID to HwProbeResults.ok(HwProbeScenarios.SDA_DEVICE_LS_13PRO))
        assertEquals(
            true,
            HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.SDA_VENDOR_ID), byId, r, HwProbeDomain.Su),
        )
        assertEquals(
            false,
            HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.SDA_FWREV_ID), byId, r, HwProbeDomain.Su),
        )
    }

    @Test
    fun listingFailureMeansMissingAndListingTroubleMeansUnknown() {
        val failed = results(HwProbePlan.SDA_DEVICE_LS_ID to HwProbeResults.enoent("/sys/block/sda/device/", "ls"))
        assertEquals(
            false,
            HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.SDA_VENDOR_ID), byId, failed, HwProbeDomain.Su),
        )
        val unknown = results(HwProbePlan.SDA_DEVICE_LS_ID to HwShellResult(launchError = "su: not found"))
        assertNull(
            HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.SDA_VENDOR_ID), byId, unknown, HwProbeDomain.Su),
        )
        // dmesg 没有节点，不判存在性
        assertNull(HwProbeAggregator.resolveExists(byId.getValue(HwProbePlan.DMESG_ID), byId, emptyMap(), HwProbeDomain.Su))
    }

    @Test
    fun fallsBackToAnotherDomainsListing() {
        val r = mapOf(
            (HwProbeDomain.Su to HwProbePlan.SDA_DEVICE_LS_ID) to
                HwProbeResults.ok(HwProbeScenarios.SDA_DEVICE_LS_13PRO),
        )
        // 无线调试域没跑过这条 ls：同一个文件系统，退回 su 域的目录列表
        assertEquals(
            true,
            HwProbeAggregator.resolveExists(
                byId.getValue(HwProbePlan.SDA_MODEL_ID),
                byId,
                r,
                HwProbeDomain.Wireless,
            ),
        )
    }

    // ———— buildOutcomes ————

    @Test
    fun noAvailableDomainGivesNoRootForEveryProbe() {
        val outcomes = HwProbeAggregator.buildOutcomes(HwProbePlan.specs, emptyMap(), emptyList())
        assertEquals(HwProbePlan.probeSpecs.size, outcomes.size)
        assertTrue(
            outcomes.all {
                it.status == HwProbeStatus.NoRoot &&
                    it.attempts.size == 1 &&
                    it.attempts.single().domain == HwProbeDomain.None &&
                    it.winner == null &&
                    it.exists == null
            },
        )
    }

    @Test
    fun everyAttemptIsKeptForEachDomain() {
        val r = mapOf(
            (HwProbeDomain.Su to HwProbePlan.PROC_MV_LS_ID) to
                HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"),
            (HwProbeDomain.Su to HwProbePlan.PROC_MV_CAT_ID) to HwProbeResults.enoent("/proc/mv"),
            (HwProbeDomain.Wireless to HwProbePlan.PROC_MV_CAT_ID) to
                HwProbeResults.ok(HwProbeScenarios.PROC_MV_13PRO),
        )
        val outcomes = HwProbeAggregator.buildOutcomes(
            HwProbePlan.specs,
            r,
            listOf(HwProbeDomain.Su, HwProbeDomain.Wireless),
        )
        val cat = outcomes.first { it.id == HwProbePlan.PROC_MV_CAT_ID }
        assertEquals(2, cat.attempts.size)
        assertEquals(HwProbeStatus.Ok, cat.status)
        assertEquals(HwProbeDomain.Wireless, cat.winner?.domain)
        assertEquals(HwProbeDomain.Su, cat.primary?.domain)
        assertEquals(HwProbeStatus.ReadEnoent, cat.attempts.first().status)
        assertEquals(true, cat.exists)
        assertTrue(cat.failureText.contains("app-su（应用内 su -c）：cat: /proc/mv: No such file or directory"))
        // 没跑过的探测（/proc/mv 读到了就不再试后面的读法）不进明细
        assertTrue(outcomes.none { it.id == HwProbePlan.PROC_MV_DD_ID })
    }

    // ———— 汇总后的展示 ————

    @Test
    fun sourcesOnlyListNodesThatFedAField() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly()))
        assertEquals(
            listOf(
                "/proc/meminfo（MemTotal）",
                "/sys/block/sda/device/vendor",
                "/sys/block/sda/size（扇区数×512）",
                "/sys/block/sda/device/model",
                "/sys/block/sda/device/rev",
            ),
            report.sources,
        )
        // 序列号读到了，但它不喂任何字段
        assertTrue(report.rom.serialPresent)
        assertFalse(report.sources.any { it.contains("serial") })
    }

    @Test
    fun realDeviceSourcesListBothCapacityNodes() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaRealDevice()))
        assertEquals(
            listOf(
                "/proc/mv（cat · app-su（应用内 su -c））",
                "/sys/block/sda/device/vendor",
                "/sys/block/sda/size（扇区数×512）",
            ),
            report.sources,
        )
    }

    @Test
    fun summaryIsNullWhenNoVendorNameIsKnown() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly()))
        assertEquals(HwProbeSummary(null, "KIOXIA"), report.summary())
        val none = HwProbeRunner.run(listOf(HwProbeScenarios.allMissing()))
        assertNull(none.summary())
    }

    @Test
    fun toMissingReasonCoversEveryStatus() {
        assertEquals(HwMissingReason.NodeMissing, HwProbeStatus.Missing.toMissingReason())
        assertEquals(HwMissingReason.ReadEnoent, HwProbeStatus.ReadEnoent.toMissingReason())
        assertEquals(HwMissingReason.ReadFailed, HwProbeStatus.ReadFailed.toMissingReason())
        assertEquals(HwMissingReason.Empty, HwProbeStatus.Empty.toMissingReason())
        assertEquals(HwMissingReason.Empty, HwProbeStatus.Ok.toMissingReason())
        assertEquals(HwMissingReason.Timeout, HwProbeStatus.Timeout.toMissingReason())
        assertEquals(HwMissingReason.LaunchFailed, HwProbeStatus.LaunchFailed.toMissingReason())
        assertEquals(HwMissingReason.NoRoot, HwProbeStatus.NoRoot.toMissingReason())
    }
}
