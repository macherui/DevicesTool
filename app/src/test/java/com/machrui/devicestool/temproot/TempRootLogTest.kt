package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Test

class TempRootLogTest {

    @Test
    fun lineFormatHasStreamPrefix() {
        assertEquals("[stdout] hello", TempRootLog.line(TempRootStream.Stdout, "hello"))
        assertEquals("[stderr] boom", TempRootLog.line(TempRootStream.Stderr, "boom"))
        assertEquals("[app] start", TempRootLog.line(TempRootStream.App, "start"))
        assertEquals("temproot", TempRootLog.TAG)
    }

    @Test
    fun appendKeepsLatestLines() {
        var lines: List<String> = emptyList()
        repeat(5) { lines = TempRootLog.append(lines, "line" + it, max = 3) }
        assertEquals(listOf("line2", "line3", "line4"), lines)
        assertEquals(400, TempRootLog.MAX_LINES)
        assertEquals(emptyList<String>(), TempRootLog.append(listOf("a"), "b", max = 0))
    }

    @Test
    fun toTextJoinsWithNewline() {
        assertEquals("a" + "\n" + "b" + "\n" + "c", TempRootLog.toText(listOf("a", "b", "c")))
        assertEquals("", TempRootLog.toText(emptyList()))
    }

    @Test
    fun emitDropsBlankLines() {
        val got = mutableListOf<String>()
        TempRootLog.emit("  ", got::add)
        TempRootLog.emit("", got::add)
        TempRootLog.emit("ok  ", got::add)
        assertEquals(listOf("ok"), got)
    }

    @Test
    fun streamLabels() {
        assertEquals(listOf("stdout", "stderr", "app"), TempRootStream.entries.map { it.label })
    }
}
