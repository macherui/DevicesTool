package com.machrui.devicestool.hwprobe

/**
 * `dmesg` 的关键字过滤与脱敏（纯函数）。
 *
 * 内核日志里什么都有（IP / MAC / 设备名……），整段贴进诊断既冗长又泄露隐私。
 * 所以**只有含 dram / ddr / memory 的行**会留下来（最多 [MAX_LINES] 行、每行 [MAX_LINE_CHARS] 字符），
 * 并且 IPv4 / MAC 一律打码。这些行只作为**原始证据**展示，不从里面猜厂商：
 * 内核日志的格式各家不同，解析出来的「厂商」十有八九是臆测。
 */
object HwDmesg {

    /** 最多留多少行（dmesg 里 dram/ddr/memory 的行可能很多）。 */
    const val MAX_LINES: Int = 20

    /** 每行最多留多少字符。 */
    const val MAX_LINE_CHARS: Int = 200

    /** 只保留含这些关键字的行（忽略大小写）。 */
    val KEYWORDS: List<String> = listOf("dram", "ddr", "memory")

    /**
     * 关键字匹配用带边界的正则，**不能**用裸子串：
     * `mipi_address` 里就含有 `ddr`，裸 `contains("ddr")` 会把一屏面板日志全放进来（真机已复现）。
     * 这里要求关键字前后都不是字母数字，同时允许 `lpddr5` / `ddr4` 这类带前后缀的写法。
     */
    private val KEYWORD_REGEXES: List<Regex> = listOf(
        Regex("""(?i)(?<![a-z0-9])dram(?![a-z0-9])"""),
        Regex("""(?i)(?<![a-z0-9])(?:lp)?ddr[0-9a-z]*(?![a-z0-9])"""),
        Regex("""(?i)(?<![a-z0-9])memory(?![a-z0-9])"""),
    )

    private val IPV4 = Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
    private val MAC = Regex("""\b[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}\b""")

    /** 过滤 + 脱敏后的行；没有匹配行时返回空列表。 */
    fun filter(dmesg: String): List<String> = dmesg.lineSequence()
        .map { it.trim() }
        .filter { line -> KEYWORD_REGEXES.any { it.containsMatchIn(line) } }
        .map { redact(it) }
        .map { if (it.length > MAX_LINE_CHARS) it.take(MAX_LINE_CHARS) + "…" else it }
        .take(MAX_LINES)
        .toList()

    /** IPv4 / MAC 打码（内核日志里最常见的两类隐私）。 */
    fun redact(line: String): String = line.replace(IPV4, "<IP>").replace(MAC, "<MAC>")
}
