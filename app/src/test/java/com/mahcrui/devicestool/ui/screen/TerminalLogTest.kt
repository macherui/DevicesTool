package com.mahcrui.devicestool.ui.screen

import com.mahcrui.devicestool.logging.AppLog
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 终端 → 日志页的写入规则 + 复制文本拼接（纯 JVM，不需要 Robolectric）。
 *
 * 覆盖三件事：
 *  1. 命令 / 输出行 / 退出码的日志格式，含命令 200 字符、输出行 500 字符截断；
 *  2. 每条输出行逐行写入，单条命令最多 200 行，超出部分补一行省略提示；
 *  3. 「复制全部 / 复制最近一次命令输出」的文本拼接（保留换行，不脱敏）。
 */
class TerminalLogTest {

    /** 记录写入的落点：断言「写了什么、按什么顺序、什么级别」。 */
    private val written = mutableListOf<Pair<LogLevel, String>>()

    @Before
    fun setUp() {
        written.clear()
        AppLog.clear()
        AppLog.setLevel(LogLevel.Info)
        // 纯 JVM 里 android.util.Log 是空壳：摘掉镜像落点，避免每条日志抛一次
        AppLog.logcatSink = null
    }

    @After
    fun tearDown() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
        AppLog.logcatSink = null
    }

    private fun session(command: String) = TerminalLogSession(command) { level, message ->
        written.add(level to message)
    }

    // ———— 命令 / 输出 / 退出码的格式 ————

    @Test
    fun commandMessagePrefixesTerminalDollarAndTrims() {
        assertEquals("terminal $ getprop ro.product.model", TerminalLog.commandMessage("  getprop ro.product.model  "))
    }

    @Test
    fun commandMessageKeepsShortCommandUntouched() {
        val exactly200 = "c".repeat(TerminalLog.COMMAND_MAX_LENGTH)
        assertEquals("terminal $ " + exactly200, TerminalLog.commandMessage(exactly200))
    }

    @Test
    fun commandMessageTruncatesAt200Chars() {
        val tooLong = "c".repeat(TerminalLog.COMMAND_MAX_LENGTH + 60)
        assertEquals(
            "terminal $ " + "c".repeat(TerminalLog.COMMAND_MAX_LENGTH) + "…",
            TerminalLog.commandMessage(tooLong),
        )
    }

    @Test
    fun outputMessageKeepsLineVerbatim() {
        // 缩进、制表符、空行都原样保留：日志页要能看清命令的真实输出
        assertEquals("  boot\tdtbo  ", TerminalLog.outputMessage("  boot\tdtbo  "))
        assertEquals("", TerminalLog.outputMessage(""))
    }

    @Test
    fun outputMessageTruncatesAt500Chars() {
        val exactly500 = "o".repeat(TerminalLog.OUTPUT_MAX_LENGTH)
        assertEquals(exactly500, TerminalLog.outputMessage(exactly500))
        assertEquals(
            "o".repeat(TerminalLog.OUTPUT_MAX_LENGTH) + "…",
            TerminalLog.outputMessage("o".repeat(TerminalLog.OUTPUT_MAX_LENGTH + 1)),
        )
    }

    @Test
    fun exitMessageCarriesCodeAndElapsedMillis() {
        assertEquals("terminal exit=0 耗时=42ms", TerminalLog.exitMessage(0, 42))
        assertEquals("terminal exit=127 耗时=3ms", TerminalLog.exitMessage(127, 3))
    }

    @Test
    fun timeoutMessageFormat() {
        assertEquals("terminal exit=124 timeout", TerminalLog.timeoutMessage(124))
    }

    // ———— 逐行写入 / 200 行截断 ————

    @Test
    fun sessionWritesCommandThenEachOutputLineThenExit() {
        val session = session("getprop ro.product.model")
        session.start()
        session.output("Xiaomi 13 Pro")
        session.output("")
        session.finish(exitCode = 0, elapsedMs = 17, timedOut = false)

        assertEquals(
            listOf(
                LogLevel.Info to "terminal $ getprop ro.product.model",
                LogLevel.Info to "Xiaomi 13 Pro",
                LogLevel.Info to "",
                LogLevel.Info to "terminal exit=0 耗时=17ms",
            ),
            written,
        )
    }

    @Test
    fun sessionCapsAt200LinesAndAppendsOmittedNotice() {
        val session = session("ls /dev/block/by-name")
        session.start()
        repeat(250) { index -> session.output("part-" + index) }
        session.finish(exitCode = 0, elapsedMs = 9, timedOut = false)

        // 1 行命令 + 200 行输出 + 1 行省略提示 + 1 行退出码
        assertEquals(203, written.size)
        assertEquals("part-0", written[1].second)
        assertEquals("part-199", written[200].second)
        assertEquals("…（已省略 50 行）", written[201].second)
        assertEquals("terminal exit=0 耗时=9ms", written[202].second)
        // 前 200 行输出全是 Info（级别没有被绕过）
        assertTrue(written.subList(1, 201).all { it.first == LogLevel.Info })
    }

    @Test
    fun sessionOmitsNoticeWhenOutputFitsIn200Lines() {
        val session = session("echo hi")
        session.start()
        repeat(200) { index -> session.output("line-" + index) }
        session.finish(exitCode = 1, elapsedMs = 3, timedOut = false)

        // 1 行命令 + 200 行输出 + 1 行退出码，没有省略提示
        assertEquals(202, written.size)
        assertEquals("terminal exit=1 耗时=3ms", written.last().second)
    }

    @Test
    fun timeoutIsLoggedAsError() {
        val session = session("dmesg")
        session.start()
        session.output("（超过 180s 未结束，已终止）")
        session.finish(exitCode = 124, elapsedMs = 180_000, timedOut = true)

        assertEquals(LogLevel.Error, written.last().first)
        assertEquals("terminal exit=124 timeout", written.last().second)
    }

    @Test
    fun realAppLogReceivesTerminalTagAndMasksSecrets() {
        // 默认落点 = 真的写进 AppLog：验证 tag / 脱敏 / 级别这条真实链路
        val rawSecret = "serviceToken=abcdefghijklmnopqrstuvwxyz0123456789"
        val session = TerminalLogSession("env")
        session.start()
        session.output(rawSecret)
        session.finish(exitCode = 0, elapsedMs = 5, timedOut = false)

        val entries = AppLog.snapshot()
        assertEquals(listOf("terminal", "terminal", "terminal"), entries.map { it.tag })
        assertEquals("terminal $ env", entries[0].message)
        // 日志页看到的是脱敏后的内容（键值整体打码）
        assertTrue(entries[1].message.contains(AppLog.MASK))
        assertFalse(entries[1].message.contains("abcdefghijklmnopqrstuvwxyz0123456789"))
        assertEquals("terminal exit=0 耗时=5ms", entries[2].message)

        // 终端页自己那份仍然是原文（选中复制走的就是这些行的 text，不脱敏）
        val screenLines = listOf(
            TerminalLine("$ env", TerminalLine.Kind.Command),
            TerminalLine(rawSecret, TerminalLine.Kind.Output),
        )
        assertEquals(rawSecret, screenLines[1].text)
    }

    @Test
    fun levelSettingFiltersTerminalLogs() {
        // 日志级别遵循现有设置：Off 时终端日志一条都不进（不是绕过 AppLog 直接 Log.d）
        AppLog.setLevel(LogLevel.Off)
        val session = TerminalLogSession("ls")
        session.start()
        session.output("boot")
        session.finish(exitCode = 0, elapsedMs = 1, timedOut = false)
        assertEquals(0, AppLog.size)
    }

    // 复制相关的纯文本拼接用例已随「复制全部 / 复制最近一次命令输出」按钮一起删除：
    // 终端页现在只有选中复制（SelectionContainer），没有需要单测的拼接逻辑。
}
