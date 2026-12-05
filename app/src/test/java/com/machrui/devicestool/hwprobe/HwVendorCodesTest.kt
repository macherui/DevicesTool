package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 厂商代码映射表：每条都有出处（实测 / 公开资料 + URL）；查不到一律「未知厂商」并保留原值。 */
class HwVendorCodesTest {

    @Test
    fun tableIsKeyedByDeviceKindAndCode() {
        assertEquals(HwVendorKind.values().toSet(), HwVendorCodes.table.keys)
        for ((kind, byCode) in HwVendorCodes.table) {
            assertTrue(kind.label + " 子表不能为空", byCode.isNotEmpty())
            for ((code, entry) in byCode) {
                assertEquals(kind, entry.kind)
                assertEquals(code, entry.code)
            }
        }
        assertEquals(HwVendorCodes.entries.size, HwVendorCodes.table.values.sumOf { it.size })
    }

    @Test
    fun everyEntryStatesItsProvenance() {
        for (entry in HwVendorCodes.entries) {
            assertTrue("条目必须写明来源说明：" + entry.displayName, entry.source.isNotBlank())
            assertTrue(entry.sourceText().startsWith(entry.provenance.label))
        }
        assertTrue(HwVendorCodes.entries.any { it.provenance == HwVendorProvenance.Measured })
        assertTrue(HwVendorCodes.entries.any { it.provenance == HwVendorProvenance.Public })
    }

    @Test
    fun publicEntriesCarryAVerifiableUrl() {
        val public = HwVendorCodes.entries.filter { it.provenance == HwVendorProvenance.Public }
        assertTrue(public.isNotEmpty())
        for (entry in public) {
            val url = requireNotNull(entry.sourceUrl) { "公开资料条目必须带来源 URL：" + entry.displayName }
            assertTrue(url.startsWith("https://"))
        }
    }

    @Test
    fun measuredEntriesAreExactlyTheFiveRealDeviceHits() {
        val measured = HwVendorCodes.entries
            .filter { it.provenance == HwVendorProvenance.Measured }
            .map { it.kind.label + " " + HwVendorCodes.hex(it.code) }
            .sorted()
        assertEquals(listOf("DRAM 0x01", "DRAM 0x06", "UFS 0x0198", "UFS 0x01ad", "UFS 0x01ce"), measured)
    }

    @Test
    fun dram0x01IsSamsungMeasuredOnTheK50() {
        val entry = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x01))
        assertEquals("三星 Samsung", entry.displayName)
        assertEquals(HwVendorProvenance.Measured, entry.provenance)
        assertTrue(entry.source.contains("Redmi K50"))
        assertTrue(entry.source.contains("rubens"))
    }

    @Test
    fun ufs0x01ceIsSamsungMeasuredOnTheK50() {
        val entry = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x01CE))
        assertEquals("三星 Samsung", entry.displayName)
        assertEquals(HwVendorProvenance.Measured, entry.provenance)
        assertTrue(entry.source.contains("Redmi K50"))
        assertTrue(entry.source.contains("KLUEG8UHGC-B0E1"))
        assertEquals(HwVendorCodes.LINUX_UFS_QUIRKS_URL, entry.sourceUrl)
    }

    @Test
    fun dram0x06IsPowerchip() {
        val entry = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x06))
        assertEquals("力晶半导体 Powerchip", entry.displayName)
        assertTrue(entry.source.contains("13 Pro"))
        assertTrue(entry.source.contains("15 Ultra"))
    }

    @Test
    fun ufs0x0198IsKioxia() {
        val entry = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0198))
        assertEquals("东芝 Kioxia", entry.displayName)
        assertTrue(entry.source.contains("13 Pro"))
    }

    @Test
    fun ufs0x01adIsSkHynix() {
        // 0x01ad 与 0x1AD 是同一个数：大小写、前导零都不影响查表
        assertEquals("海力士 SK hynix", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x01AD)).displayName)
        assertEquals("海力士 SK hynix", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x1ad)).displayName)
    }

    @Test
    fun publicUfsEntriesAreMicronAndWdc() {
        val micron = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x012C))
        assertEquals("镁光 Micron", micron.displayName)
        assertEquals(HwVendorProvenance.Public, micron.provenance)
        assertTrue(micron.source.contains("UFS_VENDOR_MICRON"))
        assertEquals(HwVendorCodes.LINUX_UFS_QUIRKS_URL, micron.sourceUrl)

        val wdc = requireNotNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0145))
        assertEquals("闪迪/西部数据 SanDisk/WD", wdc.displayName)
        assertEquals(HwVendorProvenance.Public, wdc.provenance)
        assertTrue(wdc.source.contains("UFS_VENDOR_WDC"))
    }

    @Test
    fun emmcMidsComeFromThePublicTable() {
        assertEquals("三星 Samsung", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x15)).displayName)
        assertEquals("镁光 Micron", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x13)).displayName)
        assertEquals("东芝 Kioxia", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x11)).displayName)
        assertEquals("闪迪/西部数据 SanDisk/WD", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x45)).displayName)
        assertEquals("长江存储 YMTC", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x9b)).displayName)
        assertEquals("江波龙 Foresee", requireNotNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x88)).displayName)
        val emmc = HwVendorCodes.entries.filter { it.kind == HwVendorKind.Emmc }
        assertTrue(emmc.all { it.provenance == HwVendorProvenance.Public })
        assertTrue(emmc.all { it.sourceUrl == HwVendorCodes.EDK2_MMC_MID_URL })
    }

    @Test
    fun unknownCodesAreNotMapped() {
        assertNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x07))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0199))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x00))
        // 没核实过的代码不能因为「看起来像某家」就进表
        assertNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0129))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x02C))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Emmc, 0x90))
    }

    @Test
    fun codeSpacesDoNotLeakIntoEachOther() {
        assertNull("0x06 是 DRAM 的代码，不能拿来当 UFS", HwVendorCodes.lookup(HwVendorKind.Ufs, 0x06))
        assertNull("0x0198 是 UFS 的代码，不能拿来当 DRAM", HwVendorCodes.lookup(HwVendorKind.Dram, 0x0198))
        assertNull("eMMC 的 0x15 不是 DRAM 的代码", HwVendorCodes.lookup(HwVendorKind.Dram, 0x15))
        assertNull("DRAM 的 0x01 不是 eMMC 的 MID", HwVendorCodes.lookup(HwVendorKind.Emmc, 0x01))
    }

    @Test
    fun unknownCodeKeepsItsRawValueInTheDisplayName() {
        assertEquals("未知厂商 (0x1f)", HwVendorCodes.displayName(HwVendorKind.Dram, "0x1f", 0x1f))
        assertEquals("未知厂商 (0x0199)", HwVendorCodes.displayName(HwVendorKind.Ufs, "0x0199", 0x0199))
        // 解析不出数值时也照样保留原值
        assertEquals("未知厂商 (0xZZ)", HwVendorCodes.displayName(HwVendorKind.Dram, "0xZZ", null))
    }

    @Test
    fun tableTextMentionsEveryEntryWithNormalizedCodesAndProvenance() {
        val text = HwVendorCodes.tableText()
        for (entry in HwVendorCodes.entries) {
            val head = entry.kind.label + " " + HwVendorCodes.hex(entry.code) + " → " + entry.displayName
            assertTrue("表里缺一条：" + head, text.contains(head))
            assertTrue(text.contains(entry.provenance.label))
        }
        assertTrue(text.contains("DRAM 0x06 → 力晶半导体 Powerchip"))
        assertTrue(text.contains("UFS 0x0198 → 东芝 Kioxia"))
        assertTrue(text.contains("UFS 0x01ad → 海力士 SK hynix"))
        assertTrue(text.contains("DRAM 0x01 → 三星 Samsung"))
        assertTrue(text.contains("UFS 0x01ce → 三星 Samsung"))
        assertTrue(text.contains("公开资料（未在本机验证）"))
        // 诊断版带来源 URL
        assertTrue(text.contains(HwVendorCodes.LINUX_UFS_QUIRKS_URL))
        assertEquals(HwVendorCodes.entries.size, text.split(" → ").size - 1)
    }

    @Test
    fun compactTableTextKeepsProvenanceButDropsSourcesAndUrls() {
        val compact = HwVendorCodes.compactTableText()
        assertFalse(compact.contains("https://"))
        assertFalse(compact.contains("Redmi K50"))
        assertTrue(compact.contains("实测"))
        assertTrue(compact.contains("公开资料（未在本机验证）"))
        assertEquals(HwVendorCodes.entries.size, compact.split(" → ").size - 1)
        for (entry in HwVendorCodes.entries) {
            val head = entry.kind.label + " " + HwVendorCodes.hex(entry.code) + " → " + entry.displayName
            assertTrue("紧凑表缺一条：" + head, compact.contains(head))
        }
    }

    @Test
    fun hexIsNormalizedToAnEvenNumberOfDigits() {
        assertEquals("0x06", HwVendorCodes.hex(0x06))
        assertEquals("0x0198", HwVendorCodes.hex(0x0198))
        assertEquals("0x01ad", HwVendorCodes.hex(0x1ad))
        assertEquals("0x1f", HwVendorCodes.hex(0x1f))
        assertEquals("0x0199", HwVendorCodes.hex(0x0199))
        assertEquals("0x00", HwVendorCodes.hex(0))
        assertEquals("0x012c", HwVendorCodes.hex(0x12C))
    }

    // ———— resolve：代码表优先，表外的代码才按型号前缀推断 ————

    @Test
    fun codeTableHitIsNotOverriddenByTheModelPrefix() {
        // 代码表说东芝、型号前缀说三星：以代码表为准，并把冲突写进说明
        val resolved = HwVendorCodes.resolve(HwVendorKind.Ufs, 0x0198, "0x0198", "KLUEG8UHGC-B0E1")
        assertEquals("东芝 Kioxia", resolved.name)
        assertEquals(HwVendorBasis.CodeTable, resolved.basis)
        assertTrue(resolved.note.contains("以代码表为准"))
        assertTrue(resolved.note.contains("三星 Samsung"))
    }

    @Test
    fun codeTableHitWithoutConflictKeepsTheTableSource() {
        val resolved = HwVendorCodes.resolve(HwVendorKind.Ufs, 0x0198, "0x0198", "THGJFJT2T85BAT0C")
        assertEquals("东芝 Kioxia", resolved.name)
        assertEquals(HwVendorBasis.CodeTable, resolved.basis)
        assertTrue(resolved.note.contains("13 Pro 实测"))
        assertFalse(resolved.note.contains("以代码表为准"))
    }

    @Test
    fun unknownCodeFallsBackToTheModelPrefix() {
        val resolved = HwVendorCodes.resolve(HwVendorKind.Ufs, 0x0199, "0x0199", "KLUEG8UHGC-B0E1")
        assertEquals("三星 Samsung", resolved.name)
        assertEquals(HwVendorBasis.ModelPrefix, resolved.basis)
        assertTrue(resolved.note.contains("代码 0x0199 未知，按型号前缀推断为 三星 Samsung"))
        assertNull(resolved.entry)
        assertNotNull(resolved.prefix)
    }

    @Test
    fun unknownCodeAndUnknownModelStayUnknown() {
        val resolved = HwVendorCodes.resolve(HwVendorKind.Ufs, 0x0199, "0x0199", "XYZ")
        assertNull(resolved.name)
        assertEquals(HwVendorBasis.Unknown, resolved.basis)
        assertEquals("映射表里没有这个代码", resolved.note)
        // DRAM 没有型号：永远只能靠代码表
        assertNull(HwVendorCodes.resolve(HwVendorKind.Dram, 0x1f, "0x1f", null).name)
    }

    @Test
    fun unparsableCodeIsNeverInferred() {
        // 代码解析不出来是「解析失败」，不是「代码未知」：不能拿型号去猜
        val resolved = HwVendorCodes.resolve(HwVendorKind.Ufs, null, "0xZZ", "KLUEG8UHGC-B0E1")
        assertNull(resolved.name)
        assertEquals(HwVendorBasis.Unknown, resolved.basis)
    }
}
