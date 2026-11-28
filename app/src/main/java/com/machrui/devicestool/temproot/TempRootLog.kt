package com.machrui.devicestool.temproot

/**
 * 执行输出的日志格式（纯 JVM）。
 *
 * 统一成 `[流] 文本` 一行一条，写入两处：
 *  1. 页面上的日志卡（可复制）；
 *  2. 应用内日志系统 —— `AppLog`，tag `temproot`（见 [TAG]）。
 *
 * 之所以把格式单独抽出来：页面、日志系统、单测要用**同一份**前缀，
 * 否则「页面上看到的那行」和「日志里那行」对不上，排查时无法对照。
 */
enum class TempRootStream(val label: String) {
    /** 二进制 stdout。 */
    Stdout("stdout"),

    /** 二进制 stderr。 */
    Stderr("stderr"),

    /** 本应用自己打的（阶段、命令、结论）。 */
    App("app"),
}

/** 日志行的格式化与截断。 */
object TempRootLog {

    /** AppLog 的 tag（与需求一致）。 */
    const val TAG: String = "temproot"

    /** 页面日志卡最多保留多少行（滚动看最近这些；再早的只在 AppLog 里）。 */
    const val MAX_LINES: Int = 400

    /** 一行日志：`[stdout] ...` / `[stderr] ...` / `[app] ...`。 */
    fun line(stream: TempRootStream, text: String): String = "[" + stream.label + "] " + text

    /** 追加一行并裁到 [max] 行（保留最近的）。 */
    fun append(lines: List<String>, line: String, max: Int = MAX_LINES): List<String> {
        val capacity = if (max <= 0) 0 else max
        if (capacity == 0) return emptyList()
        val next = ArrayList<String>(lines.size + 1)
        next += lines
        next += line
        return if (next.size <= capacity) next else next.subList(next.size - capacity, next.size)
    }

    /** 复制按钮用的整段文本。 */
    fun toText(lines: List<String>): String = lines.joinToString("\n")

    /** 把一行日志同时送进 AppLog（tag = [TAG]）；空行丢弃，避免刷屏。 */
    fun emit(text: String, sink: (String) -> Unit = {}) {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return
        sink(trimmed)
    }
}
