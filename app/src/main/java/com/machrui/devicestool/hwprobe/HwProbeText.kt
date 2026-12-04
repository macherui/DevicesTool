package com.machrui.devicestool.hwprobe

/** D:/U: 文本里的两类行。 */
enum class HwTextKind(val label: String) {
    Dram("D"),
    Ufs("U"),
}

/**
 * 一行 D:/U: 的解析结果。
 *
 * @param rawCode 厂商代码原文（如 `0x06` / `0x0198`），原样保留
 * @param code 解析出的数值；代码不是 `0x` 十六进制时为 null（**不把裸数字当代码**）
 * @param capacityGb 文本里给的容量 GB 数值；缺失 / 非法时为 null
 * @param problems 这一行解析出来的问题（缺字段 / 非法代码 / 多余字段）
 */
data class HwTextEntry(
    val kind: HwTextKind,
    val rawLine: String,
    val rawCode: String?,
    val code: Int?,
    val capacityGb: Double?,
    val model: String?,
    val firmware: String?,
    val problems: List<String>,
)

/** 整段文本的解析结果：同类多行只认第一行（不猜哪一行更新）。 */
data class HwTextParseResult(
    val dram: HwTextEntry?,
    val ufs: HwTextEntry?,
) {
    val hasAny: Boolean get() = dram != null || ufs != null

    companion object {
        val EMPTY = HwTextParseResult(null, null)
    }
}

/**
 * `/proc/mv` 那种单行文本格式的解析器（纯函数）。
 *
 * 实测样本：
 *
 * ```
 * D: 0x06 12
 * U: 0x0198 512 THGJFJT2T85BAT0C 0300
 * ```
 *
 * 规则：`D: <代码> <容量GB>` 两项；`U: <代码> <容量GB> <型号> <固件>` 四项。
 * 容错：多余空格、缺字段、未知行、空输出、非法代码。**只认 `0x` 前缀的十六进制代码**——
 * 裸数字无法判断是十进制还是十六进制，一律按「非法代码」处理，不做换算。
 */
object HwProbeText {

    private val CODE = Regex("^0[xX]([0-9a-fA-F]{1,8})$")
    private val NUMBER = Regex("^\\d+(\\.\\d+)?$")
    private val SPACES = Regex("\\s+")

    fun parse(text: String): HwTextParseResult {
        var dram: HwTextEntry? = null
        var ufs: HwTextEntry? = null
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.length < 2 || trimmed[1] != ':') continue
            val kind = when (trimmed[0].uppercaseChar()) {
                'D' -> HwTextKind.Dram
                'U' -> HwTextKind.Ufs
                else -> continue
            }
            if (kind == HwTextKind.Dram && dram != null) continue
            if (kind == HwTextKind.Ufs && ufs != null) continue
            val tokens = trimmed.substring(2).trim().split(SPACES).filter { it.isNotEmpty() }
            val entry = buildEntry(kind, trimmed, tokens)
            if (kind == HwTextKind.Dram) dram = entry else ufs = entry
        }
        return HwTextParseResult(dram, ufs)
    }

    /** 厂商代码：只认 `0x` / `0X` 前缀的十六进制（1..8 位）；其余一律 null。 */
    fun parseCode(token: String): Int? {
        val match = CODE.matchEntire(token) ?: return null
        return match.groupValues[1].toLongOrNull(16)?.toInt()
    }

    /** 容量：正数（可带小数）；其余一律 null。 */
    fun parseCapacity(token: String): Double? {
        if (!NUMBER.matches(token)) return null
        val value = token.toDoubleOrNull() ?: return null
        return if (value > 0.0) value else null
    }

    private fun buildEntry(kind: HwTextKind, rawLine: String, tokens: List<String>): HwTextEntry {
        val problems = mutableListOf<String>()
        val expected = if (kind == HwTextKind.Dram) 2 else 4

        val rawCode = tokens.getOrNull(0)
        val code = rawCode?.let { parseCode(it) }
        when {
            rawCode == null -> problems += "缺少厂商代码"
            code == null -> problems += "厂商代码不是 0x 十六进制：" + rawCode
        }

        val capToken = tokens.getOrNull(1)
        val capacity = capToken?.let { parseCapacity(it) }
        when {
            capToken == null -> problems += "缺少容量"
            capacity == null -> problems += "容量不是正数：" + capToken
        }

        val model = if (kind == HwTextKind.Ufs) tokens.getOrNull(2) else null
        val firmware = if (kind == HwTextKind.Ufs) tokens.getOrNull(3) else null
        if (kind == HwTextKind.Ufs) {
            if (model == null) problems += "缺少型号"
            if (firmware == null) problems += "缺少固件版本"
        }
        if (tokens.size > expected) {
            problems += "多余字段：" + tokens.drop(expected).joinToString(" ")
        }
        return HwTextEntry(
            kind = kind,
            rawLine = rawLine,
            rawCode = rawCode,
            code = code,
            capacityGb = capacity,
            model = model,
            firmware = firmware,
            problems = problems,
        )
    }
}
