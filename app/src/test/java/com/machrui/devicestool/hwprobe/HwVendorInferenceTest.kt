package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 厂商识别整条链路：代码表命中 / 按型号前缀推断 / 冲突以代码表为准 / 完全未知保留原值。 */
class HwVendorInferenceTest {

    private fun reportOf(procMv: String): HwProbeReport = HwProbeRunner.run(
        listOf(
            FakeHwProbeShell(
                HwProbeDomain.Su,
                uid = "0",
                handler = HwProbeScenario()
                    .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
                    .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok(procMv))
                    .handler(),
            ),
        ),
    )

    @Test
    fun k50SamsungHitsTheCodeTableOnBothSides() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.k50Samsung()))
        assertEquals("三星 Samsung", report.ram.vendor.name)
        assertEquals("0x01", report.ram.vendor.rawCode)
        assertEquals(HwVendorBasis.CodeTable, report.ram.vendor.basis)
        assertEquals("三星 Samsung", report.rom.vendor.name)
        assertEquals("0x01ce", report.rom.vendor.rawCode)
        assertEquals(HwVendorBasis.CodeTable, report.rom.vendor.basis)
        assertEquals("KLUEG8UHGC-B0E1", report.rom.model.value)
        assertEquals("0700", report.rom.firmware.value)
        assertEquals(HwProbeSummary("三星 Samsung", "三星 Samsung"), report.summary())

        val text = HwProbeDiagnostics.build(report)
        assertTrue(text.contains("厂商: 三星 Samsung"))
        assertTrue(text.contains("厂商代码: 0x01"))
        assertTrue(text.contains("厂商代码: 0x01ce"))
        assertTrue(text.contains("U: 0x01ce 256 KLUEG8UHGC-B0E1 0700"))
    }

    @Test
    fun unknownCodeIsInferredFromTheModelPrefixAndMarkedEverywhere() {
        val report = reportOf("D: 0x1f 8\nU: 0x0199 256 MTFC128GAOUEJP 0100\n")
        // DRAM 没有型号：只能靠代码表 → 仍然未知并保留原值
        assertNull(report.ram.vendor.name)
        assertEquals("0x1f", report.ram.vendor.rawCode)

        assertEquals("镁光 Micron", report.rom.vendor.name)
        assertEquals(HwVendorBasis.ModelPrefix, report.rom.vendor.basis)
        assertEquals("0x0199", report.rom.vendor.rawCode)
        val line = HwProbeDiagnostics.vendorText(report.rom.vendor)
        assertTrue(line.contains("按型号前缀推断"))
        assertTrue(line.contains("代码 0x0199 未知，按型号前缀推断为 镁光 Micron"))
        // 主页摘要也带标注，不让推断的名字看起来像实测结论
        assertEquals("镁光 Micron（按型号前缀推断）", report.summary()?.romVendor)
        // 原始代码照留
        assertEquals("0x0199", HwProbeDiagnostics.codeText(report.rom.vendor))
    }

    @Test
    fun codeTableWinsWhenTheModelPrefixDisagrees() {
        val report = reportOf("D: 0x06 12\nU: 0x0198 512 KLUEG8UHGC-B0E1 0700\n")
        assertEquals("东芝 Kioxia", report.rom.vendor.name)
        assertEquals(HwVendorBasis.CodeTable, report.rom.vendor.basis)
        val detail = requireNotNull(report.rom.vendor.detail)
        assertTrue(detail.contains("以代码表为准"))
        assertTrue(detail.contains("三星 Samsung"))
        assertEquals("东芝 Kioxia", report.summary()?.romVendor)
    }

    @Test
    fun completelyUnknownKeepsTheRawCode() {
        val report = reportOf("D: 0x1f 8\nU: 0x0199 256 XYZ 0100\n")
        assertNull(report.ram.vendor.name)
        assertNull(report.rom.vendor.name)
        assertEquals(HwVendorBasis.Unknown, report.rom.vendor.basis)
        assertTrue(HwProbeDiagnostics.vendorText(report.rom.vendor).contains("未知厂商 (0x0199)"))
        assertEquals("未知厂商 (0x1f)", HwVendorCodes.displayName(HwVendorKind.Dram, "0x1f", 0x1f))
        assertEquals("0x0199", HwProbeDiagnostics.codeText(report.rom.vendor))
    }

    @Test
    fun everyPrefixVendorIsInferredWhenTheCodeIsUnknown() {
        val cases = mapOf(
            "KLUEG8UHGC-B0E1" to "三星 Samsung",
            "HN8T271EJKX152" to "海力士 SK hynix",
            "THGJFJT2T85BAT0C" to "东芝 Kioxia",
            "MTFC128GAOUEJP" to "镁光 Micron",
            "SDINF1AH-128G" to "闪迪/西部数据 SanDisk/WD",
            "YMTC-128G" to "长江存储 YMTC",
            "FNS128G-C1A" to "江波龙 Foresee",
        )
        for ((model, expected) in cases) {
            val report = reportOf("D: 0x1f 8\nU: 0x0999 256 " + model + " 0100\n")
            assertEquals(model, expected, report.rom.vendor.name)
            assertEquals(model, HwVendorBasis.ModelPrefix, report.rom.vendor.basis)
        }
    }

    @Test
    fun diagnosticsCarryTheFullTableWithProvenanceAndThePrefixTable() {
        val text = HwProbeDiagnostics.build(reportOf(HwProbeScenarios.PROC_MV_K50))
        assertTrue(text.contains("厂商代码映射表: "))
        assertTrue(text.contains("型号前缀表: "))
        assertTrue(text.contains("实测"))
        assertTrue(text.contains("公开资料（未在本机验证）"))
        assertTrue(text.contains("若显示未知厂商，请把诊断信息发回以便补充"))
        for (entry in HwVendorCodes.entries) {
            val head = entry.kind.label + " " + HwVendorCodes.hex(entry.code) + " → " + entry.displayName
            assertTrue("诊断的映射表缺一条：" + head, text.contains(head))
        }
    }
}
