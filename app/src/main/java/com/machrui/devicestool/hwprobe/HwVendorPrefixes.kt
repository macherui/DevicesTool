package com.machrui.devicestool.hwprobe

/** 型号前缀表里的一条：前缀 → 厂商。 */
data class HwVendorPrefix(val prefix: String, val vendor: HwVendorId) {
    val displayName: String get() = vendor.displayName
}

/**
 * 型号前缀表：厂商代码不在 [HwVendorCodes] 里时的兜底（数据驱动，新增前缀只加一行）。
 *
 * 规则：型号去掉首尾空白、忽略大小写后以某个前缀开头即命中；**长前缀优先**（`SDINF` 先于 `SDIN`）。
 * 命中只是「按型号前缀推断」，页面与诊断都会标注，**不等于**代码表那样有出处的结论；
 * 与代码表冲突时一律以代码表为准（见 [HwVendorCodes.resolve]）。
 */
object HwVendorPrefixes {

    val entries: List<HwVendorPrefix> = listOf(
        // 三星
        HwVendorPrefix("KLUE", HwVendorId.Samsung),
        HwVendorPrefix("KLUC", HwVendorId.Samsung),
        HwVendorPrefix("KLUB", HwVendorId.Samsung),
        HwVendorPrefix("KLU", HwVendorId.Samsung),
        HwVendorPrefix("KM8", HwVendorId.Samsung),
        HwVendorPrefix("SEC", HwVendorId.Samsung),
        // 海力士
        HwVendorPrefix("HN8", HwVendorId.SkHynix),
        HwVendorPrefix("H8H", HwVendorId.SkHynix),
        HwVendorPrefix("HN", HwVendorId.SkHynix),
        // 东芝 / Kioxia
        HwVendorPrefix("THG", HwVendorId.Kioxia),
        HwVendorPrefix("TH58", HwVendorId.Kioxia),
        HwVendorPrefix("TC58", HwVendorId.Kioxia),
        // 镁光
        HwVendorPrefix("MT", HwVendorId.Micron),
        // 闪迪 / 西部数据
        HwVendorPrefix("SDINF", HwVendorId.SanDiskWd),
        HwVendorPrefix("SDIN", HwVendorId.SanDiskWd),
        HwVendorPrefix("WD", HwVendorId.SanDiskWd),
        // 长江存储
        HwVendorPrefix("YMTC", HwVendorId.Ymtc),
        HwVendorPrefix("YM", HwVendorId.Ymtc),
        // 江波龙
        HwVendorPrefix("FNS", HwVendorId.Foresee),
    )

    /** 长前缀优先（同厂商时只影响说明里报的是哪个前缀）。 */
    private val byLength: List<HwVendorPrefix> = entries.sortedByDescending { it.prefix.length }

    init {
        val prefixes = entries.map { it.prefix.uppercase() }
        check(prefixes.size == prefixes.distinct().size) { "型号前缀表里有重复前缀：" + prefixes }
        check(entries.all { it.prefix.isNotBlank() }) { "型号前缀不能为空" }
    }

    /** 型号 → 命中的前缀；认不出（null / 空 / 没有前缀对得上）返回 null。 */
    fun infer(model: String?): HwVendorPrefix? {
        val normalized = model?.trim()?.uppercase() ?: return null
        if (normalized.isEmpty()) return null
        return byLength.firstOrNull { normalized.startsWith(it.prefix.uppercase()) }
    }

    /** 前缀表的一行文本（诊断与页面展示用）：同厂商的前缀合成一组。 */
    fun tableText(): String = entries.groupBy { it.vendor }.entries.joinToString("；") { (vendor, list) ->
        list.joinToString("/") { it.prefix } + " → " + vendor.displayName
    }
}
