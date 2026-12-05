package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 型号前缀表：每个厂商的前缀各命中一例；长前缀优先；认不出就返回 null。 */
class HwVendorPrefixesTest {

    private fun vendorOf(model: String): HwVendorId? = HwVendorPrefixes.infer(model)?.vendor

    @Test
    fun samsungPrefixes() {
        for (model in listOf("KLUEG8UHGC-B0E1", "KLUCG8UHGC-B0E1", "KLUBG8UHGC-B0E1", "KLU8UHGC-B0E1", "KM8V7001JM-B213", "SEC8G-M049")) {
            assertEquals(model, HwVendorId.Samsung, vendorOf(model))
        }
    }

    @Test
    fun skHynixPrefixes() {
        for (model in listOf("HN8T271EJKX152", "H8HCTLSM1AA", "HN6T271EJKX152")) {
            assertEquals(model, HwVendorId.SkHynix, vendorOf(model))
        }
    }

    @Test
    fun kioxiaPrefixes() {
        for (model in listOf("THGJFJT2T85BAT0C", "TH58TEG8DDKBA8", "TC58TEG8DDKBA8")) {
            assertEquals(model, HwVendorId.Kioxia, vendorOf(model))
        }
    }

    @Test
    fun micronPrefixes() {
        for (model in listOf("MTFC128GAOUEJP", "MT128GAVFE2U8")) {
            assertEquals(model, HwVendorId.Micron, vendorOf(model))
        }
    }

    @Test
    fun sandiskAndWdPrefixes() {
        for (model in listOf("SDINF1AH-128G", "SDINBDA4-128G", "WDS512G1X0C")) {
            assertEquals(model, HwVendorId.SanDiskWd, vendorOf(model))
        }
    }

    @Test
    fun ymtcPrefixes() {
        for (model in listOf("YMTC-128G", "YM128G")) {
            assertEquals(model, HwVendorId.Ymtc, vendorOf(model))
        }
    }

    @Test
    fun foreseePrefixes() {
        assertEquals(HwVendorId.Foresee, vendorOf("FNS128G-C1A"))
    }

    @Test
    fun longestPrefixWins() {
        assertEquals("SDINF", HwVendorPrefixes.infer("SDINF1AH-128G")?.prefix)
        assertEquals("SDIN", HwVendorPrefixes.infer("SDINBDA4-128G")?.prefix)
        assertEquals("KLUE", HwVendorPrefixes.infer("KLUEG8UHGC-B0E1")?.prefix)
        assertEquals("KLU", HwVendorPrefixes.infer("KLU8UHGC")?.prefix)
        assertEquals("YMTC", HwVendorPrefixes.infer("YMTC-128G")?.prefix)
        assertEquals("YM", HwVendorPrefixes.infer("YM128G")?.prefix)
    }

    @Test
    fun matchingIgnoresCaseAndSurroundingSpace() {
        assertEquals(HwVendorId.Samsung, vendorOf("  klueg8uhgc-b0e1 "))
        assertEquals(HwVendorId.Micron, vendorOf("mtfc128gaouejp"))
    }

    @Test
    fun unknownModelsInferNothing() {
        assertNull(HwVendorPrefixes.infer(null))
        assertNull(HwVendorPrefixes.infer(""))
        assertNull(HwVendorPrefixes.infer("   "))
        assertNull(HwVendorPrefixes.infer("XYZ"))
        assertNull(HwVendorPrefixes.infer("M"))
        // 前缀是「开头」不是「包含」：型号中间的 MT 不算
        assertNull(HwVendorPrefixes.infer("XMTFC128G"))
    }

    @Test
    fun prefixTableIsDataDrivenAndUnique() {
        assertTrue(HwVendorPrefixes.entries.isNotEmpty())
        val prefixes = HwVendorPrefixes.entries.map { it.prefix }
        assertEquals(prefixes.size, prefixes.distinct().size)
        assertTrue(HwVendorPrefixes.entries.all { it.vendor in HwVendorId.values() })
        assertTrue(HwVendorPrefixes.entries.all { it.prefix.isNotBlank() })
    }

    @Test
    fun prefixTableTextGroupsPrefixesByVendor() {
        val text = HwVendorPrefixes.tableText()
        assertTrue(text.contains("KLUE/KLUC/KLUB/KLU/KM8/SEC → 三星 Samsung"))
        assertTrue(text.contains("HN8/H8H/HN → 海力士 SK hynix"))
        assertTrue(text.contains("THG/TH58/TC58 → 东芝 Kioxia"))
        assertTrue(text.contains("MT → 镁光 Micron"))
        assertTrue(text.contains("SDINF/SDIN/WD → 闪迪/西部数据 SanDisk/WD"))
        assertTrue(text.contains("YMTC/YM → 长江存储 YMTC"))
        assertTrue(text.contains("FNS → 江波龙 Foresee"))
    }
}
