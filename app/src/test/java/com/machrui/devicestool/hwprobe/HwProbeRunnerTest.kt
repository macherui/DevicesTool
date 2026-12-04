package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 整条探测链路（假执行域 → 计划 → 聚合 → 展示文案）。 */
class HwProbeRunnerTest {

    private fun reportOf(vararg shells: HwProbeShell): HwProbeReport = HwProbeRunner.run(shells.toList())

    private fun outcome(report: HwProbeReport, id: String): HwProbeOutcome =
        report.outcomes.first { it.id == id }

    @Test
    fun sysfsOnlyOnThe13Pro() {
        val report = reportOf(HwProbeScenarios.nuwaSysfsOnly())

        // RAM：厂商代码拿不到（节点在，但 read 返回 ENOENT），容量退回 MemTotal
        assertNull(report.ram.vendor.name)
        assertNull(report.ram.vendor.rawCode)
        assertEquals(HwMissingReason.ReadEnoent, report.ram.vendor.reason)
        assertTrue(report.ram.vendor.detail.contains("No such file or directory"))
        assertEquals(HwCapacityKind.MemTotal, report.ram.capacity.value?.kind)
        assertEquals(11_741_650_944L, report.ram.capacity.value?.bytes)

        // ROM：sysfs 给名字 / 型号 / 固件 / 容量，不给厂商代码
        assertEquals("KIOXIA", report.rom.vendorText.value)
        assertEquals("/sys/block/sda/device/vendor", report.rom.vendorText.source)
        assertEquals(HwMissingReason.NotProvided, report.rom.vendor.reason)
        assertEquals("THGJFJT2T85BAT0C", report.rom.model.value)
        assertEquals("0300", report.rom.firmware.value)
        assertEquals(HwCapacityKind.Sectors, report.rom.capacity.value?.kind)
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES, report.rom.capacity.value?.bytes)
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES, report.rom.blockCapacity.value?.bytes)
        assertTrue(report.rom.serialPresent)
    }

    @Test
    fun allFourProcMvReadMethodsAreTriedAndRecorded() {
        val shell = HwProbeScenarios.nuwaSysfsOnly()
        val report = HwProbeRunner.run(listOf(shell))

        val reads = report.outcomes.filter { it.id in HwProbePlan.PROC_MV_READ_IDS }
        assertEquals(HwProbePlan.PROC_MV_READ_IDS, reads.map { it.id })
        for (o in reads) {
            assertEquals(o.id + " 的结论", HwProbeStatus.ReadEnoent, o.status)
            assertEquals(true, o.exists)
            val attempt = o.attempts.single()
            assertEquals(HwProbeDomain.Su, attempt.domain)
            assertTrue(attempt.errorText.contains("/proc/mv: No such file or directory"))
            assertFalse(attempt.readable)
        }
        assertTrue(shell.commands.contains("cat /proc/mv"))
        assertTrue(shell.commands.contains("sh -c 'cat /proc/mv'"))
        assertTrue(shell.commands.contains("dd if=/proc/mv bs=4096 count=1"))
        assertTrue(shell.commands.contains("od -c /proc/mv"))
    }

    @Test
    fun wirelessDomainReadsProcMvWhenInAppSuCannot() {
        val shells = HwProbeScenarios.nuwaWithWireless()
        val report = HwProbeRunner.run(shells)

        assertEquals("力晶半导体 Powerchip", report.ram.vendor.name)
        assertEquals("0x06", report.ram.vendor.rawCode)
        assertEquals(12.0, requireNotNull(report.ram.capacity.value?.nominalGb), 0.0)
        assertEquals(HwCapacityKind.Text, report.ram.capacity.value?.kind)
        assertNull("文本原值不换算成字节", report.ram.capacity.value?.bytes)

        assertEquals("东芝 Kioxia", report.rom.vendor.name)
        assertEquals("0x0198", report.rom.vendor.rawCode)
        assertEquals(512.0, requireNotNull(report.rom.capacity.value?.nominalGb), 0.0)
        assertEquals("THGJFJT2T85BAT0C", report.rom.model.value)
        assertEquals("0300", report.rom.firmware.value)
        assertTrue(requireNotNull(report.rom.vendor.source).contains("wireless-adb"))
        // U: 行给的是标称值；块设备的实际字节数另外记着
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES, report.rom.blockCapacity.value?.bytes)

        // su 域的失败原文仍然在明细里：不能因为应用内读不到就判定「不可读」
        val cat = outcome(report, HwProbePlan.PROC_MV_CAT_ID)
        assertEquals(2, cat.attempts.size)
        assertEquals(HwProbeDomain.Su, cat.attempts[0].domain)
        assertEquals(HwProbeStatus.ReadEnoent, cat.attempts[0].status)
        assertEquals(HwProbeDomain.Wireless, cat.winner?.domain)
        // 读到了就不再试后面的读法
        assertEquals(
            listOf(HwProbePlan.PROC_MV_CAT_ID),
            report.outcomes.filter { it.id in HwProbePlan.PROC_MV_READ_IDS }.map { it.id },
        )

        // 未授权的 Shizuku 只留一条自检，不为每条命令白跑
        val shizukuCheck = report.domainChecks.single { it.domain == HwProbeDomain.Shizuku }
        assertEquals(HwProbeStatus.LaunchFailed, shizukuCheck.status)
        assertEquals("未授权 Shizuku", shizukuCheck.errorText)
        assertTrue(shells[1].commands.isEmpty())
        assertTrue(shells[2].commands.contains("cat /proc/mv"))
    }

    @Test
    fun realDeviceReadsEverythingFromAppSu() {
        val report = reportOf(HwProbeScenarios.nuwaRealDevice())
        assertEquals("力晶半导体 Powerchip", report.ram.vendor.name)
        assertEquals("0x06", report.ram.vendor.rawCode)
        assertEquals(12.0, requireNotNull(report.ram.capacity.value?.nominalGb), 0.0)
        assertEquals("东芝 Kioxia", report.rom.vendor.name)
        assertEquals("0x0198", report.rom.vendor.rawCode)
        assertEquals("KIOXIA", report.rom.vendorText.value)
        assertEquals("THGJFJT2T85BAT0C", report.rom.model.value)
        assertEquals("0300", report.rom.firmware.value)
        assertEquals(HwProbeSummary("力晶半导体 Powerchip", "东芝 Kioxia"), report.summary())
    }

    @Test
    fun realDeviceShowsNominalAndBlockDeviceCapacity() {
        val report = reportOf(HwProbeScenarios.nuwaRealDevice())
        assertEquals(HwCapacityKind.Text, report.rom.capacity.value?.kind)
        assertEquals(512.0, requireNotNull(report.rom.capacity.value?.nominalGb), 0.0)
        assertEquals(HwCapacityKind.Sectors, report.rom.blockCapacity.value?.kind)
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES_13PRO, report.rom.blockCapacity.value?.bytes)

        val lines = HwProbeDiagnostics.romCapacityText(report.rom).lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("标称 512 GB（文本原值"))
        assertTrue(lines[0].contains("10^9 = 512,000,000,000 B"))
        assertTrue(lines[0].contains("/proc/mv"))
        assertTrue(lines[1].startsWith("实际块设备 509.3 GB（10^9）· 474.3 GiB（2^30）· 509,259,808,768 B"))
        assertTrue(lines[1].contains("/sys/block/sda/size"))
    }

    @Test
    fun vendorCodeShowsTheNormalizedValueOnly() {
        val report = reportOf(HwProbeScenarios.nuwaRealDevice())
        assertEquals("0x06", HwProbeDiagnostics.codeText(report.ram.vendor))
        assertEquals("0x0198", HwProbeDiagnostics.codeText(report.rom.vendor))

        // 原文与规范化写法不同时另注「原值」，不用「=」并列
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok("D: 0X6 12\nU: 0x198 512 M 1\n"))
                .handler(),
        )
        val odd = HwProbeRunner.run(listOf(shell))
        assertEquals("0x06（原值 0X6）", HwProbeDiagnostics.codeText(odd.ram.vendor))
        assertEquals("0x0198（原值 0x198）", HwProbeDiagnostics.codeText(odd.rom.vendor))
        assertFalse(HwProbeDiagnostics.codeText(odd.ram.vendor).contains("="))
    }

    @Test
    fun noMmcHostRecordsOneRowAndSkipsTheAttributes() {
        val shell = HwProbeScenarios.nuwaRealDevice()
        val report = HwProbeRunner.run(listOf(shell))

        val mmcRows = report.attempts.filter { it.path.contains("mmc_host") || it.path.contains("mmc*") }
        assertEquals("mmc 只留一条目录探测", 1, mmcRows.size)
        val row = mmcRows.single()
        assertEquals(HwProbePlan.MMC_HOST_LS_ID, row.id)
        assertEquals(HwProbeStatus.Missing, row.status)
        assertEquals("该机型无 mmc_host", row.note)
        assertTrue(shell.commands.none { it.contains("mmc*") })
        assertTrue(report.outcomes.none { it.id in HwProbePlan.MMC_IDS })
        assertTrue(HwProbeDiagnostics.build(report).contains("备注=该机型无 mmc_host"))
    }

    @Test
    fun dmesgIsFilteredAndRedactedBeforeItEntersTheReport() {
        val report = reportOf(HwProbeScenarios.nuwaRealDevice())
        val attempt = outcome(report, HwProbePlan.DMESG_ID).attempts.single()
        assertEquals(HwProbeStatus.Ok, attempt.status)
        // 整段内核日志不进报告：只留 dram / ddr / memory 行，IP / MAC 打码
        assertTrue(attempt.stdout.contains("DRAM: 12GB"))
        assertTrue(attempt.stdout.contains("memory: 11466456K"))
        assertTrue(attempt.stdout.contains("ddr thermal: sensor <IP> reported"))
        assertFalse(attempt.stdout.contains("192.168.5.7"))
        assertFalse(attempt.stdout.contains("117.128.103.4"))
        assertFalse(attempt.stdout.contains("02:00:00:44:55:66"))
        assertFalse(attempt.stdout.contains("wlan: connected"))
        assertFalse(attempt.stdout.contains("random: crng init done"))
        assertTrue("过滤后只有几行", attempt.stdout.length < 1_000)
        assertTrue(attempt.note.contains("已按关键字"))

        val text = HwProbeDiagnostics.build(report) + report.rawText()
        assertFalse(text.contains("192.168.5.7"))
        assertFalse(text.contains("117.128.103.4"))
        // 厂商不能从 dmesg 里猜
        assertTrue(report.sources.none { it.startsWith("dmesg") })
    }

    @Test
    fun inAppSuReadsProcMvDirectlyOnThe15Ultra() {
        val report = reportOf(HwProbeScenarios.fifteenUltra())
        assertEquals("力晶半导体 Powerchip", report.ram.vendor.name)
        assertEquals(16.0, requireNotNull(report.ram.capacity.value?.nominalGb), 0.0)
        assertEquals("海力士 SK hynix", report.rom.vendor.name)
        assertEquals("0x01ad", report.rom.vendor.rawCode)
        assertEquals("HN8T271EJKX152", report.rom.model.value)
        assertEquals("X004", report.rom.firmware.value)
        assertEquals("SKhynix", report.rom.vendorText.value)
        assertEquals(HwProbeSummary("力晶半导体 Powerchip", "海力士 SK hynix"), report.summary())
    }

    @Test
    fun shCatWinsWhenPlainCatFails() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                .onId(HwProbePlan.PROC_MV_SHCAT_ID, HwProbeResults.ok(HwProbeScenarios.PROC_MV_13PRO))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals("力晶半导体 Powerchip", report.ram.vendor.name)
        assertTrue(requireNotNull(report.ram.vendor.source).contains("sh -c cat"))
        assertEquals(HwProbeStatus.ReadEnoent, outcome(report, HwProbePlan.PROC_MV_CAT_ID).status)
        assertTrue(report.outcomes.none { it.id == HwProbePlan.PROC_MV_DD_ID || it.id == HwProbePlan.PROC_MV_OD_ID })
        assertTrue(shell.commands.none { it.startsWith("dd ") })
    }

    @Test
    fun missingNodesStopAtTheFirstDomain() {
        val shells = HwProbeScenarios.nuwaWithWireless()
        val report = HwProbeRunner.run(shells)
        val fwrev = outcome(report, HwProbePlan.SDA_FWREV_ID)
        assertEquals(HwProbeStatus.Missing, fwrev.status)
        assertEquals(false, fwrev.exists)
        assertEquals(1, fwrev.attempts.size)
        assertEquals(HwProbeDomain.Su, fwrev.attempts.single().domain)
        // 节点不存在时别的域一条命令都不多跑
        assertTrue(shells[2].commands.none { it.contains("fwrev") })
        assertTrue(shells[2].commands.none { it.contains("/proc/emmc") })
    }

    @Test
    fun allMissingShowsReasonsAndNoSources() {
        val report = reportOf(HwProbeScenarios.allMissing())
        assertTrue(report.anyDomain)
        assertTrue(report.sources.isEmpty())
        assertEquals(HwMissingReason.NodeMissing, report.ram.vendor.reason)
        assertEquals(HwMissingReason.NodeMissing, report.ram.capacity.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.vendor.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.vendorText.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.capacity.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.blockCapacity.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.model.reason)
        assertEquals(HwMissingReason.NodeMissing, report.rom.firmware.reason)
        assertFalse(report.rom.serialPresent)
        assertNull(report.summary())
        assertTrue(report.rawTexts.isEmpty())
        assertTrue(report.listings.isEmpty())

        val text = HwProbeDiagnostics.build(report)
        assertTrue(text.contains("未获取到可用来源"))
        assertTrue(text.contains("未获取（节点不存在）"))
        assertTrue(text.contains("没有读到任何内容"))
    }

    @Test
    fun noDomainRunsNothingButTheDomainChecks() {
        val shells = HwProbeScenarios.noDomain()
        val report = HwProbeRunner.run(shells)
        assertFalse(report.anyDomain)
        assertTrue(shells.all { shell -> shell.commands.all { it == "id -u" } })
        assertEquals(HwProbePlan.probeSpecs.size, report.outcomes.size)
        assertTrue(report.outcomes.all { it.status == HwProbeStatus.NoRoot })
        assertEquals(3, report.domainChecks.size)
        assertEquals(HwMissingReason.NoRoot, report.ram.vendor.reason)
        assertEquals(HwMissingReason.NoRoot, report.rom.capacity.reason)
        assertNull(report.summary())

        val text = HwProbeDiagnostics.build(report)
        assertTrue(text.contains("未获取（无 root）"))
        assertTrue(text.contains("不可用(su: not found)"))
        assertTrue(text.contains("不可用(未安装 Shizuku)"))
        assertTrue(text.contains("不可用(无线调试未连接)"))
    }

    @Test
    fun meminfoIsReducedToTheMemTotalLine() {
        val report = reportOf(HwProbeScenarios.nuwaSysfsOnly())
        assertTrue(report.rawTexts.any { it.label.startsWith("dmesg") && it.text.contains("DRAM: 12GB") })
        val meminfo = report.rawTexts.first { it.label.startsWith("/proc/meminfo") }
        assertEquals("MemTotal:       11466456 kB", meminfo.text)
        assertFalse(meminfo.text.contains("MemFree"))
    }

    @Test
    fun mmcNodesAreRecordedButNeverUsedForRom() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(
                    HwProbePlan.MMC_HOST_LS_ID,
                    HwProbeResults.ok("total 0\ndrwxr-xr-x 3 root root 0 2026-12-04 21:22 mmc0\n"),
                )
                .onId(
                    HwProbePlan.MMC_LS_ID,
                    HwProbeResults.ok(
                        "total 0\n-r--r--r-- 1 root root 4096 2026-12-04 21:22 name\n" +
                            "-r--r--r-- 1 root root 4096 2026-12-04 21:22 manfid\n",
                    ),
                )
                .onId(HwProbePlan.MMC_NAME_ID, HwProbeResults.ok("SDABC\n"))
                .onId(HwProbePlan.MMC_MANFID_ID, HwProbeResults.ok("0x000003\n"))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        // 分不清是板载 eMMC 还是外插 TF 卡：一律不并入 ROM 字段
        assertNull(report.rom.model.value)
        assertEquals(HwMissingReason.NodeMissing, report.rom.model.reason)
        assertTrue(report.rawTexts.any { it.text == "SDABC" })
        assertTrue(report.listings.any { it.path == HwProbePlan.MMC_GLOB && it.names.contains("manfid") })
        // mmc_host 存在时照常逐个属性探测，备注为空
        val host = report.attempts.single { it.id == HwProbePlan.MMC_HOST_LS_ID }
        assertEquals(HwProbeStatus.Ok, host.status)
        assertEquals("", host.note)
    }

    @Test
    fun inquiryIsTheFallbackWhenAttributesAreMissing() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(
                    HwProbePlan.SDA_DEVICE_LS_ID,
                    HwProbeResults.ok("total 0\n-r--r--r-- 1 root root 4096 2026-12-04 21:22 inquiry\n"),
                )
                .onId(
                    HwProbePlan.SDA_INQUIRY_ID,
                    HwProbeResults.ok(HwProbeScenarios.inquiryOd("KIOXIA", "THGJFJT2T85BAT0C", "0300")),
                )
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals("KIOXIA", report.rom.vendorText.value)
        assertEquals("THGJFJT2T85BAT0C", report.rom.model.value)
        assertEquals("0300", report.rom.firmware.value)
        assertTrue(requireNotNull(report.rom.model.source).contains("inquiry"))
        assertTrue(requireNotNull(report.rom.firmware.source).contains("inquiry"))
    }

    @Test
    fun capacityFallsBackFromSectorsToBlockdev() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.BLOCKDEV_LS_ID, HwProbeResults.ok("brw------- 1 root root 8, 0 2026-12-04 21:22 /dev/block/sda\n"))
                .onId(HwProbePlan.BLOCKDEV_ID, HwProbeResults.ok("512110190592\n"))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals(HwCapacityKind.Blockdev, report.rom.capacity.value?.kind)
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES, report.rom.capacity.value?.bytes)
        assertEquals(HwCapacityKind.Blockdev, report.rom.blockCapacity.value?.kind)
        assertEquals(HwProbeScenarios.SDA_SIZE_BYTES, report.rom.blockCapacity.value?.bytes)
    }

    @Test
    fun timeoutsAreRecorded() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = { command ->
                when (command) {
                    "ls -l /proc/meminfo" -> HwProbeResults.ok("-r--r--r-- 1 root root 0 2026-12-04 21:22 /proc/meminfo\n")
                    "cat /proc/meminfo" -> HwShellResult(timedOut = true)
                    else -> HwProbeResults.missingFor(command)
                }
            },
        )
        val report = HwProbeRunner.run(listOf(shell))
        val mem = outcome(report, HwProbePlan.MEMINFO_ID)
        assertEquals(HwProbeStatus.Timeout, mem.status)
        assertTrue(mem.failureText.contains("超时"))
        assertEquals(HwMissingReason.Timeout, report.ram.capacity.reason)
    }

    @Test
    fun unknownVendorCodeIsKeptAndNotNamed() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok("D: 0x1f 8\nU: 0x0199 256 XYZ 0100\n"))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals("0x1f", report.ram.vendor.rawCode)
        assertEquals(0x1f, report.ram.vendor.code)
        assertNull("映射表里没有的代码不能给名字", report.ram.vendor.name)
        assertNull(report.rom.vendor.name)
        assertEquals("未知厂商 (0x1f)", HwVendorCodes.displayName(HwVendorKind.Dram, "0x1f", 0x1f))
        assertTrue(HwProbeDiagnostics.vendorText(report.rom.vendor).contains("未知厂商 (0x0199)"))
        assertEquals("0x0199", HwProbeDiagnostics.codeText(report.rom.vendor))
    }

    @Test
    fun illegalCodeIsAParseFailureButCapacitySurvives() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok("D: 6 12\nU: 0xZZ 512 M 1\n"))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals("6", report.ram.vendor.rawCode)
        assertNull(report.ram.vendor.code)
        assertEquals(HwMissingReason.ParseFailed, report.ram.vendor.reason)
        assertEquals(12.0, requireNotNull(report.ram.capacity.value?.nominalGb), 0.0)
        assertEquals(HwMissingReason.ParseFailed, report.rom.vendor.reason)
        assertEquals(512.0, requireNotNull(report.rom.capacity.value?.nominalGb), 0.0)
    }

    @Test
    fun textWithoutEntriesIsAParseFailure() {
        val shell = FakeHwProbeShell(
            HwProbeDomain.Su,
            uid = "0",
            handler = HwProbeScenario()
                .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok("garbage without entries\n"))
                .handler(),
        )
        val report = HwProbeRunner.run(listOf(shell))
        assertEquals(HwMissingReason.ParseFailed, report.ram.vendor.reason)
        assertTrue(report.ram.vendor.detail.contains("D: / U:"))
    }

    @Test
    fun serialValueNeverLeavesTheReport() {
        val report = reportOf(HwProbeScenarios.nuwaSysfsOnly())
        assertTrue(report.rom.serialPresent)
        val text = HwProbeDiagnostics.build(report) + report.rawText()
        assertFalse(text.contains("TESTSERIAL0001"))
        assertTrue(text.contains("已隐藏（敏感字段"))
    }

    @Test
    fun everyExecutedCommandComesFromThePlan() {
        val shells = HwProbeScenarios.nuwaWithWireless()
        HwProbeRunner.run(shells)
        val planned = HwProbePlan.specs.map { it.command }.toSet() + HwProbePlan.ROOT_CHECK_COMMAND
        for (shell in shells) {
            for (command in shell.commands) {
                assertTrue("计划外的命令：" + command, command in planned)
            }
        }
    }

    @Test
    fun aThrowingDomainDoesNotBreakTheProbe() {
        val exploding = object : HwProbeShell {
            override val domain: HwProbeDomain = HwProbeDomain.Su
            override fun exec(command: String, timeoutMs: Long): HwShellResult = throw IllegalStateException("boom")
        }
        val report = HwProbeRunner.run(listOf(exploding))
        assertFalse(report.anyDomain)
        assertEquals("boom", report.domainChecks.single().errorText)
    }
}
