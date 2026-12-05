package com.machrui.devicestool.util

/**
 * shell 参数的 POSIX 单引号转义（**纯函数**，单测逐字符钉住，见 `ShellQuoteTest`）。
 *
 * 抽出来之前，同样的转义在 6 个文件里各有一份：4 份逐字相同（flash 链路），另外 2 份是
 * 语义不同的变体。三种写法对同一个输入的输出**互不相同但都安全**，所以这里按语义分成三个入口，
 * 谁也不许合并成「差不多」的一个：
 *
 * | 入口 | 旧实现 | 行为 |
 * |---|---|---|
 * | [shellQuote] | flash/Ak3Flasher、FlashScript、FlasherRepository、PartitionBackup | 永远包单引号，内部单引号换成 `'\''` |
 * | [quote] | temproot/TempRootRunner（`TempRootCommand.quote`） | 空串 → `''`；不含特殊字符 → 原样；否则同上 |
 * | [shQuoteWhitelisted] | adbwireless/WirelessAdbProtocol（`WirelessAdbCommandLine.shQuote`） | 空串 → `''`；全是字母数字或 `._-/=:@%+,` → 原样；否则单引号 + `'"'"'` 写法 |
 *
 * 后两个变体的「原样返回」是**刻意的白名单 / 字符集优化**：日志与命令行里能直接读到
 * `--profile=/a/b` 这种参数，不被一层引号包着。改任何一个入口都要先跑 `ShellQuoteTest`。
 */
object ShellQuote {

    /** 永远加引号：`a'b` → `'a'\''b'`（空串 → `''`）。 */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /**
     * 字符集判断版（temproot 链路）。
     *
     * 不含空格 / 制表 / 引号 / `$` / 反斜杠 / `&|;()` / `*?` 时原样返回，否则包单引号。
     */
    fun quote(arg: String): String {
        if (arg.isEmpty()) return "''"
        val needsQuote = arg.any {
            it == ' ' || it == '\t' || it == '\'' || it == '"' ||
                it == '$' || it == '\\' || it == '&' || it == '|' || it == ';' ||
                it == '(' || it == ')' || it == '<' || it == '>' || it == '*' || it == '?'
        }
        if (!needsQuote) return arg
        return "'" + arg.replace("'", "'\\''") + "'"
    }

    /**
     * 白名单 + `'"'"'` 版（无线调试链路）。
     *
     * 全部是字母数字或 `._-/=:@%+,` 时原样返回；否则包单引号，内部的单引号写成
     * 「关引号 + 双引号包一个单引号 + 重开引号」。
     */
    fun shQuoteWhitelisted(value: String): String {
        if (value.isEmpty()) return SINGLE.toString() + SINGLE
        if (value.all { it.isLetterOrDigit() || SAFE.indexOf(it) >= 0 }) return value
        val escaped = value.replace(
            SINGLE.toString(),
            SINGLE.toString() + DOUBLE + SINGLE + DOUBLE + SINGLE,
        )
        return SINGLE + escaped + SINGLE
    }

    /** 单引号字符（用码点构造，避免源码里出现难读的转义）。 */
    private val SINGLE: Char = 39.toChar()

    /** 双引号字符（POSIX 里可以把单引号包进双引号）。 */
    private val DOUBLE: Char = 34.toChar()

    /** 不需要加引号的字符集（日志更可读）。 */
    private const val SAFE: String = "._-/=:@%+,"
}
