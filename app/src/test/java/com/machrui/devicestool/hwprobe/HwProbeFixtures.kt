package com.machrui.devicestool.hwprobe

import java.util.Locale

/**
 * 测试用的假执行域 + 几套实机样本（单测与截图用例共用）。
 *
 * 样本全部来自真机实测输出（13 Pro / nuwa 与 15 Ultra），只把机型相关的值换进去，
 * 命令、节点名、错误原文的形态都保持原样。
 */
class FakeHwProbeShell(
    override val domain: HwProbeDomain,
    private val uid: String = "0",
    private val preflightResult: String? = null,
    /** `id -u` 的结果；null = 正常返回 [uid]（域可用）。 */
    private val rootCheck: HwShellResult? = null,
    private val handler: (String) -> HwShellResult,
) : HwProbeShell {

    /** 这个域实际跑过的每一条命令（按顺序）。 */
    val commands: MutableList<String> = mutableListOf()

    override fun preflight(): String? = preflightResult

    override fun exec(command: String, timeoutMs: Long): HwShellResult {
        commands += command
        if (command == HwProbePlan.ROOT_CHECK_COMMAND) {
            return rootCheck ?: HwShellResult(exitCode = 0, stdout = uid + "\n")
        }
        return handler(command)
    }
}

/** 常用的几种原始结果。 */
object HwProbeResults {

    private val byCommand: Map<String, HwProbeSpec> = HwProbePlan.specs.associateBy { it.command }

    fun ok(stdout: String): HwShellResult = HwShellResult(exitCode = 0, stdout = stdout)

    fun enoent(path: String, tool: String = "cat"): HwShellResult =
        HwShellResult(exitCode = 1, stderr = tool + ": " + path + ": No such file or directory\n")

    fun denied(path: String): HwShellResult =
        HwShellResult(exitCode = 1, stderr = "cat: " + path + ": Permission denied\n")

    /** 一条命令「节点不存在」时的原始结果（工具名与路径取自探测计划）。 */
    fun missingFor(command: String): HwShellResult {
        val spec = byCommand[command]
        return enoent(spec?.path ?: command, command.substringBefore(' '))
    }
}

/** 按命令 / 探测 id 预设结果；没预设的一律「节点不存在」。 */
class HwProbeScenario {

    private val results = LinkedHashMap<String, HwShellResult>()

    fun on(command: String, result: HwShellResult): HwProbeScenario = apply { results[command] = result }

    fun onId(id: String, result: HwShellResult): HwProbeScenario = apply {
        results[HwProbePlan.byId.getValue(id).command] = result
    }

    fun handler(): (String) -> HwShellResult = { command ->
        results[command] ?: HwProbeResults.missingFor(command)
    }
}

object HwProbeScenarios {

    /** 13 Pro 实测：`D: 0x06 12` / `U: 0x0198 512 THGJFJT2T85BAT0C 0300`。 */
    const val PROC_MV_13PRO: String = "D: 0x06 12\nU: 0x0198 512 THGJFJT2T85BAT0C 0300\n"

    /** 15 Ultra 实测：`D: 0x06 16` / `U: 0x01ad 512 HN8T271EJKX152 X004`。 */
    const val PROC_MV_15ULTRA: String = "D: 0x06 16\nU: 0x01ad 512 HN8T271EJKX152 X004\n"

    /** Redmi K50（rubens / 22041211AC，kernel 5.10.237-Fuutao）实测：`D: 0x01 8` / `U: 0x01ce 256 KLUEG8UHGC-B0E1 0700`。 */
    const val PROC_MV_K50: String = "D: 0x01 8\nU: 0x01ce 256 KLUEG8UHGC-B0E1 0700\n"

    /** 13 Pro 实测的 /proc/meminfo 头几行。 */
    const val MEMINFO_13PRO: String =
        "MemTotal:       11466456 kB\nMemFree:          248232 kB\nMemAvailable:    4788332 kB\n"

    /**
     * 13 Pro 实测的 dmesg 片段：含 IP / MAC 的无关行（wlan / rmnet / bt）不能进诊断，
     * 命中关键字的那一行里的 IP 也要打码。
     */
    const val DMESG_13PRO: String =
        "[    0.000000] Linux version 5.15.195-Reimu-gde67e247c8ac-dirty\n" +
            "[    0.000000] DRAM: 12GB LPDDR5X\n" +
            "[    1.234567] ddr freq scaling enabled\n" +
            "[    2.000000] memory: 11466456K/12582912K available\n" +
            "[    2.500000] ddr thermal: sensor 192.168.5.7 reported\n" +
            "[    3.000000] wlan: connected to 192.168.5.7\n" +
            "[    3.100000] rmnet: peer 117.128.103.4\n" +
            "[    3.200000] bt: mac 02:00:00:44:55:66\n" +
            "[    4.000000] random: crng init done\n"

    /** 13 Pro 实测：/sys/block/sda/device/ 的 ls -l（有 inquiry / unit_descriptor，没有 fwrev）。 */
    const val SDA_DEVICE_LS_13PRO: String = """
total 0
drwxr-xr-x 2 root root    0 2026-12-04 21:22 .
drwxr-xr-x 5 root root    0 2026-12-04 21:22 ..
-r--r--r-- 1 root root 4096 2026-12-04 21:22 vendor
-r--r--r-- 1 root root 4096 2026-12-04 21:22 model
-r--r--r-- 1 root root 4096 2026-12-04 21:22 rev
-r--r--r-- 1 root root 4096 2026-12-04 21:22 inquiry
-r--r--r-- 1 root root 4096 2026-12-04 21:22 serial
drwxr-xr-x 2 root root    0 2026-12-04 21:22 unit_descriptor
lrwxrwxrwx 1 root root    0 2026-12-04 21:22 subsystem -> ../../../../bus/scsi
"""

    /** 序列号只用来证明「值不会泄漏」，不要用真机的。 */
    const val SERIAL: String = "TESTSERIAL0001\n"

    /** 512,110,190,592 B ÷ 512 = 1,000,215,216 个扇区（早期样本）。 */
    const val SDA_SIZE_SECTORS: String = "1000215216\n"
    const val SDA_SIZE_BYTES: Long = 512_110_190_592L

    /** 13 Pro 真机实测：blockdev --getsize64 = 509,259,808,768 B（994,648,064 个扇区）。 */
    const val SDA_SIZE_SECTORS_13PRO: String = "994648064\n"
    const val SDA_SIZE_BYTES_13PRO: Long = 509_259_808_768L

    fun lsLine(path: String): String = "-r--r--r-- 1 root root 4096 2026-12-04 21:22 " + path + "\n"

    /** 标准 INQUIRY 响应（偏移 8 厂商 / 16 产品 / 32 修订）按 `od -An -v -tu1` 的样子输出。 */
    fun inquiryOd(vendor: String, product: String, revision: String): String {
        val bytes = IntArray(40)
        vendor.padEnd(8).take(8).forEachIndexed { i, c -> bytes[8 + i] = c.code }
        product.padEnd(16).take(16).forEachIndexed { i, c -> bytes[16 + i] = c.code }
        revision.padEnd(4).take(4).forEachIndexed { i, c -> bytes[32 + i] = c.code }
        return bytes.toList().chunked(16).joinToString("\n") { chunk ->
            chunk.joinToString(" ") { String.format(Locale.US, "%3d", it) }
        } + "\n"
    }

    /** 13 Pro：/proc/mv 存在但应用内 su 读不到；sysfs / meminfo / 容量照常。 */
    fun sysfs13Pro(): HwProbeScenario = HwProbeScenario()
        .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
        .onId(HwProbePlan.MEMINFO_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.MEMINFO)))
        .onId(HwProbePlan.MEMINFO_ID, HwProbeResults.ok(MEMINFO_13PRO))
        .onId(HwProbePlan.DMESG_ID, HwProbeResults.ok(DMESG_13PRO))
        .onId(HwProbePlan.SDA_DEVICE_LS_ID, HwProbeResults.ok(SDA_DEVICE_LS_13PRO))
        .onId(HwProbePlan.SDA_VENDOR_ID, HwProbeResults.ok("KIOXIA  \n"))
        .onId(HwProbePlan.SDA_MODEL_ID, HwProbeResults.ok("THGJFJT2T85BAT0C\n"))
        .onId(HwProbePlan.SDA_REV_ID, HwProbeResults.ok("0300\n"))
        .onId(HwProbePlan.SDA_SERIAL_ID, HwProbeResults.ok(SERIAL))
        .onId(HwProbePlan.SDA_INQUIRY_ID, HwProbeResults.ok(inquiryOd("KIOXIA", "THGJFJT2T85BAT0C", "0300")))
        .onId(HwProbePlan.SDA_SIZE_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.SDA_SIZE)))
        .onId(HwProbePlan.SDA_SIZE_ID, HwProbeResults.ok(SDA_SIZE_SECTORS))
        .onId(HwProbePlan.BLOCKDEV_LS_ID, HwProbeResults.ok("brw------- 1 root root 8, 0 2026-12-04 21:22 /dev/block/sda\n"))
        .onId(HwProbePlan.BLOCKDEV_ID, HwProbeResults.ok(SDA_SIZE_BYTES.toString() + "\n"))
        .onId(HwProbePlan.SYS_BLOCK_LS_ID, HwProbeResults.ok("dm-0\ndm-1\nsda\nsda1\n"))

    /** 13 Pro，只有应用内 su 一个域（/proc/mv 读不到）。 */
    fun nuwaSysfsOnly(): FakeHwProbeShell =
        FakeHwProbeShell(HwProbeDomain.Su, uid = "0", handler = sysfs13Pro().handler())

    /**
     * 13 Pro 真机实测（2.12 验证）：应用内 su 能读到 /proc/mv；sysfs 给 KIOXIA / 型号 / 0300；
     * blockdev 509,259,808,768 B；/sys/class/mmc_host 不存在。
     */
    fun nuwaRealDevice(): FakeHwProbeShell = FakeHwProbeShell(
        HwProbeDomain.Su,
        uid = "0",
        handler = HwProbeScenario()
            .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
            .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok(PROC_MV_13PRO))
            .onId(HwProbePlan.MEMINFO_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.MEMINFO)))
            .onId(HwProbePlan.MEMINFO_ID, HwProbeResults.ok(MEMINFO_13PRO))
            .onId(HwProbePlan.DMESG_ID, HwProbeResults.ok(DMESG_13PRO))
            .onId(HwProbePlan.SDA_DEVICE_LS_ID, HwProbeResults.ok(SDA_DEVICE_LS_13PRO))
            .onId(HwProbePlan.SDA_VENDOR_ID, HwProbeResults.ok("KIOXIA  \n"))
            .onId(HwProbePlan.SDA_MODEL_ID, HwProbeResults.ok("THGJFJT2T85BAT0C\n"))
            .onId(HwProbePlan.SDA_REV_ID, HwProbeResults.ok("0300\n"))
            .onId(HwProbePlan.SDA_SERIAL_ID, HwProbeResults.ok(SERIAL))
            .onId(HwProbePlan.SDA_INQUIRY_ID, HwProbeResults.ok(inquiryOd("KIOXIA", "THGJFJT2T85BAT0C", "0300")))
            .onId(HwProbePlan.SDA_SIZE_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.SDA_SIZE)))
            .onId(HwProbePlan.SDA_SIZE_ID, HwProbeResults.ok(SDA_SIZE_SECTORS_13PRO))
            .onId(HwProbePlan.BLOCKDEV_LS_ID, HwProbeResults.ok("brw------- 1 root root 8, 0 2026-12-04 21:22 /dev/block/sda\n"))
            .onId(HwProbePlan.BLOCKDEV_ID, HwProbeResults.ok(SDA_SIZE_BYTES_13PRO.toString() + "\n"))
            .onId(HwProbePlan.SYS_BLOCK_LS_ID, HwProbeResults.ok("dm-0\ndm-1\nsda\nsda1\n"))
            .handler(),
    )

    /**
     * 13 Pro + 无线调试已连接：su 域读 /proc/mv 返回 ENOENT，Shizuku 未授权，
     * 无线调试（shell 域）能读。
     */
    fun nuwaWithWireless(): List<FakeHwProbeShell> {
        val procMvReads = HwProbePlan.PROC_MV_READ_IDS.map { HwProbePlan.byId.getValue(it).command }.toSet()
        return listOf(
            FakeHwProbeShell(HwProbeDomain.Su, uid = "0", handler = sysfs13Pro().handler()),
            FakeHwProbeShell(
                HwProbeDomain.Shizuku,
                uid = "2000",
                preflightResult = "未授权 Shizuku",
                handler = { HwProbeResults.denied("/proc/mv") },
            ),
            FakeHwProbeShell(HwProbeDomain.Wireless, uid = "2000", handler = { command ->
                when {
                    command in procMvReads -> HwProbeResults.ok(PROC_MV_13PRO)
                    command == "ls -l " + HwProbePlan.PROC_MV ->
                        HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n")

                    else -> HwProbeResults.missingFor(command)
                }
            }),
        )
    }

    /** 15 Ultra：su 域直接读到 /proc/mv（0x01ad / SK hynix）。 */
    fun fifteenUltra(): FakeHwProbeShell = FakeHwProbeShell(
        HwProbeDomain.Su,
        uid = "0",
        handler = HwProbeScenario()
            .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
            .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok(PROC_MV_15ULTRA))
            .onId(HwProbePlan.MEMINFO_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.MEMINFO)))
            .onId(HwProbePlan.MEMINFO_ID, HwProbeResults.ok("MemTotal:       16094512 kB\n"))
            .onId(
                HwProbePlan.SDA_DEVICE_LS_ID,
                HwProbeResults.ok(
                    "total 0\n-r--r--r-- 1 root root 4096 2026-12-04 21:22 vendor\n" +
                        "-r--r--r-- 1 root root 4096 2026-12-04 21:22 model\n" +
                        "-r--r--r-- 1 root root 4096 2026-12-04 21:22 rev\n",
                ),
            )
            .onId(HwProbePlan.SDA_VENDOR_ID, HwProbeResults.ok("SKhynix\n"))
            .onId(HwProbePlan.SDA_MODEL_ID, HwProbeResults.ok("HN8T271EJKX152\n"))
            .onId(HwProbePlan.SDA_REV_ID, HwProbeResults.ok("X004\n"))
            .onId(HwProbePlan.SDA_SIZE_LS_ID, HwProbeResults.ok(lsLine(HwProbePlan.SDA_SIZE)))
            .onId(HwProbePlan.SDA_SIZE_ID, HwProbeResults.ok(SDA_SIZE_SECTORS))
            .handler(),
    )

    /** Redmi K50：su 域直接读到 /proc/mv（DRAM 0x01 / UFS 0x01ce，都是三星）。 */
    fun k50Samsung(): FakeHwProbeShell = FakeHwProbeShell(
        HwProbeDomain.Su,
        uid = "0",
        handler = HwProbeScenario()
            .onId(HwProbePlan.PROC_MV_LS_ID, HwProbeResults.ok("-r-xr-xr-x 1 root root 0 2026-12-04 21:22 /proc/mv\n"))
            .onId(HwProbePlan.PROC_MV_CAT_ID, HwProbeResults.ok(PROC_MV_K50))
            .handler(),
    )

    /** 全部取不到：每个节点都不存在。 */
    fun allMissing(): FakeHwProbeShell =
        FakeHwProbeShell(HwProbeDomain.Su, uid = "0", handler = { HwProbeResults.missingFor(it) })

    /** 没有可用执行域：su 起不来、Shizuku 未安装、无线调试未连接。 */
    fun noDomain(): List<FakeHwProbeShell> = listOf(
        FakeHwProbeShell(
            HwProbeDomain.Su,
            rootCheck = HwShellResult(launchError = "su: not found"),
            handler = { HwProbeResults.missingFor(it) },
        ),
        FakeHwProbeShell(HwProbeDomain.Shizuku, preflightResult = "未安装 Shizuku", handler = { HwProbeResults.ok("") }),
        FakeHwProbeShell(HwProbeDomain.Wireless, preflightResult = "无线调试未连接", handler = { HwProbeResults.ok("") }),
    )
}
