package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 厂商代码映射表：只有实测出处的条目；查不到一律「未知厂商」并保留原值。 */
class HwVendorCodesTest {

    @Test
    fun tableHasExactlyTheMeasuredEntries() {
        assertEquals(3, HwVendorCodes.entries.size)
        assertTrue(
            "每一条都必须写明实测出处",
            HwVendorCodes.entries.all { it.source.contains("实测") },
        )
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
    fun unknownCodesAreNotMapped() {
        assertNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x07))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0199))
        assertNull(HwVendorCodes.lookup(HwVendorKind.Dram, 0x00))
        // 没实测过的代码不能因为「看起来像某家」就进表
        assertNull(HwVendorCodes.lookup(HwVendorKind.Ufs, 0x0129))
    }

    @Test
    fun unknownCodeKeepsItsRawValueInTheDisplayName() {
        assertEquals("未知厂商 (0x1f)", HwVendorCodes.displayName(HwVendorKind.Dram, "0x1f", 0x1f))
        assertEquals("未知厂商 (0x0199)", HwVendorCodes.displayName(HwVendorKind.Ufs, "0x0199", 0x0199))
        // 解析不出数值时也照样保留原值
        assertEquals("未知厂商 (0xZZ)", HwVendorCodes.displayName(HwVendorKind.Dram, "0xZZ", null))
    }

    @Test
    fun dramAndUfsCodeSpacesDoNotLeakIntoEachOther() {
        assertNull("0x06 是 DRAM 的代码，不能拿来当 UFS", HwVendorCodes.lookup(HwVendorKind.Ufs, 0x06))
        assertNull("0x0198 是 UFS 的代码，不能拿来当 DRAM", HwVendorCodes.lookup(HwVendorKind.Dram, 0x0198))
    }

    @Test
    fun tableTextMentionsEveryEntryWithNormalizedCodes() {
        val text = HwVendorCodes.tableText()
        assertTrue(text.contains("DRAM 0x06 → 力晶半导体 Powerchip"))
        assertTrue(text.contains("UFS 0x0198 → 东芝 Kioxia"))
        assertTrue(text.contains("UFS 0x01ad → 海力士 SK hynix"))
    }

    @Test
    fun hexIsNormalizedToAnEvenNumberOfDigits() {
        assertEquals("0x06", HwVendorCodes.hex(0x06))
        assertEquals("0x0198", HwVendorCodes.hex(0x0198))
        assertEquals("0x01ad", HwVendorCodes.hex(0x1ad))
        assertEquals("0x1f", HwVendorCodes.hex(0x1f))
        assertEquals("0x0199", HwVendorCodes.hex(0x0199))
        assertEquals("0x00", HwVendorCodes.hex(0))
    }
}
