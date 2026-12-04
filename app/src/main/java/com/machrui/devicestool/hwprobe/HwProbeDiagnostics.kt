package com.machrui.devicestool.hwprobe

/**
 * 诊断信息拼接（纯函数）。
 *
 * 文本固定用中文：这是给用户复制回传的排障材料，格式稳定比随界面语言变化更重要
 * （与 [com.machrui.devicestool.logging.AppLog] 的日志文案同一取向）。
 *
 * **不含敏感信息**：序列号节点（[HwProbeSpec.sensitive]）只记「读到了 / 长度」，值不进文本。
 */
object HwProbeDiagnostics {

    /** 输出预览最多留多少字符。 */
    const val PREVIEW_LIMIT: Int = 200

    /** 文本预览：去掉首尾空白、换行折成一行、超长截断并注明原长度。 */
    fun preview(text: String, limit: Int = PREVIEW_LIMIT): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val inlined = trimmed.take(limit).replace("\r\n", "\n").replace('\n', '⏎')
        return if (trimmed.length <= limit) inlined else inlined + " …（共 " + trimmed.length + " 字符，已截断）"
    }

    /** 一次尝试的输出预览；敏感字段返回 null（调用方自己给「已隐藏」文案）。 */
    fun outputPreview(attempt: HwProbeAttempt): String? {
        if (attempt.spec.sensitive) return null
        val text = preview(attempt.stdout)
        return if (attempt.result.truncated) text + " …（输出超过上限，已截断）" else text
    }

    fun existsText(exists: Boolean?): String = when (exists) {
        true -> "是"
        false -> "否"
        null -> "未知"
    }

    fun vendorText(vendor: HwVendor): String = when {
        vendor.name != null -> vendor.name + "（" + (vendor.source ?: "") + "）"
        vendor.rawCode != null && vendor.code != null -> "未知厂商 (" + vendor.rawCode + ")（" + (vendor.source ?: "") + "）"
        vendor.rawCode != null -> "未获取（代码无法解析：" + vendor.rawCode + "）"
        else -> missingText(vendor.reason, vendor.detail)
    }

    fun codeText(vendor: HwVendor): String = when {
        vendor.rawCode != null && vendor.code != null -> {
            val normalized = HwVendorCodes.hex(vendor.code)
            // 只给规范化写法；原文不同时另注「原值」，不用「=」并列
            if (vendor.rawCode == normalized) normalized else normalized + "（原值 " + vendor.rawCode + "）"
        }
        vendor.rawCode != null -> vendor.rawCode + "（无法解析）"
        else -> missingText(vendor.reason, vendor.detail)
    }

    fun missingText(reason: HwMissingReason?, detail: String): String {
        val base = "未获取（" + (reason?.label ?: "未知原因") + "）"
        return if (detail.isBlank()) base else base + "：" + detail
    }

    fun capacityText(field: HwField<HwCapacityInfo>): String {
        val cap = field.value ?: return missingText(field.reason, field.detail)
        val bytes = cap.bytes
        val base = if (bytes != null) {
            HwCapacity.formatDecimalGb(bytes) + " GB（10^9）· " +
                HwCapacity.formatBinaryGib(bytes) + " GiB（2^30）· " +
                HwCapacity.formatBytes(bytes) + " B"
        } else {
            val nominal = cap.nominalGb ?: return missingText(HwMissingReason.ParseFailed, "")
            val decimal = HwCapacity.bytesFromDecimalGb(nominal)?.let { HwCapacity.formatBytes(it) } ?: "?"
            val binary = HwCapacity.bytesFromBinaryGib(nominal)?.let { HwCapacity.formatBytes(it) } ?: "?"
            "标称 " + HwCapacity.formatNominalGb(nominal) + " GB（" + cap.kind.label + "；按 10^9 = " + decimal +
                " B，按 2^30 = " + binary + " B）"
        }
        return base + " · 来源：" + cap.source
    }

    /** ROM 容量：U: 行给的是标称值时，把块设备的实际字节数也列出来（各注来源）。 */
    fun romCapacityText(rom: HwRomInfo): String {
        val primary = capacityText(rom.capacity)
        if (rom.capacity.value?.kind != HwCapacityKind.Text) return primary
        val block = rom.blockCapacity
        val blockLine = block.value?.let { "实际块设备 " + capacityText(block) }
            ?: "实际块设备 " + missingText(block.reason, block.detail)
        return primary + "\n" + blockLine
    }

    fun fieldText(field: HwField<String>): String =
        field.value?.let { it + "（" + (field.source ?: "") + "）" } ?: missingText(field.reason, field.detail)

    /** 一次尝试的一行明细。 */
    fun attemptLine(attempt: HwProbeAttempt): String {
        val output = outputPreview(attempt) ?: "已隐藏（敏感字段，长度 " + attempt.stdout.trim().length + "）"
        return "[" + attempt.kind.label + "] " + attempt.displayPath +
            " | " + attempt.method.label +
            " | " + attempt.domain.label +
            " | 存在=" + existsText(attempt.exists) +
            " | 可读=" + (if (attempt.readable) "是" else "否") +
            " | 退出码=" + (attempt.exitCode?.toString() ?: "-") +
            " | 错误=" + attempt.errorText.ifEmpty { "无" } +
            " | 输出=" + output.ifEmpty { "（空）" } +
            (if (attempt.note.isEmpty()) "" else " | 备注=" + attempt.note)
    }

    /** 整份诊断文本。 */
    fun build(report: HwProbeReport, header: String = "", timestamp: String = ""): String = buildString {
        appendLine("[DevicesTool] RAM/ROM 厂商探测诊断")
        if (header.isNotBlank()) appendLine("设备: " + header)
        if (timestamp.isNotBlank()) appendLine("时间: " + timestamp)
        appendLine(
            "执行域: " + report.domains.joinToString("；") {
                it.domain.label + "=" + (if (it.available) "可用(" + it.detail + ")" else "不可用(" + it.detail + ")")
            },
        )
        appendLine("厂商代码映射表: " + HwVendorCodes.tableText())
        appendLine()
        appendLine("== 数据来源 ==")
        if (report.sources.isEmpty()) appendLine("未获取到可用来源") else report.sources.forEach { appendLine(it) }
        appendLine()
        appendLine("== RAM ==")
        appendLine("厂商: " + vendorText(report.ram.vendor))
        appendLine("厂商代码: " + codeText(report.ram.vendor))
        appendLine("容量: " + capacityText(report.ram.capacity))
        appendLine()
        appendLine("== ROM ==")
        appendLine("厂商: " + vendorText(report.rom.vendor))
        appendLine("厂商名（sysfs / INQUIRY 原值）: " + fieldText(report.rom.vendorText))
        appendLine("厂商代码: " + codeText(report.rom.vendor))
        appendLine("容量: " + romCapacityText(report.rom))
        appendLine("型号: " + fieldText(report.rom.model))
        appendLine("固件版本: " + fieldText(report.rom.firmware))
        appendLine("序列号: " + if (report.rom.serialPresent) "已读取（值已隐藏）" else "未读取到")
        appendLine()
        appendLine("== 原始内容 ==")
        if (report.rawTexts.isEmpty()) appendLine("（没有读到任何内容）") else appendLine(report.rawText())
        appendLine()
        appendLine("== 目录项（ls）==")
        if (report.listings.isEmpty()) {
            appendLine("（没有列出任何目录）")
        } else {
            report.listings.forEach { listing ->
                appendLine(listing.path + ": " + listing.names.joinToString(", ").ifEmpty { "（空）" })
            }
        }
        appendLine()
        appendLine("== 探测明细 ==")
        appendLine("格式: [分类] 路径 | 读法 | 执行域 | 存在 | 可读 | 退出码 | 错误原文 | 输出前" + PREVIEW_LIMIT + "字符 | 备注")
        report.attempts.forEach { appendLine(attemptLine(it)) }
    }.trimEnd()
}
