package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SCSI INQUIRY（偏移 8 / 16 / 32）与 dmesg 过滤 / 脱敏。 */
class HwInquiryTest {

    @Test
    fun parsesTheRealSample() {
        val od = HwProbeScenarios.inquiryOd("KIOXIA", "THGJFJT2T85BAT0C", "0300")
        val fields = requireNotNull(HwInquiry.parseOdBytes(od))
        assertEquals("KIOXIA", fields.vendor)
        assertEquals("THGJFJT2T85BAT0C", fields.model)
        assertEquals("0300", fields.revision)
    }

    @Test
    fun nonPrintableBytesBecomeSpacesAndAreTrimmed() {
        val od = HwProbeScenarios.inquiryOd("SKhynix", "HN8T271EJKX152", "X004")
        val fields = requireNotNull(HwInquiry.parseOdBytes(od))
        assertEquals("SKhynix", fields.vendor)
        assertEquals("X004", fields.revision)
    }

    @Test
    fun tooFewBytesIsNull() {
        val od = (0 until 20).joinToString(" ") { "0" }
        assertNull(HwInquiry.parseOdBytes(od))
    }

    @Test
    fun garbageIsNull() {
        assertNull(HwInquiry.parseOdBytes(""))
        assertNull(HwInquiry.parseOdBytes("od: not found\n"))
        assertNull("字节值越界说明这不是 od -tu1 的输出", HwInquiry.parseOdBytes("0 300 12"))
    }

    @Test
    fun allBlankFieldsIsNull() {
        val od = (0 until 40).joinToString(" ") { "0" }
        assertNull(HwInquiry.parseOdBytes(od))
    }

    @Test
    fun dmesgFilterKeepsOnlyKeywordLines() {
        val dmesg = "[0] boot\n[1] DRAM: 12GB LPDDR5X\n[2] ddr freq scaling\n" +
            "[3] memory: 11466456K available\n[4] wlan: connected\n"
        val lines = HwDmesg.filter(dmesg)
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("DRAM"))
        assertTrue(lines[1].contains("ddr"))
        assertTrue(lines[2].contains("memory"))
        assertEquals(listOf("dram", "ddr", "memory"), HwDmesg.KEYWORDS)
    }

    @Test
    fun dmesgFilterRedactsIpAndMac() {
        val kept = HwDmesg.filter("[1] ddr thermal: sensor 192.168.5.7 mac 02:00:00:44:55:66\n").single()
        assertFalse(kept.contains("192.168.5.7"))
        assertFalse(kept.contains("02:00:00:44:55:66"))
        assertTrue(kept.contains("<IP>"))
        assertTrue(kept.contains("<MAC>"))
        assertEquals("plain", HwDmesg.redact("plain"))
    }

    @Test
    fun dmesgFilterDropsIrrelevantLinesEvenWhenTheyHoldAddresses() {
        val lines = HwDmesg.filter(HwProbeScenarios.DMESG_13PRO)
        assertEquals(4, lines.size)
        assertFalse(lines.any { it.contains("wlan: connected") })
        assertFalse(lines.any { it.contains("rmnet: peer") })
        assertFalse(lines.any { it.contains("bt: mac") })
        assertFalse(lines.any { it.contains("117.128.103.4") })
    }

    @Test
    fun dmesgFilterCapsLinesAndLength() {
        val many = (1..50).joinToString("\n") { "line " + it + " dram" }
        assertEquals(HwDmesg.MAX_LINES, HwDmesg.filter(many).size)

        val long = "dram " + "x".repeat(500)
        val kept = HwDmesg.filter(long).single()
        assertEquals(HwDmesg.MAX_LINE_CHARS + 1, kept.length)
        assertTrue(kept.endsWith("…"))
    }

    @Test
    fun dmesgFilterOnEmptyInput() {
        assertTrue(HwDmesg.filter("").isEmpty())
        assertTrue(HwDmesg.filter("nothing here\n").isEmpty())
    }

    @Test
    fun dmesgFilterDoesNotMatchKeywordsInsideWords() {
        // 真机回归：`mipi_address` 里就含 "ddr"，裸子串匹配会把一屏面板日志全放进来
        val noise = "[1] [mi_disp] update [qcom,mdss-dsi-timing-switch-command] mipi_address(0xBD) index(14) lenght(2)\n" +
            "[2] addr=0x1000 add=1\n"
        assertTrue(HwDmesg.filter(noise).isEmpty())

        val good = "[1] DRAM: 12GB LPDDR5X\n[2] ddr4 freq scaling\n[3] memory: 11466456K\n"
        val kept = HwDmesg.filter(good)
        assertEquals(3, kept.size)
        assertTrue(kept[0].contains("LPDDR5X"))
        assertTrue(kept[1].contains("ddr4"))
        assertTrue(kept[2].contains("memory"))
    }
}
