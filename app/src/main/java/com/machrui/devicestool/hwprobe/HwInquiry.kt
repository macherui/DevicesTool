package com.machrui.devicestool.hwprobe

/**
 * SCSI INQUIRY 数据的解析（纯函数）。
 *
 * `/sys/block/sda/device/inquiry` 是标准 INQUIRY 响应：偏移 8 起 8 字节厂商、16 起 16 字节产品、
 * 32 起 4 字节修订（固件版本）。实机样本（13 Pro）：`KIOXIA  ` + `THGJFJT2T85BAT0C` + `0300`。
 *
 * 节点是二进制文件，所以用 `od -An -v -tu1` 读成十进制字节再按偏移取——不靠「找一段可打印字符」
 * 这种会被前置二进制字节带偏的启发式。
 */
object HwInquiry {

    const val VENDOR_OFFSET = 8
    const val VENDOR_LENGTH = 8
    const val PRODUCT_OFFSET = 16
    const val PRODUCT_LENGTH = 16
    const val REVISION_OFFSET = 32
    const val REVISION_LENGTH = 4

    /** 至少要有 36 字节才够取到修订字段。 */
    const val MIN_LENGTH = REVISION_OFFSET + REVISION_LENGTH

    /** 解析结果：三个字段都去掉首尾空白；取不到时为 null。 */
    data class Fields(val vendor: String, val model: String, val revision: String)

    /** `od -An -v -tu1` 的输出 → 三个字段；字节数不够 / 解析不出来返回 null。 */
    fun parseOdBytes(output: String): Fields? {
        val bytes = parseBytes(output) ?: return null
        if (bytes.size < MIN_LENGTH) return null
        val vendor = ascii(bytes, VENDOR_OFFSET, VENDOR_LENGTH)
        val model = ascii(bytes, PRODUCT_OFFSET, PRODUCT_LENGTH)
        val revision = ascii(bytes, REVISION_OFFSET, REVISION_LENGTH)
        if (vendor.isEmpty() && model.isEmpty() && revision.isEmpty()) return null
        return Fields(vendor, model, revision)
    }

    /** `od -An -v -tu1` 的输出 → 字节值列表（0..255）；出现越界数字 / 没有数字返回 null。 */
    fun parseBytes(output: String): List<Int>? {
        val values = Regex("\\d+").findAll(output).mapNotNull { it.value.toIntOrNull() }.toList()
        if (values.isEmpty()) return null
        if (values.any { it !in 0..255 }) return null
        return values
    }

    /** 取一段字节当 ASCII 文本（不可打印字符换成空格），再去掉首尾空白。 */
    private fun ascii(bytes: List<Int>, offset: Int, length: Int): String = bytes
        .drop(offset)
        .take(length)
        .map { if (it in 0x20..0x7E) it.toChar() else ' ' }
        .joinToString("")
        .trim()
}
