package com.machrui.devicestool.util

import com.machrui.devicestool.adbwireless.WirelessAdbCommandLine
import com.machrui.devicestool.temproot.TempRootCommand
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [ShellQuote] 三个入口与**旧实现**的逐字符等价（纯 JVM）。
 *
 * 旧实现是在用例里原样复刻的（`legacy*`）。语料覆盖空串、纯安全字符、单引号、空格、`$(...)`、
 * 反引号、换行、反斜杠、非 ASCII、`;` / `&` / `|`。三个入口的输出**互不相同是刻意的**
 * （见 [ShellQuote] 的类注释），所以各自和旧实现比，不互相比。
 */
class ShellQuoteTest {

    // —— 旧实现（原样复刻） ——

    /** flash 链路 4 处逐字相同的实现。 */
    private fun legacyShellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** temproot/TempRootRunner.kt 的 `TempRootCommand.quote`。 */
    private fun legacyQuote(arg: String): String {
        if (arg.isEmpty()) return "''"
        val needsQuote = arg.any {
            it == ' ' || it == '\t' || it == '\'' || it == '"' ||
                it == '$' || it == '\\' || it == '&' || it == '|' || it == ';' ||
                it == '(' || it == ')' || it == '<' || it == '>' || it == '*' || it == '?'
        }
        if (!needsQuote) return arg
        return "'" + arg.replace("'", "'\\''") + "'"
    }

    /** adbwireless/WirelessAdbProtocol.kt 的 `WirelessAdbCommandLine.shQuote`。 */
    private fun legacyShQuote(value: String): String {
        val single = 39.toChar()
        val double = 34.toChar()
        val safe = "._-/=:@%+,"
        if (value.isEmpty()) return single.toString() + single
        if (value.all { it.isLetterOrDigit() || safe.indexOf(it) >= 0 }) return value
        val escaped = value.replace(single.toString(), single.toString() + double + single + double + single)
        return single + escaped + single
    }

    private val corpus = listOf(
        "",
        " ",
        "abc",
        "ABC123",
        "/sdcard/flash/boot.img",
        "--profile=/a/b",
        "a=b:c@d%e+f,g",
        "a b",
        "a\tb",
        "a'b",
        "'",
        "''",
        "a'b'c",
        "a\"b",
        "\$(id)",
        "`id`",
        "a\nb",
        "a\r\nb",
        "a\\b",
        "中文路径/刷机 包.img",
        "a;b&c|d",
        "a*b?c",
        "<x>(y)",
        "~",
        "!",
        "#",
        "{a}",
        "[a]",
        "😀",
        "x".repeat(300) + "'",
    )

    @Test
    fun alwaysQuotedEntryMatchesLegacyFlashImplementation() {
        corpus.forEach { input ->
            assertEquals("input=" + input, legacyShellQuote(input), ShellQuote.shellQuote(input))
        }
    }

    @Test
    fun charsetEntryMatchesLegacyTempRootImplementation() {
        corpus.forEach { input ->
            assertEquals("input=" + input, legacyQuote(input), ShellQuote.quote(input))
        }
    }

    @Test
    fun whitelistEntryMatchesLegacyWirelessAdbImplementation() {
        corpus.forEach { input ->
            assertEquals("input=" + input, legacyShQuote(input), ShellQuote.shQuoteWhitelisted(input))
        }
    }

    @Test
    fun representativeOutputs() {
        // 永远加引号（flash）
        assertEquals("''", ShellQuote.shellQuote(""))
        assertEquals("'/sdcard/flash/boot.img'", ShellQuote.shellQuote("/sdcard/flash/boot.img"))
        assertEquals("'a b'", ShellQuote.shellQuote("a b"))
        assertEquals("'a'\\''b'", ShellQuote.shellQuote("a'b"))
        assertEquals("'\$(id)'", ShellQuote.shellQuote("\$(id)"))
        assertEquals("'a\nb'", ShellQuote.shellQuote("a\nb"))
        // 字符集判断（temproot）：安全字符原样
        assertEquals("''", ShellQuote.quote(""))
        assertEquals("/sdcard/flash/boot.img", ShellQuote.quote("/sdcard/flash/boot.img"))
        assertEquals("'a b'", ShellQuote.quote("a b"))
        assertEquals("'a'\\''b'", ShellQuote.quote("a'b"))
        assertEquals("'\$(id)'", ShellQuote.quote("\$(id)"))
        // 白名单 + '"'"'（无线调试）：安全字符原样，单引号换一种写法
        assertEquals("''", ShellQuote.shQuoteWhitelisted(""))
        assertEquals("--profile=/a/b", ShellQuote.shQuoteWhitelisted("--profile=/a/b"))
        assertEquals("'a b'", ShellQuote.shQuoteWhitelisted("a b"))
        assertEquals("'a'\"'\"'b'", ShellQuote.shQuoteWhitelisted("a'b"))
        assertEquals("'\$(id)'", ShellQuote.shQuoteWhitelisted("\$(id)"))
    }

    /** 两个变体的转发入口（其它模块按原名调用）必须与共享入口逐字符一致。 */
    @Test
    fun forwardingEntryPointsAgreeWithTheSharedEntries() {
        corpus.forEach { input ->
            assertEquals("input=" + input, ShellQuote.quote(input), TempRootCommand.quote(input))
            assertEquals("input=" + input, ShellQuote.shQuoteWhitelisted(input), WirelessAdbCommandLine.shQuote(input))
        }
    }
}
