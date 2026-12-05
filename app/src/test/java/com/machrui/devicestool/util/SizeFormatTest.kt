package com.machrui.devicestool.util

import com.machrui.devicestool.flash.ImageInfo
import com.machrui.devicestool.flash.PartitionBackupArchive
import com.machrui.devicestool.hwprobe.HwCapacity
import com.machrui.devicestool.romquery.RomFormat
import com.machrui.devicestool.temproot.payload.PayloadEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/**
 * [SizeFormat] 四个口径与**旧实现**的逐字符等价（纯 JVM）。
 *
 * 旧实现是在用例里原样复刻的（`legacy*`）。边界值覆盖 0、1023、1024、1 MiB、1 GiB、负数、超大值；
 * 四种口径的差别（`—` / null / 无 GB 档 / 两位小数到 PB）是用户看得见的文案，所以只合并实现、不统一口径。
 */
class SizeFormatTest {

    // —— 旧实现（原样复刻） ——

    /** flash/PartitionBackup.kt 的 `PartitionBackupArchive.formatBytes`。 */
    private fun legacyFormatBytes(bytes: Long): String = when {
        bytes <= 0L -> "—"
        bytes < 1024L -> bytes.toString() + " B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    /** flash/FlasherRepository.kt 里 `ImageInfo.readableSize` 的内联逻辑。 */
    private fun legacyReadableSize(size: Long): String? = when {
        size <= 0L -> null
        size < 1024L -> "$size B"
        size < 1024L * 1024 -> String.format("%.1f KB", size / 1024.0)
        size < 1024L * 1024 * 1024 -> String.format("%.1f MB", size / (1024.0 * 1024))
        else -> String.format("%.2f GB", size / (1024.0 * 1024 * 1024))
    }

    /** temproot/payload/PayloadEntry.kt 与 ui/screen/TempRootScreen.kt 的 `formatSize`。 */
    private fun legacyFormatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L ->
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> bytes.toString() + " B"
    }

    /** romquery/RomFormat.kt 的 `humanBytes`。 */
    private fun legacyHumanBytes(bytes: Long): String {
        if (bytes < 0) return ""
        if (bytes < 1024) return bytes.toString() + " B"
        val units = listOf("KB", "MB", "GB", "TB", "PB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < units.size) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.2f %s", value, units[index - 1])
    }

    private val boundaries = listOf(
        Long.MIN_VALUE,
        -1024L,
        -1L,
        0L,
        1L,
        512L,
        1023L,
        1024L,
        1025L,
        1536L,
        1024L * 1024 - 1,
        1024L * 1024,
        1024L * 1024 + 1,
        1024L * 1024 * 3 / 2,
        1024L * 1024 * 1024 - 1,
        1024L * 1024 * 1024,
        2L * 1024 * 1024 * 1024,
        1024L * 1024 * 1024 * 1024,
        1024L * 1024 * 1024 * 1024 * 1024,
        Long.MAX_VALUE,
    )

    @Test
    fun standardEntryMatchesLegacyPartitionBackup() {
        boundaries.forEach { bytes ->
            assertEquals("bytes=" + bytes, legacyFormatBytes(bytes), SizeFormat.humanReadable(bytes))
        }
    }

    @Test
    fun nullableEntryMatchesLegacyImageInfo() {
        boundaries.forEach { bytes ->
            assertEquals("bytes=" + bytes, legacyReadableSize(bytes), SizeFormat.humanReadableOrNull(bytes))
        }
    }

    @Test
    fun payloadEntryMatchesLegacyPayloadEntry() {
        boundaries.forEach { bytes ->
            assertEquals("bytes=" + bytes, legacyFormatSize(bytes), SizeFormat.payloadSize(bytes))
        }
    }

    @Test
    fun romEntryMatchesLegacyRomFormat() {
        boundaries.forEach { bytes ->
            assertEquals("bytes=" + bytes, legacyHumanBytes(bytes), SizeFormat.romSize(bytes))
        }
    }

    @Test
    fun boundaryValues() {
        // 分区备份 / 刷写进度口径
        assertEquals("—", SizeFormat.humanReadable(0))
        assertEquals("—", SizeFormat.humanReadable(-1))
        assertEquals("—", SizeFormat.humanReadable(Long.MIN_VALUE))
        assertEquals("1023 B", SizeFormat.humanReadable(1023))
        assertEquals("1.0 KB", SizeFormat.humanReadable(1024))
        assertEquals("1.0 MB", SizeFormat.humanReadable(1024L * 1024))
        assertEquals("1.00 GB", SizeFormat.humanReadable(1024L * 1024 * 1024))
        assertEquals("8589934592.00 GB", SizeFormat.humanReadable(Long.MAX_VALUE))
        // 大小未知 → null
        assertNull(SizeFormat.humanReadableOrNull(0))
        assertNull(SizeFormat.humanReadableOrNull(-1))
        assertEquals("1023 B", SizeFormat.humanReadableOrNull(1023))
        assertEquals("1.00 GB", SizeFormat.humanReadableOrNull(1024L * 1024 * 1024))
        // 载荷口径：KB 不带小数、没有 GB 档、负数原样
        assertEquals("0 B", SizeFormat.payloadSize(0))
        assertEquals("-1 B", SizeFormat.payloadSize(-1))
        assertEquals("1023 B", SizeFormat.payloadSize(1023))
        assertEquals("1 KB", SizeFormat.payloadSize(1024))
        assertEquals("1.0 MB", SizeFormat.payloadSize(1024L * 1024))
        assertEquals("1024.0 MB", SizeFormat.payloadSize(1024L * 1024 * 1024))
        // ROM 口径：两位小数到 PB、负数空串
        assertEquals("", SizeFormat.romSize(-1))
        assertEquals("1023 B", SizeFormat.romSize(1023))
        assertEquals("1.00 KB", SizeFormat.romSize(1024))
        assertEquals("1.00 MB", SizeFormat.romSize(1024L * 1024))
        assertEquals("1.00 GB", SizeFormat.romSize(1024L * 1024 * 1024))
        assertEquals("1.00 TB", SizeFormat.romSize(1024L * 1024 * 1024 * 1024))
        assertEquals("8192.00 PB", SizeFormat.romSize(Long.MAX_VALUE))
    }

    /** 旧的内联实现没传 Locale（跟随系统默认）；合并后必须仍然如此，否则德语等环境会从 "1.5 KB" 变成 "1.5 KB"。 */
    @Test
    fun nullableEntryKeepsTheSystemLocaleOfTheOldInlineCode() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1,5 KB", legacyReadableSize(1536L))
            assertEquals("1,5 KB", SizeFormat.humanReadableOrNull(1536L))
            // 分区备份口径固定 Locale.US，不受系统默认影响
            assertEquals("1.5 KB", legacyFormatBytes(1536L))
            assertEquals("1.5 KB", SizeFormat.humanReadable(1536L))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun callSitesUseTheSharedImplementation() {
        boundaries.forEach { bytes ->
            assertEquals("bytes=" + bytes, SizeFormat.humanReadable(bytes), PartitionBackupArchive.formatBytes(bytes))
            assertEquals("bytes=" + bytes, SizeFormat.humanReadableOrNull(bytes), ImageInfo("boot.img", bytes).readableSize)
            assertEquals("bytes=" + bytes, SizeFormat.payloadSize(bytes), PayloadEntry.formatSize(bytes))
            assertEquals("bytes=" + bytes, SizeFormat.romSize(bytes), RomFormat.humanBytes(bytes))
        }
    }

    /** HwCapacity 的 10^9 / 2^30 双口径刻意不同，**没有**并进来。 */
    @Test
    fun hwCapacityDualScaleStaysIndependent() {
        assertEquals("512,110,190,592", HwCapacity.formatBytes(512_110_190_592L))
        assertEquals("512.1", HwCapacity.formatDecimalGb(512_110_190_592L))
        assertEquals("476.9", HwCapacity.formatBinaryGib(512_110_190_592L))
    }
}
