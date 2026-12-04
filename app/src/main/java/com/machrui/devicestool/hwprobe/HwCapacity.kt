package com.machrui.devicestool.hwprobe

import java.util.Locale

/**
 * 容量换算（纯函数）。
 *
 * 两种口径都摆在明面上，UI 与诊断里都会标明用的是哪一个：
 *  - **GB = 10^9**（存储厂商的标称口径）；
 *  - **GiB = 2^30**（内存 / 文件系统的口径）。
 */
object HwCapacity {

    /** 一个扇区的字节数（`/sys/block/<dev>/size` 的单位）。 */
    const val SECTOR_BYTES: Long = 512L

    /** 1 KiB。 */
    const val KIB: Long = 1024L

    /** 1 GB（10^9）。 */
    const val DECIMAL_GB: Long = 1_000_000_000L

    /** 1 GiB（2^30）。 */
    const val BINARY_GIB: Long = 1_073_741_824L

    /** 扇区数 → 字节；负数 / 溢出返回 null（不截断、不回绕）。 */
    fun bytesFromSectors(sectors: Long): Long? {
        if (sectors < 0) return null
        return try {
            Math.multiplyExact(sectors, SECTOR_BYTES)
        } catch (overflow: ArithmeticException) {
            null
        }
    }

    /** KiB → 字节；负数 / 溢出返回 null。 */
    fun bytesFromKiB(kib: Long): Long? {
        if (kib < 0) return null
        return try {
            Math.multiplyExact(kib, KIB)
        } catch (overflow: ArithmeticException) {
            null
        }
    }

    /** GB 数值按 10^9 换算成字节；非有限数 / 负数 / 超界返回 null。 */
    fun bytesFromDecimalGb(gb: Double): Long? = scale(gb, DECIMAL_GB.toDouble())

    /** GiB 数值按 2^30 换算成字节；非有限数 / 负数 / 超界返回 null。 */
    fun bytesFromBinaryGib(gb: Double): Long? = scale(gb, BINARY_GIB.toDouble())

    /** 字节 → GB（10^9）。 */
    fun decimalGb(bytes: Long): Double = bytes.toDouble() / DECIMAL_GB.toDouble()

    /** 字节 → GiB（2^30）。 */
    fun binaryGib(bytes: Long): Double = bytes.toDouble() / BINARY_GIB.toDouble()

    /** `/sys/block/<dev>/size` 的内容：纯数字的扇区数；其它一律 null。 */
    fun parseSectors(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || !trimmed.all { it.isDigit() }) return null
        return trimmed.toLongOrNull()
    }

    /** `blockdev --getsize64` 的输出：纯数字的字节数；其它一律 null。 */
    fun parseBlockdevBytes(text: String): Long? = parseSectors(text)

    /** `/proc/meminfo` 里 MemTotal 那一行的 KiB 数；找不到 / 格式不对返回 null。 */
    fun parseMemTotalKiB(text: String): Long? {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("MemTotal:") } ?: return null
        val match = Regex("^MemTotal:\\s*(\\d+)\\s*kB$").matchEntire(line) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /** `/proc/meminfo` 里 MemTotal 那一行原文（原始内容里只放这一行）。 */
    fun memTotalLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("MemTotal:") }.orEmpty()

    /** 带千分位的字节数：512,110,190,592。 */
    fun formatBytes(bytes: Long): String = String.format(Locale.US, "%,d", bytes)

    /** GB（10^9），保留 1 位小数。 */
    fun formatDecimalGb(bytes: Long): String = String.format(Locale.US, "%.1f", decimalGb(bytes))

    /** GiB（2^30），保留 1 位小数。 */
    fun formatBinaryGib(bytes: Long): String = String.format(Locale.US, "%.1f", binaryGib(bytes))

    /** 文本里给的 GB 数值：整数不带小数点，其余保留 2 位。 */
    fun formatNominalGb(gb: Double): String =
        if (gb == Math.floor(gb) && !gb.isInfinite()) {
            String.format(Locale.US, "%.0f", gb)
        } else {
            String.format(Locale.US, "%.2f", gb)
        }

    private fun scale(value: Double, factor: Double): Long? {
        if (!value.isFinite() || value < 0.0) return null
        val bytes = value * factor
        if (bytes > 9.0e18) return null
        return Math.round(bytes)
    }
}
