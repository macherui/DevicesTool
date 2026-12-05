package com.machrui.devicestool.hwprobe

/**
 * 一套「探测结果 → 文案」的文案（由调用方实现并注入）。
 *
 * 诊断文本与页面用的是**同一份结构**（[HwProbeFieldText]），只是文案不同：
 *  - 诊断侧（[HwProbeDiagnostics]）注入**固定中文** —— 排障材料要格式稳定，不随系统语言变；
 *  - 页面侧（`ui/screen/HwProbeScreen.kt`）注入 string 资源 —— 跟随系统语言。
 */
interface HwProbeStrings {

    /** 「未获取」。 */
    fun notAvailable(): String

    /** 缺失原因（null = 未知原因）。 */
    fun reason(reason: HwMissingReason?): String

    /** 失败原文接在「未获取（原因）」后面的那一段（含分隔符）；原文为空 / 全是空白时返回空串。 */
    fun detailSuffix(detail: String): String

    /** 精确字节数的容量：(10^9 口径的 GB, 2^30 口径的 GiB, 字节数)。 */
    fun capacityExact(decimalGb: String, binaryGib: String, bytes: String): String

    /**
     * 只有标称值的容量：(GB 数值, 口径, 按 10^9 换算的字节数, 按 2^30 换算的字节数)。
     *
     * 两个字节数可能为 null（标称值大到装不进 Long），由实现决定显示成什么。
     */
    fun capacityNominal(
        nominalGb: String,
        kind: HwCapacityKind,
        decimalBytes: Long?,
        binaryBytes: Long?,
    ): String

    /** 容量结尾的来源 / 备注。 */
    fun capacitySource(source: String, kind: HwCapacityKind): String

    /** ROM 容量里「实际块设备」的前缀。 */
    fun blockLabel(): String

    /** 文本字段的来源后缀。 */
    fun fieldSource(source: String?): String
}

/**
 * 「探测结果 → 文案」的**结构**（纯函数，文案全部由 [HwProbeStrings] 注入）。
 *
 * 诊断文本（[HwProbeDiagnostics]）与页面（`ui/screen/HwProbeScreen.kt`）原本各有一份
 * `missingText` / `capacityText` / `romCapacityText` / `fieldText`：分支结构一一对应，只有文案不同。
 * 这里把分支结构收敛成一份，两边各自注入自己的文案。
 *
 * 换算口径仍由 [HwCapacity] 提供（10^9 / 2^30 双口径是刻意保留的）。
 *
 * 注意别和 [HwProbeText] 混了：那个是 `/proc/mv` 文本的解析器。
 */
object HwProbeFieldText {

    /** 「未获取（原因）」+ 可选的失败原文。 */
    fun missing(strings: HwProbeStrings, reason: HwMissingReason?, detail: String): String =
        strings.notAvailable() + "（" + strings.reason(reason) + "）" + strings.detailSuffix(detail)

    /**
     * 容量：有精确字节数时同时给 10^9 与 2^30 两种换算；只有文本原值时两种都列出来、不替它选口径。
     *
     * 字段没有值、或既没有字节数也没有标称值时给「未获取（原因）」。
     */
    fun capacity(strings: HwProbeStrings, field: HwField<HwCapacityInfo>): String {
        val cap = field.value ?: return missing(strings, field.reason, field.detail)
        val bytes = cap.bytes
        val base = if (bytes != null) {
            strings.capacityExact(
                HwCapacity.formatDecimalGb(bytes),
                HwCapacity.formatBinaryGib(bytes),
                HwCapacity.formatBytes(bytes),
            )
        } else {
            val nominalGb = cap.nominalGb ?: return missing(strings, HwMissingReason.ParseFailed, "")
            strings.capacityNominal(
                HwCapacity.formatNominalGb(nominalGb),
                cap.kind,
                HwCapacity.bytesFromDecimalGb(nominalGb),
                HwCapacity.bytesFromBinaryGib(nominalGb),
            )
        }
        return base + strings.capacitySource(cap.source, cap.kind)
    }

    /** ROM 容量：U: 行给的是标称值时，把块设备的实际字节数也列出来（各注来源）。 */
    fun romCapacity(strings: HwProbeStrings, rom: HwRomInfo): String {
        val primary = capacity(strings, rom.capacity)
        if (rom.capacity.value?.kind != HwCapacityKind.Text) return primary
        val block = rom.blockCapacity
        val blockText = block.value?.let { capacity(strings, block) } ?: missing(strings, block.reason, block.detail)
        return primary + "\n" + strings.blockLabel() + " " + blockText
    }

    /** 一个文本字段：值 + 来源后缀；没有值时给「未获取（原因）」。 */
    fun field(strings: HwProbeStrings, field: HwField<String>): String =
        field.value?.let { it + strings.fieldSource(field.source) } ?: missing(strings, field.reason, field.detail)
}
