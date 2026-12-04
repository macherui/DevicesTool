package com.machrui.devicestool.hwprobe

/** 厂商代码属于哪一类器件（两套编号空间互不相通）。 */
enum class HwVendorKind(val label: String) {
    Dram("DRAM"),
    Ufs("UFS"),
}

/** 映射表里的一条：代码 → 厂商名 + 出处。 */
data class HwVendorEntry(
    val kind: HwVendorKind,
    val code: Int,
    val nameZh: String,
    val nameEn: String,
    /** 出处（实测机型）。没有出处的条目一律不进这张表。 */
    val source: String,
) {
    val displayName: String get() = "$nameZh $nameEn"
}

/**
 * 厂商代码映射表。
 *
 * **只放有实测出处的条目**，其余一律不猜：查不到的代码显示「未知厂商 (0xXX)」并保留原值。
 *
 * | 器件 | 代码 | 厂商 | 出处 |
 * |---|---|---|---|
 * | DRAM | 0x06 | 力晶半导体 Powerchip | 13 Pro 与 15 Ultra 实测 |
 * | UFS | 0x0198 | 东芝 Kioxia | 13 Pro 实测（型号前缀 THG 佐证） |
 * | UFS | 0x01ad | 海力士 SK hynix | 15 Ultra 实测 |
 */
object HwVendorCodes {

    val entries: List<HwVendorEntry> = listOf(
        HwVendorEntry(HwVendorKind.Dram, 0x06, "力晶半导体", "Powerchip", "13 Pro 与 15 Ultra 实测"),
        HwVendorEntry(HwVendorKind.Ufs, 0x0198, "东芝", "Kioxia", "13 Pro 实测（型号前缀 THG 佐证）"),
        HwVendorEntry(HwVendorKind.Ufs, 0x01AD, "海力士", "SK hynix", "15 Ultra 实测"),
    )

    /** 查映射表；查不到返回 null（调用方必须显示「未知厂商」而不是猜一个名字）。 */
    fun lookup(kind: HwVendorKind, code: Int): HwVendorEntry? =
        entries.firstOrNull { it.kind == kind && it.code == code }

    /** 展示名：命中给名字；查不到一律「未知厂商 (原值)」。 */
    fun displayName(kind: HwVendorKind, rawCode: String, code: Int?): String {
        val entry = code?.let { lookup(kind, it) }
        return entry?.displayName ?: "未知厂商 (" + rawCode + ")"
    }

    /** 代码的规范化十六进制写法：补到偶数位（0x06 / 0x0198 / 0x01ad）。 */
    fun hex(code: Int): String {
        val digits = code.toString(16)
        return "0x" + if (digits.length % 2 == 1) "0" + digits else digits
    }

    /** 整张表的一行文本（页面与诊断里展示用）。 */
    fun tableText(): String = entries.joinToString("；") {
        it.kind.label + " " + hex(it.code) + " → " + it.displayName + "（" + it.source + "）"
    }
}
