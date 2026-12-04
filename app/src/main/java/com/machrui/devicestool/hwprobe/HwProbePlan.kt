package com.machrui.devicestool.hwprobe

/**
 * 探测计划：按固定顺序列出要试的每一条命令（**全部只读**）。
 *
 * ## 顺序与降级
 *
 * RAM：
 *  1. `/proc/mv`：先 `ls -l` 判存在，再依次用 `cat`、`sh -c 'cat'`、`dd`、`od -c` 四种读法
 *     读（每种读法都记下各自的错误原文；先读到内容的那一条作为数据来源）；
 *  2. `/proc/meminfo`：只取 MemTotal 作容量兜底（厂商代码拿不到就是拿不到）；
 *  3. `dmesg`：含 dram / ddr 的行只作原始证据，不参与厂商判定。
 *
 * ROM：
 *  1. `/sys/block/sda/device/`：先 `ls -l` 把目录里所有可用属性名记进诊断，再逐个读
 *     vendor / model / rev / fwrev / serial（敏感）/ inquiry；
 *  2. `/sys/class/mmc_host/` 下的 `mmcN/mmcN:NNNN`（通配）：name / manfid / fwrev / serial（敏感）/ date
 *     —— **只记录、不并入 ROM 字段**（分不清是板载 eMMC 还是外插 TF 卡）；
 *  3. `/proc/emmc`；
 *  4. `/sys/block/sda/size`（扇区数 × 512）与 `blockdev --getsize64 /dev/block/sda`。
 *
 * ## 安全
 *
 * 每一条都是读命令。**绝不向 `/proc/mv` 写入任何东西**（未知驱动，写入可能有害）；
 * [HwProbePlanTest] 会逐条核对计划里没有重定向 / tee / `dd of=`。
 */
object HwProbePlan {

    /** 每条命令的超时。 */
    const val TIMEOUT_MS: Long = 5_000L
    const val TIMEOUT_SECONDS: Int = 5

    const val ROOT_CHECK_ID = "root.id"
    const val ROOT_CHECK_COMMAND = "id -u"

    const val PROC_MV = "/proc/mv"
    const val MEMINFO = "/proc/meminfo"
    const val SDA_DEVICE_DIR = "/sys/block/sda/device/"
    const val MMC_HOST_DIR = "/sys/class/mmc_host"
    const val MMC_GLOB = "/sys/class/mmc_host/mmc*/mmc*:*"
    const val PROC_EMMC = "/proc/emmc"
    const val SDA_SIZE = "/sys/block/sda/size"
    const val SDA_BLOCK = "/dev/block/sda"
    const val SYS_BLOCK_DIR = "/sys/block"

    const val PROC_MV_LS_ID = "ram.proc_mv.ls"
    const val PROC_MV_CAT_ID = "ram.proc_mv.cat"
    const val PROC_MV_SHCAT_ID = "ram.proc_mv.shcat"
    const val PROC_MV_DD_ID = "ram.proc_mv.dd"
    const val PROC_MV_OD_ID = "ram.proc_mv.od"
    const val MEMINFO_LS_ID = "ram.meminfo.ls"
    const val MEMINFO_ID = "ram.meminfo"
    const val DMESG_ID = "ram.dmesg"

    const val SDA_DEVICE_LS_ID = "rom.sda_device.ls"
    const val SDA_VENDOR_ID = "rom.sda_device.vendor"
    const val SDA_MODEL_ID = "rom.sda_device.model"
    const val SDA_REV_ID = "rom.sda_device.rev"
    const val SDA_FWREV_ID = "rom.sda_device.fwrev"
    const val SDA_SERIAL_ID = "rom.sda_device.serial"
    const val SDA_INQUIRY_ID = "rom.sda_device.inquiry"

    const val MMC_HOST_LS_ID = "rom.mmc_host.ls"
    const val MMC_LS_ID = "rom.mmc.ls"
    const val MMC_NAME_ID = "rom.mmc.name"
    const val MMC_MANFID_ID = "rom.mmc.manfid"
    const val MMC_FWREV_ID = "rom.mmc.fwrev"
    const val MMC_SERIAL_ID = "rom.mmc.serial"
    const val MMC_DATE_ID = "rom.mmc.date"

    const val PROC_EMMC_LS_ID = "rom.proc_emmc.ls"
    const val PROC_EMMC_ID = "rom.proc_emmc"

    const val SDA_SIZE_LS_ID = "rom.sda_size.ls"
    const val SDA_SIZE_ID = "rom.sda_size"
    const val BLOCKDEV_LS_ID = "rom.blockdev.ls"
    const val BLOCKDEV_ID = "rom.blockdev"
    const val SYS_BLOCK_LS_ID = "rom.sys_block.ls"

    /** `/proc/mv` 的四种读法，按优先级排列（先读到内容的那一条作为数据来源）。 */
    val PROC_MV_READ_IDS: List<String> = listOf(
        PROC_MV_CAT_ID,
        PROC_MV_SHCAT_ID,
        PROC_MV_DD_ID,
        PROC_MV_OD_ID,
    )

    /** mmc 相关的全部探测：先确认 [/MMC_HOST_DIR] 在不在，不在（或为空）就一条都不跑。 */
    val MMC_IDS: List<String> = listOf(
        MMC_LS_ID,
        MMC_NAME_ID,
        MMC_MANFID_ID,
        MMC_FWREV_ID,
        MMC_SERIAL_ID,
        MMC_DATE_ID,
    )

    val specs: List<HwProbeSpec> = listOf(
        HwProbeSpec(ROOT_CHECK_ID, HwProbeKind.Root, HwProbeRole.RootCheck, "su", HwReadMethod.Id, ROOT_CHECK_COMMAND),

        // —— RAM ——
        HwProbeSpec(PROC_MV_LS_ID, HwProbeKind.Ram, HwProbeRole.List, PROC_MV, HwReadMethod.List, "ls -l " + PROC_MV),
        HwProbeSpec(PROC_MV_CAT_ID, HwProbeKind.Ram, HwProbeRole.Read, PROC_MV, HwReadMethod.Cat, "cat " + PROC_MV, existsFrom = PROC_MV_LS_ID),
        HwProbeSpec(PROC_MV_SHCAT_ID, HwProbeKind.Ram, HwProbeRole.Read, PROC_MV, HwReadMethod.ShCat, "sh -c 'cat " + PROC_MV + "'", existsFrom = PROC_MV_LS_ID),
        HwProbeSpec(PROC_MV_DD_ID, HwProbeKind.Ram, HwProbeRole.Read, PROC_MV, HwReadMethod.Dd, "dd if=" + PROC_MV + " bs=4096 count=1", existsFrom = PROC_MV_LS_ID),
        HwProbeSpec(PROC_MV_OD_ID, HwProbeKind.Ram, HwProbeRole.Read, PROC_MV, HwReadMethod.Od, "od -c " + PROC_MV, existsFrom = PROC_MV_LS_ID),
        HwProbeSpec(MEMINFO_LS_ID, HwProbeKind.Ram, HwProbeRole.List, MEMINFO, HwReadMethod.List, "ls -l " + MEMINFO),
        HwProbeSpec(MEMINFO_ID, HwProbeKind.Ram, HwProbeRole.Read, MEMINFO, HwReadMethod.Cat, "cat " + MEMINFO, existsFrom = MEMINFO_LS_ID),
        HwProbeSpec(DMESG_ID, HwProbeKind.Ram, HwProbeRole.Read, "dmesg", HwReadMethod.Dmesg, "dmesg"),

        // —— ROM：/sys/block/sda/device/ ——
        HwProbeSpec(SDA_DEVICE_LS_ID, HwProbeKind.Rom, HwProbeRole.List, SDA_DEVICE_DIR, HwReadMethod.List, "ls -l " + SDA_DEVICE_DIR, directory = true),
        HwProbeSpec(SDA_VENDOR_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "vendor", HwReadMethod.Cat, "cat " + SDA_DEVICE_DIR + "vendor", existsFrom = SDA_DEVICE_LS_ID),
        HwProbeSpec(SDA_MODEL_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "model", HwReadMethod.Cat, "cat " + SDA_DEVICE_DIR + "model", existsFrom = SDA_DEVICE_LS_ID),
        HwProbeSpec(SDA_REV_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "rev", HwReadMethod.Cat, "cat " + SDA_DEVICE_DIR + "rev", existsFrom = SDA_DEVICE_LS_ID),
        HwProbeSpec(SDA_FWREV_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "fwrev", HwReadMethod.Cat, "cat " + SDA_DEVICE_DIR + "fwrev", existsFrom = SDA_DEVICE_LS_ID),
        HwProbeSpec(SDA_SERIAL_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "serial", HwReadMethod.Cat, "cat " + SDA_DEVICE_DIR + "serial", existsFrom = SDA_DEVICE_LS_ID, sensitive = true),
        HwProbeSpec(SDA_INQUIRY_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_DEVICE_DIR + "inquiry", HwReadMethod.OdBytes, "od -An -v -tu1 " + SDA_DEVICE_DIR + "inquiry", existsFrom = SDA_DEVICE_LS_ID),

        // —— ROM：/sys/class/mmc_host/mmc*/mmc*:*（只记录）——
        // 先看 /sys/class/mmc_host 在不在：不在（UFS 机型）就只留这一条，不去逐个属性试通配
        HwProbeSpec(MMC_HOST_LS_ID, HwProbeKind.Rom, HwProbeRole.List, MMC_HOST_DIR, HwReadMethod.List, "ls -l " + MMC_HOST_DIR, directory = true),
        HwProbeSpec(MMC_LS_ID, HwProbeKind.Rom, HwProbeRole.List, MMC_GLOB, HwReadMethod.List, "ls -l " + MMC_GLOB, directory = true),
        HwProbeSpec(MMC_NAME_ID, HwProbeKind.Rom, HwProbeRole.Read, MMC_GLOB + "/name", HwReadMethod.Cat, "cat " + MMC_GLOB + "/name", existsFrom = MMC_LS_ID),
        HwProbeSpec(MMC_MANFID_ID, HwProbeKind.Rom, HwProbeRole.Read, MMC_GLOB + "/manfid", HwReadMethod.Cat, "cat " + MMC_GLOB + "/manfid", existsFrom = MMC_LS_ID),
        HwProbeSpec(MMC_FWREV_ID, HwProbeKind.Rom, HwProbeRole.Read, MMC_GLOB + "/fwrev", HwReadMethod.Cat, "cat " + MMC_GLOB + "/fwrev", existsFrom = MMC_LS_ID),
        HwProbeSpec(MMC_SERIAL_ID, HwProbeKind.Rom, HwProbeRole.Read, MMC_GLOB + "/serial", HwReadMethod.Cat, "cat " + MMC_GLOB + "/serial", existsFrom = MMC_LS_ID, sensitive = true),
        HwProbeSpec(MMC_DATE_ID, HwProbeKind.Rom, HwProbeRole.Read, MMC_GLOB + "/date", HwReadMethod.Cat, "cat " + MMC_GLOB + "/date", existsFrom = MMC_LS_ID),

        // —— ROM：/proc/emmc ——
        HwProbeSpec(PROC_EMMC_LS_ID, HwProbeKind.Rom, HwProbeRole.List, PROC_EMMC, HwReadMethod.List, "ls -l " + PROC_EMMC),
        HwProbeSpec(PROC_EMMC_ID, HwProbeKind.Rom, HwProbeRole.Read, PROC_EMMC, HwReadMethod.Cat, "cat " + PROC_EMMC, existsFrom = PROC_EMMC_LS_ID),

        // —— ROM：容量 ——
        HwProbeSpec(SDA_SIZE_LS_ID, HwProbeKind.Rom, HwProbeRole.List, SDA_SIZE, HwReadMethod.List, "ls -l " + SDA_SIZE),
        HwProbeSpec(SDA_SIZE_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_SIZE, HwReadMethod.Cat, "cat " + SDA_SIZE, existsFrom = SDA_SIZE_LS_ID),
        HwProbeSpec(BLOCKDEV_LS_ID, HwProbeKind.Rom, HwProbeRole.List, SDA_BLOCK, HwReadMethod.List, "ls -l " + SDA_BLOCK),
        HwProbeSpec(BLOCKDEV_ID, HwProbeKind.Rom, HwProbeRole.Read, SDA_BLOCK, HwReadMethod.Blockdev, "blockdev --getsize64 " + SDA_BLOCK, existsFrom = BLOCKDEV_LS_ID),

        // —— 诊断用：机器上有哪些块设备（便于下次补齐别的机型）——
        HwProbeSpec(SYS_BLOCK_LS_ID, HwProbeKind.Rom, HwProbeRole.List, SYS_BLOCK_DIR, HwReadMethod.List, "ls " + SYS_BLOCK_DIR, directory = true),
    )

    val byId: Map<String, HwProbeSpec> = specs.associateBy { it.id }

    /** 执行域自检之外的全部探测（按探测顺序）。 */
    val probeSpecs: List<HwProbeSpec> = specs.filter { it.role != HwProbeRole.RootCheck }

    init {
        require(byId.size == specs.size) { "探测计划里有重复的 id" }
    }
}
