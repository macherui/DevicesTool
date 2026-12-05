package com.machrui.devicestool.util

import java.util.Locale

/**
 * 字节数 → 人类可读文本（1024 进制，**纯函数**，单测见 `SizeFormatTest`）。
 *
 * 抽出来之前同一套换算散在 5 处（temproot 载荷、临时 Root 页、分区备份、刷写仓库、ROM 查询），
 * 口径有细微差别，而这些全是用户看得见的文案，所以这里**只合并实现、不统一口径**：
 *
 * | 入口 | 调用点 | 口径 |
 * |---|---|---|
 * | [humanReadable] | PartitionBackupArchive.formatBytes | B / KB（1 位）/ MB（1 位）/ GB（2 位）；`<= 0` → `—`；Locale.US |
 * | [humanReadableOrNull] | ImageInfo.readableSize | 同上，但 `<= 0` → null，且沿用系统默认 Locale（旧实现没传 Locale） |
 * | [payloadSize] | PayloadEntry.formatSize、TempRootScreen | B / KB（整数）/ MB（1 位），**没有 GB 档**；负数原样显示 |
 * | [romSize] | RomFormat.humanBytes | B / KB…PB（2 位）；负数 → 空串 |
 *
 * [com.machrui.devicestool.hwprobe.HwCapacity] 的 10^9 / 2^30 双口径是刻意设计的，**不在这里**。
 */
object SizeFormat {

    /** 「未知」的占位（分区备份链路里 0 表示读不到大小，显示成 0 B 会误导）。 */
    const val UNKNOWN: String = "—"

    private const val KIB: Long = 1024L
    private const val MIB: Long = 1024L * 1024L
    private const val GIB: Long = 1024L * 1024L * 1024L

    /** [romSize] 的单位阶梯（1024 进制，KB 起）。 */
    private val UNITS: List<String> = listOf("KB", "MB", "GB", "TB", "PB")

    /**
     * 分区备份 / 刷写进度口径。
     *
     * @param unknown `bytes <= 0` 时返回的文本。
     * @param locale  数字格式的 Locale（备份链路固定 Locale.US）。
     */
    fun humanReadable(bytes: Long, unknown: String = UNKNOWN, locale: Locale = Locale.US): String =
        if (bytes <= 0L) unknown else ladder(bytes, locale)

    /**
     * 同 [humanReadable]，但 `bytes <= 0` 返回 null（大小未知）。
     *
     * [locale] 默认取系统默认的 FORMAT Locale —— 与旧的内联实现（`String.format("%.1f KB", …)`，
     * 不传 Locale）逐字符一致。要统一成 Locale.US 只需要改这一个默认值。
     */
    fun humanReadableOrNull(
        bytes: Long,
        locale: Locale = Locale.getDefault(Locale.Category.FORMAT),
    ): String? = if (bytes <= 0L) null else ladder(bytes, locale)

    /** 载荷口径：B / KB（整数）/ MB（1 位），不设 GB 档（1 GiB 显示成 1024.0 MB）。 */
    fun payloadSize(bytes: Long): String = when {
        bytes >= MIB -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= KIB -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> bytes.toString() + " B"
    }

    /** ROM 卡片口径：B / KB…PB（2 位小数）；负数返回空串。 */
    fun romSize(bytes: Long): String {
        if (bytes < 0) return ""
        if (bytes < KIB) return bytes.toString() + " B"
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < UNITS.size) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.2f %s", value, UNITS[index - 1])
    }

    /** B / KB（1 位）/ MB（1 位）/ GB（2 位）；只处理正数，非正数由调用方决定给什么。 */
    private fun ladder(bytes: Long, locale: Locale): String = when {
        bytes < KIB -> bytes.toString() + " B"
        bytes < MIB -> String.format(locale, "%.1f KB", bytes / 1024.0)
        bytes < GIB -> String.format(locale, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(locale, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }
}
