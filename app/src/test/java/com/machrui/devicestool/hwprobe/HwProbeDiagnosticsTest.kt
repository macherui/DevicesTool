package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 诊断信息拼接：每一行都来自真实探测结果，敏感字段与整段内核日志都不进文本。 */
class HwProbeDiagnosticsTest {

    private val report: HwProbeReport = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly()))
    private val real: HwProbeReport = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaRealDevice()))

    @Test
    fun containsEveryAttemptAndEverySection() {
        val text = HwProbeDiagnostics.build(report)
        for (section in listOf("== 数据来源 ==", "== RAM ==", "== ROM ==", "== 原始内容 ==", "== 目录项（ls）==", "== 探测明细 ==")) {
            assertTrue("缺分区：" + section, text.contains(section))
        }
        assertTrue(text.startsWith("[DevicesTool] RAM/ROM 厂商探测诊断"))
        for (attempt in report.attempts) {
            assertTrue("缺一行：" + attempt.id, text.contains(HwProbeDiagnostics.attemptLine(attempt)))
        }
        // 执行域自检排在最前面
        assertTrue(text.contains("[域] app-su（应用内 su -c） | id -u | app-su（应用内 su -c） | 存在=未知 | 可读=是 | 退出码=0"))
    }

    @Test
    fun headerAndTimestampAppearOnlyWhenGiven() {
        val plain = HwProbeDiagnostics.build(report)
        assertFalse(plain.contains("设备:"))
        assertFalse(plain.contains("时间:"))
        val full = HwProbeDiagnostics.build(report, "Xiaomi 13 Pro · Android 15 (API 35)", "2026-12-04 21:22:33")
        assertTrue(full.contains("设备: Xiaomi 13 Pro · Android 15 (API 35)"))
        assertTrue(full.contains("时间: 2026-12-04 21:22:33"))
    }

    @Test
    fun previewsAreCappedAtTwoHundredChars() {
        assertEquals(200, HwProbeDiagnostics.PREVIEW_LIMIT)
        val preview = HwProbeDiagnostics.preview("x".repeat(500))
        assertTrue(preview.startsWith("x".repeat(200)))
        assertTrue(preview.contains("共 500 字符"))
        assertEquals("a⏎b", HwProbeDiagnostics.preview("a\nb"))
        assertEquals("", HwProbeDiagnostics.preview("   \n "))
        assertEquals("abc", HwProbeDiagnostics.preview("abc", 3))
    }

    @Test
    fun sensitiveOutputPreviewIsNull() {
        val serial = report.attempts.first { it.id == HwProbePlan.SDA_SERIAL_ID }
        assertNull(HwProbeDiagnostics.outputPreview(serial))
        assertNotNull(HwProbeDiagnostics.outputPreview(report.attempts.first { it.id == HwProbePlan.SDA_MODEL_ID }))
    }

    @Test
    fun directoryListingsAreRecordedInFull() {
        val text = HwProbeDiagnostics.build(report)
        assertTrue(
            text.contains("/sys/block/sda/device/: vendor, model, rev, inquiry, serial, unit_descriptor, subsystem"),
        )
        assertTrue(text.contains("/sys/block: dm-0, dm-1, sda, sda1"))
    }

    @Test
    fun capacityTextShowsBothUnits() {
        val text = HwProbeDiagnostics.capacityText(report.rom.capacity)
        assertTrue(text.contains("512.1 GB（10^9）"))
        assertTrue(text.contains("476.9 GiB（2^30）"))
        assertTrue(text.contains("512,110,190,592 B"))
        assertTrue(text.contains("扇区数×512"))
    }

    @Test
    fun nominalCapacityTextDoesNotPickAUnit() {
        val wireless = HwProbeRunner.run(HwProbeScenarios.nuwaWithWireless())
        val text = HwProbeDiagnostics.capacityText(wireless.ram.capacity)
        assertTrue(text.startsWith("标称 12 GB（文本原值"))
        assertTrue(text.contains("10^9 = 12,000,000,000 B"))
        assertTrue(text.contains("2^30 = 12,884,901,888 B"))
    }

    @Test
    fun romCapacityListsNominalAndBlockDeviceWithTheirSources() {
        val text = HwProbeDiagnostics.romCapacityText(real.rom)
        val lines = text.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("标称 512 GB（文本原值"))
        assertTrue(lines[0].endsWith("来源：/proc/mv（cat · app-su（应用内 su -c））"))
        assertTrue(lines[1].startsWith("实际块设备 509.3 GB（10^9）"))
        assertTrue(lines[1].contains("509,259,808,768 B"))
        assertTrue(lines[1].endsWith("来源：/sys/block/sda/size（扇区数×512）"))
        // 没有 U: 行时只有块设备一个口径，不重复列
        assertEquals(HwProbeDiagnostics.capacityText(report.rom.capacity), HwProbeDiagnostics.romCapacityText(report.rom))
    }

    @Test
    fun vendorAndCodeTexts() {
        assertTrue(HwProbeDiagnostics.vendorText(report.ram.vendor).startsWith("未获取（存在但 read 返回 ENOENT）"))
        assertEquals("KIOXIA（/sys/block/sda/device/vendor）", HwProbeDiagnostics.fieldText(report.rom.vendorText))
        assertTrue(HwProbeDiagnostics.codeText(report.rom.vendor).startsWith("未获取（该来源不提供此字段）"))
        assertTrue(HwProbeDiagnostics.missingText(null, "").startsWith("未获取（未知原因）"))
        assertEquals("未获取（节点不存在）：ls 报错", HwProbeDiagnostics.missingText(HwMissingReason.NodeMissing, "ls 报错"))
    }

    @Test
    fun codeTextShowsTheNormalizedValueOnly() {
        assertEquals("0x06", HwProbeDiagnostics.codeText(real.ram.vendor))
        assertEquals("0x0198", HwProbeDiagnostics.codeText(real.rom.vendor))
        // 不再用「=」并列
        assertFalse(HwProbeDiagnostics.codeText(real.ram.vendor).contains("="))
        assertFalse(HwProbeDiagnostics.codeText(real.rom.vendor).contains("="))
    }

    @Test
    fun attemptLineFormat() {
        val cat = report.attempts.first { it.id == HwProbePlan.PROC_MV_CAT_ID }
        assertEquals(
            "[RAM] /proc/mv | cat | app-su（应用内 su -c） | 存在=是 | 可读=否 | 退出码=1 | " +
                "错误=cat: /proc/mv: No such file or directory | 输出=（空）",
            HwProbeDiagnostics.attemptLine(cat),
        )
        val model = report.attempts.first { it.id == HwProbePlan.SDA_MODEL_ID }
        assertTrue(HwProbeDiagnostics.attemptLine(model).endsWith("输出=THGJFJT2T85BAT0C"))
    }

    @Test
    fun dmesgLineIsFilteredAndAnnotated() {
        val attempt = real.attempts.first { it.id == HwProbePlan.DMESG_ID }
        val line = HwProbeDiagnostics.attemptLine(attempt)
        assertTrue(line.contains("输出=[    0.000000] DRAM: 12GB LPDDR5X⏎"))
        assertTrue(line.contains("备注=dmesg 已按关键字 dram / ddr / memory 过滤"))
        assertFalse(line.contains("192.168.5.7"))
        assertFalse(line.contains("wlan"))
        assertFalse(line.contains("rmnet"))
        val preview = requireNotNull(HwProbeDiagnostics.outputPreview(attempt))
        assertFalse(preview.contains("192.168.5.7"))
        assertTrue(real.rawText().contains("dmesg（dmesg · app-su（应用内 su -c） · 已按关键字过滤）"))
    }

    @Test
    fun mmcHostLineCarriesTheNote() {
        val mmc = real.attempts.filter { it.path.contains("mmc_host") || it.path.contains("mmc*") }
        assertEquals(1, mmc.size)
        val line = HwProbeDiagnostics.attemptLine(mmc.single())
        assertTrue(line.startsWith("[ROM] /sys/class/mmc_host | ls -l |"))
        assertTrue(line.endsWith("备注=该机型无 mmc_host"))
    }

    @Test
    fun noRootDiagnostics() {
        val none = HwProbeRunner.run(HwProbeScenarios.noDomain())
        val text = HwProbeDiagnostics.build(none)
        assertTrue(text.contains("未获取到可用来源"))
        assertTrue(text.contains("未获取（无 root）"))
        assertTrue(text.contains("[RAM] /proc/mv | cat | 无 | 存在=未知 | 可读=否"))
    }

    /** 13 Pro 真机实测（应用内 su 能读到 /proc/mv）的诊断样例：打印全文，方便用户复制回传时对照格式。 */
    @Test
    fun sampleDiagnosticsForThe13Pro() {
        val text = HwProbeDiagnostics.build(real, "Xiaomi 13 Pro · Android 15 (API 35)", "2026-12-05 00:10:00")
        println("[hwprobe-sample]\n" + text)
        assertTrue(text.contains("厂商: 力晶半导体 Powerchip"))
        assertTrue(text.contains("厂商代码: 0x06"))
        assertTrue(text.contains("容量: 标称 12 GB（文本原值"))
        assertTrue(text.contains("厂商: 东芝 Kioxia"))
        assertTrue(text.contains("厂商代码: 0x0198"))
        assertTrue(text.contains("实际块设备 509.3 GB（10^9）· 474.3 GiB（2^30）· 509,259,808,768 B"))
        assertTrue(text.contains("型号: THGJFJT2T85BAT0C"))
        assertTrue(text.contains("固件版本: 0300"))
        assertTrue(text.contains("D: 0x06 12"))
        assertTrue(text.contains("U: 0x0198 512 THGJFJT2T85BAT0C 0300"))
        assertTrue(text.contains("备注=该机型无 mmc_host"))
        assertFalse(text.contains("192.168.5.7"))
        assertFalse(text.contains("117.128.103.4"))
        assertFalse(text.contains("TESTSERIAL0001"))
    }
}
