package com.machrui.devicestool.flash

import com.machrui.devicestool.util.ShellQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 刷机脚本的纯 JVM 单元测试（不需要 Robolectric / 真机）。
 *
 * 覆盖的是「扫什么 / 写什么 / 写到哪」这三件最容易出错的事：
 *  - 扫描：`.IMG` 大小写、`_a` / `_b` 槽位后缀、跳过 `mi_`、未知分区丢弃、不是镜像的文件忽略；
 *  - 生成：本机 dd 形态与 fastboot 形态、清数据 / 切换槽位 / 重启三个开关、mi_ 选项；
 *  - 上下文：文件名、槽位解析、SAF document id → 文件系统路径、日志行格式、line-mode 标记。
 */
class FlashScriptTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** 目标机分区表（取自本机或 `fastboot getvar all`）。 */
    private val table = listOf(
        "boot",
        "dtbo",
        "init_boot",
        "vendor_boot",
        "super",
        "userdata",
        "modem",
    )

    private fun entry(file: String, partition: String, slot: String? = null) =
        ImgEntry(
            fileName = file,
            partition = partition,
            slot = slot,
            path = "/sdcard/flash/" + file,
        )

    // —————————————————————————— 扫描 ——————————————————————————

    /** 只认 .img，且分区名要在目标机分区表里；其它文件各归各的「忽略」计数。 */
    @Test
    fun scanMatchesPartitionNamesAndIgnoresOthers() {
        val report = FlashScript.scanReport(
            listOf("boot.img", "dtbo.img", "notes.txt", "nvram.img"),
            table,
        )
        assertEquals(listOf("boot", "dtbo"), report.entries.map { it.partition })
        assertEquals(1, report.ignoredNotImage)
        assertEquals(1, report.ignoredUnknown)
        assertEquals(0, report.ignoredMi)
        assertEquals(2, report.total)
    }

    /** 扩展名大小写不敏感：`BOOT.IMG` 也是 boot。 */
    @Test
    fun scanIsCaseInsensitive() {
        val report = FlashScript.scanReport(listOf("BOOT.IMG", "Dtbo.Img"), table)
        assertEquals(listOf("boot", "dtbo"), report.entries.map { it.partition })
        assertEquals("BOOT.IMG", report.entries[0].fileName)
        assertEquals(null, report.entries[0].slot)
    }

    /** `<partition>_a.img` / `_b.img` 解析出槽位；`init_boot` 这种自带下划线的名字不会被误切。 */
    @Test
    fun scanParsesSlotSuffix() {
        val report = FlashScript.scanReport(
            listOf("boot_a.img", "boot_b.img", "init_boot.img"),
            table,
        )
        assertEquals(listOf("boot", "boot", "init_boot"), report.entries.map { it.partition })
        assertEquals(listOf("a", "b", null), report.entries.map { it.slot })
        assertEquals(
            listOf("boot_a", "boot_b", "init_boot"),
            report.entries.map { if (it.slot == null) it.partition else it.partition + "_" + it.slot },
        )
    }

    /** mi_ 开头的镜像默认跳过（modem / 校准数据这类私有镜像不在「一键刷机」范围里）。 */
    @Test
    fun scanSkipsMiImagesByDefault() {
        val report = FlashScript.scanReport(listOf("mi_modem.img", "boot.img"), table + "mi_modem")
        assertEquals(listOf("boot"), report.entries.map { it.partition })
        assertEquals(1, report.ignoredMi)
    }

    /** 关掉「跳过 mi_」时它们也会被列出来（生成阶段再按选项过滤）。 */
    @Test
    fun scanKeepsMiImagesWhenAsked() {
        val report = FlashScript.scanReport(
            listOf("mi_modem.img", "boot.img"),
            table + "mi_modem",
            skipMi = false,
        )
        assertEquals(listOf("boot", "mi_modem"), report.entries.map { it.partition })
    }

    /** 不在目标机分区表里的镜像直接丢弃：写错分区比不刷更危险。 */
    @Test
    fun scanDropsUnknownPartitions() {
        val report = FlashScript.scanReport(listOf("nvram.img", "persist.img"), table)
        assertTrue(report.entries.isEmpty())
        assertEquals(2, report.ignoredUnknown)
    }

    /** 真目录扫描（纯 JVM）：给出文件名、分区与绝对路径。 */
    @Test
    fun scanReadsRealDirectory() {
        val dir = temp.newFolder("flash")
        dir.resolve("boot.img").writeText("boot")
        dir.resolve("dtbo.img").writeText("dtbo")
        dir.resolve("readme.txt").writeText("not an image")
        val entries = FlashScript.scanImages(dir, table)
        assertEquals(listOf("boot", "dtbo"), entries.map { it.partition })
        assertTrue(entries[0].path.startsWith(dir.absolutePath))
        assertTrue(entries[0].path.endsWith("/boot.img"))
    }

    // —————————————————————————— 生成 ——————————————————————————

    /** 目标=本机：dd 写 /dev/block/by-name，并带 root 自检。 */
    @Test
    fun buildScriptLocalUsesDd() {
        val script = FlashScript.buildScript(
            listOf(entry("boot.img", "boot")),
            table,
            ScriptOptions(),
        )
        assertTrue(script.startsWith("#!/system/bin/sh"))
        assertTrue(
            "缺少 dd 命令行",
            script.contains("dd if='/sdcard/flash/boot.img' of='/dev/block/by-name/boot' bs=1M"),
        )
        assertTrue("缺少 root 自检", script.contains("id -u"))
        assertFalse("本机目标不该出现 fastboot", script.contains("fastboot flash"))
        assertTrue("生成的脚本要能被逐行分派", FlashScript.isLineModeScript(script))
    }

    /** 目标=另一台机：fastboot flash，且不再出现 dd。 */
    @Test
    fun buildScriptFastbootTarget() {
        val script = FlashScript.buildScript(
            listOf(entry("boot.img", "boot")),
            table,
            ScriptOptions(target = ScriptTarget.FASTBOOT),
        )
        assertTrue(
            "缺少 fastboot flash 命令行",
            script.contains("fastboot flash boot '/sdcard/flash/boot.img'"),
        )
        assertFalse(script.contains("dd if="))
        assertTrue("fastboot 目标要有命令存在性提示", script.contains("command -v fastboot"))
    }

    /** 清数据 + 重启：本机走 mkfs.ext4 / reboot，fastboot 走 -w / fastboot reboot。 */
    @Test
    fun buildScriptEraseDataAndReboot() {
        val local = FlashScript.buildScript(
            listOf(entry("boot.img", "boot")),
            table,
            ScriptOptions(eraseData = true, reboot = true),
        )
        assertTrue(local.contains("mkfs.ext4 -F '/dev/block/by-name/userdata'"))
        assertTrue(local.lines().any { it.trim() == "reboot" })

        val fastboot = FlashScript.buildScript(
            listOf(entry("boot.img", "boot")),
            table,
            ScriptOptions(eraseData = true, reboot = true, target = ScriptTarget.FASTBOOT),
        )
        assertTrue(fastboot.contains("fastboot -w"))
        assertTrue(fastboot.contains("fastboot reboot"))
    }

    /** 切换槽位：只写目标槽位，无槽位的镜像补上后缀，最后把活动槽切过去。 */
    @Test
    fun buildScriptSwitchesSlot() {
        val images = listOf(
            entry("boot_a.img", "boot", "a"),
            entry("boot_b.img", "boot", "b"),
            entry("dtbo.img", "dtbo"),
        )
        val local = FlashScript.buildScript(images, table, ScriptOptions(slot = "a"))
        assertTrue(local.contains("of='/dev/block/by-name/boot_a'"))
        assertTrue("无槽位的镜像要补上 _a", local.contains("of='/dev/block/by-name/dtbo_a'"))
        assertFalse("另一个槽位的镜像不该被写入", local.contains("boot_b.img"))
        assertTrue(local.contains("bootctl set-active-boot-slot a"))

        val fastboot = FlashScript.buildScript(
            images,
            table,
            ScriptOptions(slot = "b", target = ScriptTarget.FASTBOOT),
        )
        assertTrue(fastboot.contains("fastboot flash boot_b"))
        assertTrue(fastboot.contains("fastboot --set-active=b"))
        assertFalse(fastboot.contains("boot_a.img"))
    }

    /** 「跳过 mi_」开关：开着一行都不写，关掉才会写。 */
    @Test
    fun buildScriptSkipsMiWhenOptionOn() {
        val images = listOf(entry("mi_modem.img", "mi_modem"), entry("boot.img", "boot"))
        val partitionTable = table + "mi_modem"
        val on = FlashScript.buildScript(images, partitionTable, ScriptOptions(skipMiImages = true))
        assertFalse(on.contains("mi_modem.img'"))
        assertTrue(on.contains("dd if='/sdcard/flash/boot.img'"))

        val off = FlashScript.buildScript(images, partitionTable, ScriptOptions(skipMiImages = false))
        assertTrue(off.contains("dd if='/sdcard/flash/mi_modem.img'"))
    }

    /** 一个都匹配不上时，脚本仍然合法：只有一句提示，不会写任何分区。 */
    @Test
    fun buildScriptWithoutImagesIsStillValid() {
        val script = FlashScript.buildScript(emptyList(), table, ScriptOptions())
        assertTrue(FlashScript.isLineModeScript(script))
        assertFalse(script.contains("dd if="))
        assertTrue(script.contains("没有可写入的镜像"))
    }

    // —————————————————————————— 上下文 ——————————————————————————

    /** 文件名固定 flashing.sh；槽位解析只认末尾 _a / _b。 */
    @Test
    fun fileNameAndSlotParsing() {
        assertEquals("flashing.sh", FlashScript.scriptFileName())
        assertEquals("a", FlashScript.parseSlot("boot_a"))
        assertEquals("b", FlashScript.parseSlot("vendor_boot_b"))
        assertNull(FlashScript.parseSlot("boot"))
        assertNull(FlashScript.parseSlot("init_boot"))
        assertEquals("boot", FlashScript.stripSlot("boot_a"))
        assertEquals("boot", FlashScript.stripSlot("boot"))
        assertTrue(FlashScript.isImageName("Boot.IMG"))
        assertFalse(FlashScript.isImageName("boot.img.bak"))
        assertTrue(FlashScript.isMiImage("mi_modem.img"))
        assertTrue(FlashScript.isMiImage("MI_MODEM.img"))
        assertFalse(FlashScript.isMiImage("boot.img"))
    }

    /** SAF 目录授权拿到的 document id 要能变成 shell 能用的绝对路径。 */
    @Test
    fun safDocumentIdMapsToPath() {
        assertEquals(
            "/storage/emulated/0/Download/flash",
            FlashScript.safDocumentIdToPath("primary:Download/flash"),
        )
        assertEquals(
            "/storage/emulated/0/Download/flash/boot.img",
            FlashScript.safDocumentIdToPath("primary:Download/flash/boot.img"),
        )
        assertEquals("/storage/1234-ABCD/flash", FlashScript.safDocumentIdToPath("1234-ABCD:flash"))
        assertEquals("/storage/emulated/0", FlashScript.safDocumentIdToPath("primary:"))
        assertNull(FlashScript.safDocumentIdToPath("no-volume-id"))
    }

    /** 只有 Devices Tool 生成的脚本才逐行分派；用户自己的脚本整份交给 root shell。 */
    @Test
    fun lineModeMarkerDistinguishesGeneratedScripts() {
        val generated = FlashScript.buildScript(listOf(entry("boot.img", "boot")), table, ScriptOptions())
        assertTrue(FlashScript.isLineModeScript(generated))
        val handWritten = "#!/bin/sh\necho hello\nfastboot flash boot boot.img\n"
        assertFalse(FlashScript.isLineModeScript(handWritten))
        assertFalse(FlashScript.isExecutableLine("# 注释"))
        assertFalse(FlashScript.isExecutableLine("   "))
        assertFalse(FlashScript.isExecutableLine("#!/system/bin/sh"))
        assertTrue(FlashScript.isExecutableLine("  dd if=a of=b  "))
    }

    /** 日志行格式固定（`[flashscript]` 前缀 + 关键数字），界面与单测共用。 */
    @Test
    fun logLinesHaveStableFormat() {
        val report = FlashScript.scanReport(listOf("boot.img", "nvram.img", "notes.txt"), table)
        val scan = FlashScript.formatScanLog("/sdcard/flash", report)
        assertTrue(scan.startsWith("[flashscript] 扫描 /sdcard/flash："))
        assertTrue(scan.contains("1 个可写入镜像"))
        assertTrue(scan.contains("未知分区 1"))
        assertTrue(scan.contains("非镜像 1"))

        val script = FlashScript.buildScript(listOf(entry("boot.img", "boot")), table, ScriptOptions())
        val generated = FlashScript.formatGenerateLog("/sdcard/flash/flashing.sh", script, ScriptOptions())
        assertTrue(generated.startsWith("[flashscript] 生成 flashing.sh → /sdcard/flash/flashing.sh"))
        assertTrue(generated.contains("目标=本机（root dd）"))
        assertTrue(generated.contains("行"))

        val run = FlashScript.formatRunLog("flashing.sh", 12)
        assertTrue(run.startsWith("[flashscript] 执行 flashing.sh"))
        assertTrue(run.contains("12 行"))
    }

    /** `fastboot getvar all` 的 (bootloader) 前缀要能剥掉，重复项去重。 */
    @Test
    fun parsePartitionTableFromGetvarAll() {
        val text = """
            (bootloader) partition-size:boot:0x20000000
            (bootloader) partition-type:boot:raw
            (bootloader) partition-size:dtbo:0x800000
            (bootloader) partition-size:boot:0x20000000
            finished. total time: 0.010s
        """.trimIndent()
        assertEquals(listOf("boot", "dtbo"), FlashScript.parsePartitionTable(text))
        assertTrue(FlashScript.parsePartitionTable("nothing here").isEmpty())
    }

    /** 路径里的单引号要按 shell 规则转义（否则 dd 会把路径截断）。 */
    @Test
    fun shellQuoteEscapesQuotes() {
        assertEquals("'/sdcard/flash/boot.img'", ShellQuote.shellQuote("/sdcard/flash/boot.img"))
        assertEquals("'/sdcard/it'\\''s.img'", ShellQuote.shellQuote("/sdcard/it's.img"))
    }
}
