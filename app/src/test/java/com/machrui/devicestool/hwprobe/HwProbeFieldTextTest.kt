package com.machrui.devicestool.hwprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * [HwProbeFieldText] 的「结构 + 文案注入」与**两套旧渲染**的等价（纯 JVM）。
 *
 *  - 诊断侧：[HwProbeDiagnostics]（固定中文）逐条对比旧实现；
 *  - 页面侧：用 `values-zh-rCN/strings.xml` 里的真实文案实现 [HwProbeStrings]（与 HwProbeScreen 的
 *    注入方式一致），逐条对比旧的 @Composable 实现。
 *
 * 夹具覆盖：精确字节数（三种来源口径）、只有标称值、标称值溢出、字段缺失（有 / 无失败原文）、
 * 既没有字节数也没有标称值、ROM 的「标称 + 块设备 / 标称 + 块设备缺失 / 非标称」三种组合。
 */
class HwProbeFieldTextTest {

    // —— 夹具 ——

    private fun exact(bytes: Long, source: String, kind: HwCapacityKind) =
        HwField(HwCapacityInfo(bytes = bytes, nominalGb = null, source = source, kind = kind))

    private fun nominal(gb: Double, source: String) =
        HwField(HwCapacityInfo(bytes = null, nominalGb = gb, source = source, kind = HwCapacityKind.Text))

    private fun missingCapacity(reason: HwMissingReason?, detail: String = "") =
        HwField<HwCapacityInfo>(value = null, source = null, reason = reason, detail = detail)

    private fun rom(capacity: HwField<HwCapacityInfo>, block: HwField<HwCapacityInfo>) = HwRomInfo(
        vendor = HwVendor(null, null, null, null, HwMissingReason.NoRoot),
        vendorText = HwField(null, null, HwMissingReason.NotProvided),
        capacity = capacity,
        blockCapacity = block,
        model = HwField(null, null, HwMissingReason.NotProvided),
        firmware = HwField(null, null, HwMissingReason.NotProvided),
        serialPresent = false,
    )

    private val capacityFields = listOf(
        exact(512_110_190_592L, "/sys/block/sda/size（扇区数×512）", HwCapacityKind.Sectors),
        exact(509_259_808_768L, "blockdev --getsize64（blockdev）", HwCapacityKind.Blockdev),
        exact(11_741_650_944L, "/proc/meminfo（MemTotal）", HwCapacityKind.MemTotal),
        exact(1L, "x", HwCapacityKind.Sectors),
        exact(Long.MAX_VALUE, "x", HwCapacityKind.Blockdev),
        nominal(12.0, "/proc/mv（cat · app-su（应用内 su -c））"),
        nominal(512.0, "/proc/mv（cat · app-su（应用内 su -c））"),
        nominal(6.5, "/proc/mv"),
        nominal(1.0e19, "/proc/mv"),
        missingCapacity(HwMissingReason.NoRoot),
        missingCapacity(HwMissingReason.NodeMissing, "ls 报错"),
        missingCapacity(null, "   "),
        HwField(HwCapacityInfo(bytes = null, nominalGb = null, source = "x", kind = HwCapacityKind.Text)),
    )

    private val romFixtures = listOf(
        rom(nominal(512.0, "/proc/mv（cat · app-su）"), exact(509_259_808_768L, "/sys/block/sda/size（扇区数×512）", HwCapacityKind.Sectors)),
        rom(nominal(512.0, "/proc/mv（cat · app-su）"), missingCapacity(HwMissingReason.NodeMissing, "ls: /sys/block/sda/size: No such file")),
        rom(nominal(512.0, "/proc/mv（cat · app-su）"), missingCapacity(HwMissingReason.NoRoot)),
        rom(exact(509_259_808_768L, "blockdev --getsize64", HwCapacityKind.Blockdev), exact(1L, "x", HwCapacityKind.Sectors)),
        rom(missingCapacity(HwMissingReason.NoRoot), exact(1L, "x", HwCapacityKind.Sectors)),
    )

    private val fieldFixtures = listOf(
        HwField("KIOXIA", "/sys/block/sda/device/vendor"),
        HwField("THGJFJT2T85BAT0C", null),
        HwField("0300", ""),
        HwField<String>(null, null, HwMissingReason.NotProvided),
        HwField<String>(null, null, HwMissingReason.NodeMissing, "ls 报错"),
        HwField<String>(null, null, null, "  "),
    )

    private val missingFixtures: List<Pair<HwMissingReason?, String>> =
        HwMissingReason.entries.map { it to "" } +
            HwMissingReason.entries.map { it to "失败原文 " + it.name } +
            listOf(null to "", null to "只有原文", null to "   ")

    // —— 旧实现：诊断侧（固定中文，原样复刻） ——

    private fun legacyDiagMissing(reason: HwMissingReason?, detail: String): String {
        val base = "未获取（" + (reason?.label ?: "未知原因") + "）"
        return if (detail.isBlank()) base else base + "：" + detail
    }

    private fun legacyDiagCapacity(field: HwField<HwCapacityInfo>): String {
        val cap = field.value ?: return legacyDiagMissing(field.reason, field.detail)
        val bytes = cap.bytes
        val base = if (bytes != null) {
            HwCapacity.formatDecimalGb(bytes) + " GB（10^9）· " +
                HwCapacity.formatBinaryGib(bytes) + " GiB（2^30）· " +
                HwCapacity.formatBytes(bytes) + " B"
        } else {
            val nominal = cap.nominalGb ?: return legacyDiagMissing(HwMissingReason.ParseFailed, "")
            val decimal = HwCapacity.bytesFromDecimalGb(nominal)?.let { HwCapacity.formatBytes(it) } ?: "?"
            val binary = HwCapacity.bytesFromBinaryGib(nominal)?.let { HwCapacity.formatBytes(it) } ?: "?"
            "标称 " + HwCapacity.formatNominalGb(nominal) + " GB（" + cap.kind.label + "；按 10^9 = " + decimal +
                " B，按 2^30 = " + binary + " B）"
        }
        return base + " · 来源：" + cap.source
    }

    private fun legacyDiagRomCapacity(rom: HwRomInfo): String {
        val primary = legacyDiagCapacity(rom.capacity)
        if (rom.capacity.value?.kind != HwCapacityKind.Text) return primary
        val block = rom.blockCapacity
        val blockLine = block.value?.let { "实际块设备 " + legacyDiagCapacity(block) }
            ?: "实际块设备 " + legacyDiagMissing(block.reason, block.detail)
        return primary + "\n" + blockLine
    }

    private fun legacyDiagField(field: HwField<String>): String =
        field.value?.let { it + "（" + (field.source ?: "") + "）" } ?: legacyDiagMissing(field.reason, field.detail)

    // —— 旧实现：页面侧（string 资源，原样复刻；文案取自 values-zh-rCN） ——

    private val zh: Map<String, String> by lazy {
        val file = File("src/main/res/values-zh-rCN/strings.xml")
        val text = file.readText(StandardCharsets.UTF_8)
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        entry.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun s(name: String, vararg args: Any): String = String.format(Locale.US, zh.getValue(name), *args)

    private fun legacyScreenClip(text: String): String = if (text.length <= 400) text else text.take(400) + "…"

    private fun legacyScreenReason(reason: HwMissingReason?): String = when (reason) {
        HwMissingReason.NoRoot -> s("hwprobe_reason_no_root")
        HwMissingReason.NodeMissing -> s("hwprobe_reason_missing")
        HwMissingReason.ReadEnoent -> s("hwprobe_reason_enoent")
        HwMissingReason.ReadFailed -> s("hwprobe_reason_read_failed")
        HwMissingReason.Empty -> s("hwprobe_reason_empty")
        HwMissingReason.Timeout -> s("hwprobe_reason_timeout")
        HwMissingReason.LaunchFailed -> s("hwprobe_reason_launch_failed")
        HwMissingReason.NotProvided -> s("hwprobe_reason_not_provided")
        HwMissingReason.ParseFailed -> s("hwprobe_reason_parse_failed")
        null -> s("hwprobe_reason_unknown")
    }

    private fun legacyScreenMissing(reason: HwMissingReason?, detail: String): String {
        val base = s("hwprobe_not_available") + "（" + legacyScreenReason(reason) + "）"
        return if (detail.isBlank()) base else base + "\n" + legacyScreenClip(detail)
    }

    private fun legacyScreenCapacity(field: HwField<HwCapacityInfo>): String {
        val cap = field.value ?: return legacyScreenMissing(field.reason, field.detail)
        val bytes = cap.bytes
        val base = if (bytes != null) {
            s("hwprobe_capacity_gb", HwCapacity.formatDecimalGb(bytes)) + " · " +
                s("hwprobe_capacity_gib", HwCapacity.formatBinaryGib(bytes)) + " · " +
                s("hwprobe_capacity_bytes", HwCapacity.formatBytes(bytes))
        } else {
            val nominal = cap.nominalGb ?: return legacyScreenMissing(HwMissingReason.ParseFailed, "")
            val decimal = HwCapacity.bytesFromDecimalGb(nominal) ?: 0L
            val binary = HwCapacity.bytesFromBinaryGib(nominal) ?: 0L
            s("hwprobe_capacity_nominal_label") + " " +
                s("hwprobe_capacity_nominal", HwCapacity.formatNominalGb(nominal)) + "；" +
                s("hwprobe_capacity_nominal_decimal", HwCapacity.formatBytes(decimal)) + "，" +
                s("hwprobe_capacity_nominal_binary", HwCapacity.formatBytes(binary))
        }
        val note = if (cap.kind == HwCapacityKind.MemTotal) {
            "\n" + s("hwprobe_memtotal_note")
        } else {
            ""
        }
        return base + note + "\n" + s("hwprobe_source_line", cap.source)
    }

    private fun legacyScreenRomCapacity(rom: HwRomInfo): String {
        val primary = legacyScreenCapacity(rom.capacity)
        if (rom.capacity.value?.kind != HwCapacityKind.Text) return primary
        val block = rom.blockCapacity
        val blockText = block.value?.let { legacyScreenCapacity(block) } ?: legacyScreenMissing(block.reason, block.detail)
        return primary + "\n" + s("hwprobe_capacity_block_label") + " " + blockText
    }

    private fun legacyScreenField(field: HwField<String>): String {
        val value = field.value ?: return legacyScreenMissing(field.reason, field.detail)
        return value + "\n" + s("hwprobe_source_line", field.source.orEmpty())
    }

    // —— 新结构 + 页面侧注入（与 HwProbeScreen.kt 的 ResourceStrings 一致） ——

    private inner class ZhResourceStrings : HwProbeStrings {

        override fun notAvailable(): String = s("hwprobe_not_available")

        override fun reason(reason: HwMissingReason?): String = legacyScreenReason(reason)

        override fun detailSuffix(detail: String): String =
            if (detail.isBlank()) "" else "\n" + legacyScreenClip(detail)

        override fun capacityExact(decimalGb: String, binaryGib: String, bytes: String): String =
            s("hwprobe_capacity_gb", decimalGb) + " · " +
                s("hwprobe_capacity_gib", binaryGib) + " · " +
                s("hwprobe_capacity_bytes", bytes)

        override fun capacityNominal(
            nominalGb: String,
            kind: HwCapacityKind,
            decimalBytes: Long?,
            binaryBytes: Long?,
        ): String =
            s("hwprobe_capacity_nominal_label") + " " +
                s("hwprobe_capacity_nominal", nominalGb) + "；" +
                s("hwprobe_capacity_nominal_decimal", HwCapacity.formatBytes(decimalBytes ?: 0L)) + "，" +
                s("hwprobe_capacity_nominal_binary", HwCapacity.formatBytes(binaryBytes ?: 0L))

        override fun capacitySource(source: String, kind: HwCapacityKind): String {
            val note = if (kind == HwCapacityKind.MemTotal) "\n" + s("hwprobe_memtotal_note") else ""
            return note + "\n" + s("hwprobe_source_line", source)
        }

        override fun blockLabel(): String = s("hwprobe_capacity_block_label")

        override fun fieldSource(source: String?): String = "\n" + s("hwprobe_source_line", source.orEmpty())
    }

    private val screen = ZhResourceStrings()

    private fun screenMissing(reason: HwMissingReason?, detail: String): String =
        HwProbeFieldText.missing(screen, reason, detail)

    private fun screenCapacity(field: HwField<HwCapacityInfo>): String =
        HwProbeFieldText.capacity(screen, field)

    private fun screenRomCapacity(rom: HwRomInfo): String = HwProbeFieldText.romCapacity(screen, rom)

    private fun screenField(field: HwField<String>): String = HwProbeFieldText.field(screen, field)

    // —— 用例 ——

    @Test
    fun diagnosticsRenderingMatchesLegacy() {
        capacityFields.forEach { field ->
            assertEquals(legacyDiagCapacity(field), HwProbeDiagnostics.capacityText(field))
        }
        romFixtures.forEach { rom ->
            assertEquals(legacyDiagRomCapacity(rom), HwProbeDiagnostics.romCapacityText(rom))
        }
        fieldFixtures.forEach { field ->
            assertEquals(legacyDiagField(field), HwProbeDiagnostics.fieldText(field))
        }
        missingFixtures.forEach { (reason, detail) ->
            assertEquals(legacyDiagMissing(reason, detail), HwProbeDiagnostics.missingText(reason, detail))
        }
    }

    @Test
    fun screenRenderingMatchesLegacy() {
        capacityFields.forEach { field ->
            assertEquals(legacyScreenCapacity(field), screenCapacity(field))
        }
        romFixtures.forEach { rom ->
            assertEquals(legacyScreenRomCapacity(rom), screenRomCapacity(rom))
        }
        fieldFixtures.forEach { field ->
            assertEquals(legacyScreenField(field), screenField(field))
        }
        missingFixtures.forEach { (reason, detail) ->
            assertEquals(legacyScreenMissing(reason, detail), screenMissing(reason, detail))
        }
    }

    /** 诊断文本固定中文（既有决定：排障材料不随系统语言变）；页面侧的文案来自 string 资源。 */
    @Test
    fun diagnosticsTextStaysFixedChinese() {
        assertEquals("未获取（未知原因）", HwProbeDiagnostics.missingText(null, ""))
        assertEquals("未获取（节点不存在）：ls 报错", HwProbeDiagnostics.missingText(HwMissingReason.NodeMissing, "ls 报错"))
        assertEquals(
            "512.1 GB（10^9）· 476.9 GiB（2^30）· 512,110,190,592 B · 来源：/sys/block/sda/size（扇区数×512）",
            HwProbeDiagnostics.capacityText(capacityFields[0]),
        )
        assertEquals(
            "标称 12 GB（文本原值；按 10^9 = 12,000,000,000 B，按 2^30 = 12,884,901,888 B） · 来源：/proc/mv（cat · app-su（应用内 su -c））",
            HwProbeDiagnostics.capacityText(capacityFields[5]),
        )
        // 溢出：诊断写「?」，页面写 0（两边各自的既有行为）
        assertEquals(
            "标称 10000000000000000000 GB（文本原值；按 10^9 = ? B，按 2^30 = ? B） · 来源：/proc/mv",
            HwProbeDiagnostics.capacityText(capacityFields[8]),
        )
        assertEquals(
            "标称 10000000000000000000 GB（节点原值）；按 10^9 = 0 B，按 2^30 = 0 B\n来源：/proc/mv",
            screenCapacity(capacityFields[8]),
        )
        assertEquals("KIOXIA（/sys/block/sda/device/vendor）", HwProbeDiagnostics.fieldText(fieldFixtures[0]))
        // 页面侧文案不是写死的：它来自 values-zh-rCN
        assertEquals("未获取", zh["hwprobe_not_available"])
        assertEquals("来源：%1\$s", zh["hwprobe_source_line"])
        assertFalse(HwProbeDiagnostics.missingText(null, "").contains("Not available"))
    }

    @Test
    fun realDeviceReportsRenderIdentically() {
        val reports = listOf(
            HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly())),
            HwProbeRunner.run(listOf(HwProbeScenarios.nuwaRealDevice())),
            HwProbeRunner.run(HwProbeScenarios.nuwaWithWireless()),
            HwProbeRunner.run(listOf(HwProbeScenarios.allMissing())),
            HwProbeRunner.run(HwProbeScenarios.noDomain()),
        )
        reports.forEach { report ->
            listOf(report.ram.capacity, report.rom.capacity, report.rom.blockCapacity).forEach { field ->
                assertEquals(legacyDiagCapacity(field), HwProbeDiagnostics.capacityText(field))
                assertEquals(legacyScreenCapacity(field), screenCapacity(field))
            }
            assertEquals(legacyDiagRomCapacity(report.rom), HwProbeDiagnostics.romCapacityText(report.rom))
            assertEquals(legacyScreenRomCapacity(report.rom), screenRomCapacity(report.rom))
            listOf(report.rom.vendorText, report.rom.model, report.rom.firmware).forEach { field ->
                assertEquals(legacyDiagField(field), HwProbeDiagnostics.fieldText(field))
                assertEquals(legacyScreenField(field), screenField(field))
            }
        }
    }
}
