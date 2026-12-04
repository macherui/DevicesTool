package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 容量换算：扇区 × 512、KiB × 1024、10^9 与 2^30 两种口径。 */
class HwCapacityTest {

    @Test
    fun sectorsTimes512() {
        assertEquals(512L, HwCapacity.bytesFromSectors(1))
        assertEquals(512_110_190_592L, HwCapacity.bytesFromSectors(1_000_215_216L))
        assertEquals(0L, HwCapacity.bytesFromSectors(0))
    }

    @Test
    fun sectorsNeverOverflowOrGoNegative() {
        assertNull(HwCapacity.bytesFromSectors(-1))
        assertNull(HwCapacity.bytesFromSectors(Long.MAX_VALUE))
        assertNull(HwCapacity.bytesFromSectors(Long.MAX_VALUE / 256))
    }

    @Test
    fun kibTimes1024() {
        assertEquals(11_741_650_944L, HwCapacity.bytesFromKiB(11_466_456L))
        assertNull(HwCapacity.bytesFromKiB(-5))
        assertNull(HwCapacity.bytesFromKiB(Long.MAX_VALUE))
    }

    @Test
    fun parseSectorsAcceptsOnlyDigits() {
        assertEquals(1_000_215_216L, HwCapacity.parseSectors("1000215216\n"))
        assertEquals(1L, HwCapacity.parseSectors(" 1 "))
        for (bad in listOf("", "abc", "-1", "1.5", "1 2", "0x10", "1e3")) {
            assertNull("'" + bad + "' 不是扇区数", HwCapacity.parseSectors(bad))
        }
    }

    @Test
    fun parseBlockdevBytes() {
        assertEquals(512_110_190_592L, HwCapacity.parseBlockdevBytes("512110190592\n"))
        assertNull(HwCapacity.parseBlockdevBytes("blockdev: not found\n"))
    }

    @Test
    fun parseMemTotalKiBFromTheRealSample() {
        val meminfo = "MemTotal:       11466456 kB\nMemFree:          248232 kB\nMemAvailable:    4788332 kB\n"
        assertEquals(11_466_456L, HwCapacity.parseMemTotalKiB(meminfo))
        assertEquals("MemTotal:       11466456 kB", HwCapacity.memTotalLine(meminfo))
    }

    @Test
    fun parseMemTotalKiBRejectsMissingOrMalformedLines() {
        assertNull(HwCapacity.parseMemTotalKiB("MemFree: 1 kB\n"))
        assertNull(HwCapacity.parseMemTotalKiB("MemTotal: abc kB\n"))
        assertNull(HwCapacity.parseMemTotalKiB("MemTotal: 100 MB\n"))
        assertNull(HwCapacity.parseMemTotalKiB(""))
        assertEquals("", HwCapacity.memTotalLine("MemFree: 1 kB"))
    }

    @Test
    fun decimalAndBinaryConversions() {
        assertEquals(512.110190592, HwCapacity.decimalGb(512_110_190_592L), 1e-9)
        assertEquals(476.93978118896484, HwCapacity.binaryGib(512_110_190_592L), 1e-9)
        assertEquals(1.0, HwCapacity.decimalGb(1_000_000_000L), 0.0)
        assertEquals(1.0, HwCapacity.binaryGib(1_073_741_824L), 0.0)
    }

    @Test
    fun nominalGbConvertsBothWays() {
        assertEquals(16_000_000_000L, HwCapacity.bytesFromDecimalGb(16.0))
        assertEquals(17_179_869_184L, HwCapacity.bytesFromBinaryGib(16.0))
        assertEquals(512_000_000_000L, HwCapacity.bytesFromDecimalGb(512.0))
        assertEquals(500_000_000L, HwCapacity.bytesFromDecimalGb(0.5))
        assertEquals(536_870_912L, HwCapacity.bytesFromBinaryGib(0.5))
    }

    @Test
    fun nominalGbRejectsGarbage() {
        assertNull(HwCapacity.bytesFromDecimalGb(-1.0))
        assertNull(HwCapacity.bytesFromDecimalGb(Double.NaN))
        assertNull(HwCapacity.bytesFromDecimalGb(Double.POSITIVE_INFINITY))
        assertNull(HwCapacity.bytesFromBinaryGib(1e12))
    }

    @Test
    fun formatting() {
        assertEquals("512,110,190,592", HwCapacity.formatBytes(512_110_190_592L))
        assertEquals("512.1", HwCapacity.formatDecimalGb(512_110_190_592L))
        assertEquals("476.9", HwCapacity.formatBinaryGib(512_110_190_592L))
        assertEquals("11.7", HwCapacity.formatDecimalGb(11_741_810_944L))
        assertEquals("10.9", HwCapacity.formatBinaryGib(11_741_810_944L))
        assertEquals("16", HwCapacity.formatNominalGb(16.0))
        assertEquals("512", HwCapacity.formatNominalGb(512.0))
        assertEquals("0.50", HwCapacity.formatNominalGb(0.5))
    }
}
