package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D:/U: 单行文本格式的解析（纯 JVM）。 */
class HwProbeTextTest {

    @Test
    fun parsesTheRealSampleFromThe13Pro() {
        val parsed = HwProbeText.parse("D: 0x06 12\nU: 0x0198 512 THGJFJT2T85BAT0C 0300\n")

        val d = requireNotNull(parsed.dram)
        assertEquals(HwTextKind.Dram, d.kind)
        assertEquals("0x06", d.rawCode)
        assertEquals(0x06, d.code)
        assertEquals(12.0, requireNotNull(d.capacityGb), 0.0)
        assertNull(d.model)
        assertNull(d.firmware)
        assertTrue("13 Pro 的样本不该有解析问题：" + d.problems, d.problems.isEmpty())

        val u = requireNotNull(parsed.ufs)
        assertEquals(HwTextKind.Ufs, u.kind)
        assertEquals("0x0198", u.rawCode)
        assertEquals(0x0198, u.code)
        assertEquals(512.0, requireNotNull(u.capacityGb), 0.0)
        assertEquals("THGJFJT2T85BAT0C", u.model)
        assertEquals("0300", u.firmware)
        assertTrue("13 Pro 的样本不该有解析问题：" + u.problems, u.problems.isEmpty())
    }

    @Test
    fun parsesTheRealSampleFromThe15Ultra() {
        val parsed = HwProbeText.parse("D: 0x06 16\nU: 0x01ad 512 HN8T271EJKX152 X004\n")
        assertEquals(16.0, requireNotNull(requireNotNull(parsed.dram).capacityGb), 0.0)
        val u = requireNotNull(parsed.ufs)
        assertEquals(0x01AD, u.code)
        assertEquals("HN8T271EJKX152", u.model)
        assertEquals("X004", u.firmware)
    }

    @Test
    fun toleratesExtraSpacesTabsAndBlankLines() {
        val parsed = HwProbeText.parse("\n  D:   0x06    12  \n\n\tU:\t0x0198\t512\tTHGJFJT2T85BAT0C\t0300\t\n\n")
        assertEquals(0x06, requireNotNull(parsed.dram).code)
        assertEquals(12.0, requireNotNull(requireNotNull(parsed.dram).capacityGb), 0.0)
        assertEquals("THGJFJT2T85BAT0C", requireNotNull(parsed.ufs).model)
        assertEquals("0300", requireNotNull(parsed.ufs).firmware)
    }

    @Test
    fun acceptsLowerCasePrefixAndUpperCaseHex() {
        val parsed = HwProbeText.parse("d: 0X06 12\nu: 0X0198 512 M 1")
        assertEquals(0x06, requireNotNull(parsed.dram).code)
        assertEquals(0x0198, requireNotNull(parsed.ufs).code)
    }

    @Test
    fun missingFieldsAreReportedNotGuessed() {
        val d = requireNotNull(HwProbeText.parse("D: 0x06").dram)
        assertEquals(0x06, d.code)
        assertNull(d.capacityGb)
        assertTrue(d.problems.any { it.contains("缺少容量") })

        val u = requireNotNull(HwProbeText.parse("U: 0x0198 512 THGJFJT2T85BAT0C").ufs)
        assertEquals("THGJFJT2T85BAT0C", u.model)
        assertNull("缺固件版本就不能凭空补一个", u.firmware)
        assertTrue(u.problems.any { it.contains("缺少固件版本") })
    }

    @Test
    fun emptyEntryIsAllNull() {
        val d = requireNotNull(HwProbeText.parse("D:").dram)
        assertNull(d.rawCode)
        assertNull(d.code)
        assertNull(d.capacityGb)
        assertEquals(2, d.problems.size)
    }

    @Test
    fun illegalCodeIsKeptRawButNeverParsed() {
        for (token in listOf("0xZZ", "6", "0x", "0x123456789", "06", "-0x06")) {
            val d = requireNotNull(HwProbeText.parse("D: " + token + " 12").dram)
            assertEquals("原值要保留：" + token, token, d.rawCode)
            assertNull("不能把 '" + token + "' 当成代码", d.code)
            assertEquals(12.0, requireNotNull(d.capacityGb), 0.0)
            assertTrue(d.problems.any { it.contains("厂商代码不是 0x 十六进制") })
        }
    }

    @Test
    fun invalidCapacityIsNull() {
        for (token in listOf("abc", "-1", "0", "16GB", "1e3", "0x10")) {
            val d = requireNotNull(HwProbeText.parse("D: 0x06 " + token).dram)
            assertEquals(0x06, d.code)
            assertNull("'" + token + "' 不是正数容量", d.capacityGb)
            assertTrue(d.problems.any { it.contains("容量不是正数") })
        }
    }

    @Test
    fun decimalCapacityIsAccepted() {
        val d = requireNotNull(HwProbeText.parse("D: 0x06 0.5").dram)
        assertEquals(0.5, requireNotNull(d.capacityGb), 0.0)
    }

    @Test
    fun extraFieldsAreReportedAndIgnored() {
        val u = requireNotNull(HwProbeText.parse("U: 0x0198 512 MODEL FW EXTRA").ufs)
        assertEquals("MODEL", u.model)
        assertEquals("FW", u.firmware)
        assertTrue(u.problems.any { it.contains("多余字段：EXTRA") })
    }

    @Test
    fun unknownLinesAreIgnored() {
        val parsed = HwProbeText.parse("hello\n[    0.000000] boot\nX: 1 2\nUD: 3\nD: 0x06 12\n")
        assertNotNull(parsed.dram)
        assertNull(parsed.ufs)
        assertTrue(parsed.hasAny)
    }

    @Test
    fun duplicateLinesKeepTheFirst() {
        val parsed = HwProbeText.parse("D: 0x06 12\nD: 0x07 8\nU: 0x0198 512 A 1\nU: 0x01ad 512 B 2\n")
        assertEquals(0x06, requireNotNull(parsed.dram).code)
        assertEquals("A", requireNotNull(parsed.ufs).model)
    }

    @Test
    fun emptyOutputHasNothing() {
        for (text in listOf("", "\n\n", "   ")) {
            val parsed = HwProbeText.parse(text)
            assertNull(parsed.dram)
            assertNull(parsed.ufs)
            assertTrue(!parsed.hasAny)
        }
        assertTrue(!HwTextParseResult.EMPTY.hasAny)
    }

    @Test
    fun octalDumpOutputIsNotMistakenForEntries() {
        // od -c 的输出里字符是散开的，不能被当成 D: / U: 行
        val parsed = HwProbeText.parse("0000000   D   :       0   x   0   6       1   2  \n0000020   U   :\n")
        assertNull(parsed.dram)
        assertNull(parsed.ufs)
    }

    @Test
    fun parseCodeRules() {
        assertEquals(0x06, HwProbeText.parseCode("0x06"))
        assertEquals(0x01AD, HwProbeText.parseCode("0X01ad"))
        assertEquals(0xFFFFFFFF.toInt(), HwProbeText.parseCode("0xffffffff"))
        assertNull(HwProbeText.parseCode("12"))
        assertNull(HwProbeText.parseCode("0x"))
        assertNull(HwProbeText.parseCode("0x100000000"))
    }

    @Test
    fun parseCapacityRules() {
        assertEquals(16.0, requireNotNull(HwProbeText.parseCapacity("16")), 0.0)
        assertEquals(512.0, requireNotNull(HwProbeText.parseCapacity("512")), 0.0)
        assertNull(HwProbeText.parseCapacity("0"))
        assertNull(HwProbeText.parseCapacity("16 GB"))
        assertNull(HwProbeText.parseCapacity("."))
    }
}
