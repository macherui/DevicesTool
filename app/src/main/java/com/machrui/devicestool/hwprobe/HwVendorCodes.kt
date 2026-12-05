package com.machrui.devicestool.hwprobe

/** 厂商代码属于哪一类器件（各套编号空间互不相通：同一个数值在 DRAM / UFS / eMMC 里没有可比性）。 */
enum class HwVendorKind(val label: String) {
    Dram("DRAM"),
    Ufs("UFS"),
    Emmc("eMMC"),
}

/** 厂商（映射表与型号前缀表共用同一个标识：冲突判定比标识，不比字符串）。 */
enum class HwVendorId(val nameZh: String, val nameEn: String) {
    Samsung("三星", "Samsung"),
    SkHynix("海力士", "SK hynix"),
    Kioxia("东芝", "Kioxia"),
    Micron("镁光", "Micron"),
    SanDiskWd("闪迪/西部数据", "SanDisk/WD"),
    Ymtc("长江存储", "YMTC"),
    Foresee("江波龙", "Foresee"),
    Powerchip("力晶半导体", "Powerchip"),
    ;

    val displayName: String get() = nameZh + " " + nameEn
}

/** 条目出处：真机实测 / 公开资料（未在本机验证）。 */
enum class HwVendorProvenance(val label: String) {
    Measured("实测"),
    Public("公开资料（未在本机验证）"),
}

/** 厂商名的依据：代码映射表 / 按型号前缀推断 / 未知。 */
enum class HwVendorBasis(val label: String) {
    CodeTable("厂商代码映射表"),
    ModelPrefix("按型号前缀推断"),
    Unknown("未知"),
}

/** 映射表里的一条：器件 + 代码 → 厂商 + 出处 + 来源说明（+ 可核实的来源 URL）。 */
data class HwVendorEntry(
    val kind: HwVendorKind,
    val code: Int,
    val vendor: HwVendorId,
    val provenance: HwVendorProvenance,
    /** 来源说明：实测写机型与佐证；公开资料写是哪个文件的哪个常量。 */
    val source: String,
    /** 可核实来源的 URL（公开资料条目必填；实测条目有公开佐证时也填）。 */
    val sourceUrl: String? = null,
) {
    val nameZh: String get() = vendor.nameZh

    val nameEn: String get() = vendor.nameEn

    val displayName: String get() = vendor.displayName

    /** 出处 + 来源说明 + 来源 URL：诊断展示用。 */
    fun sourceText(): String = provenance.label + "：" + source + (sourceUrl?.let { "（" + it + "）" } ?: "")
}

/** 代码 + 型号 → 厂商名的解析结果。 */
data class HwVendorResolution(
    /** 最终展示名；null = 认不出（调用方必须显示「未知厂商 (原值)」）。 */
    val name: String?,
    val basis: HwVendorBasis,
    /** 诊断里的说明：命中的出处 /「代码 0xXX 未知，按型号前缀推断为 X」/「映射表里没有这个代码」。 */
    val note: String,
    val entry: HwVendorEntry? = null,
    val prefix: HwVendorPrefix? = null,
)

/**
 * 厂商代码映射表（数据驱动：新增厂商只往 [ALL] 里加一行）。
 *
 * **只放有出处的条目**：实测条目写明机型；公开资料条目写明是哪个文件的哪个常量并附 URL
 * （标注「公开资料（未在本机验证）」）。查不到的代码显示「未知厂商 (0xXX)」并保留原值，
 * 型号能对上 [HwVendorPrefixes] 时另给一个**明确标注为推断**的名字。
 *
 * | 器件 | 代码 | 厂商 | 出处 |
 * |---|---|---|---|
 * | DRAM | 0x01 | 三星 Samsung | Redmi K50 实测 |
 * | DRAM | 0x06 | 力晶半导体 Powerchip | 13 Pro 与 15 Ultra 实测 |
 * | UFS | 0x0198 | 东芝 Kioxia | 13 Pro 实测（型号前缀 THG 佐证） |
 * | UFS | 0x01ad | 海力士 SK hynix | 15 Ultra 实测 |
 * | UFS | 0x01ce | 三星 Samsung | Redmi K50 实测 |
 * | UFS | 0x012c | 镁光 Micron | 公开资料：Linux 内核 UFS_VENDOR_MICRON |
 * | UFS | 0x0145 | 闪迪/西部数据 SanDisk/WD | 公开资料：Linux 内核 UFS_VENDOR_WDC |
 * | eMMC | 0x03 / 0x11 / 0x13 / 0x15 / 0x45 / 0x88 / 0x9b / 0xd6 / 0xfe | 东芝 / 镁光 / 三星 / 闪迪 / 江波龙 / 长江存储 | 公开资料：EDK2 mMmcManufacturers[] |
 *
 * DRAM 只有代码、没有型号，所以**只能靠这张表**；拿不到可靠的 DRAM 厂商 ID 公开表，就只保留实测条目。
 */
object HwVendorCodes {

    /** Linux 内核：UFS 厂商 ID 常量（UFS 设备描述符 Manufacturer ID，大端 16 位）。 */
    const val LINUX_UFS_QUIRKS_URL: String =
        "https://github.com/torvalds/linux/blob/master/include/ufs/ufs_quirks.h"

    /** Linux 内核：ufshcd 读 Manufacturer ID 并按厂商挂 quirk 的地方。 */
    const val LINUX_UFSHCD_URL: String =
        "https://github.com/torvalds/linux/blob/master/drivers/ufs/core/ufshcd.c"

    /** EDK2：JEP106 厂商识别码表（bank1 的 0xCE / 0xAD / 0x98 / 0x2C / 0x45 与 UFS 厂商 ID 的低字节一致）。 */
    const val EDK2_JEP106_URL: String =
        "https://github.com/tianocore/edk2/blob/master/MdePkg/Library/JedecJep106Lib/JedecJep106Lib.c"

    /** EDK2：eMMC / SD 厂商 ID（MID）整理表。 */
    const val EDK2_MMC_MID_URL: String =
        "https://github.com/tianocore/edk2/blob/master/MdeModulePkg/Library/UefiBootManagerLib/BmBootDescription.c"

    private val ALL: List<HwVendorEntry> = listOf(
        // —— DRAM：/proc/mv 的 D: 行只给 1 字节代码、没有型号 → 只有实测条目 ——
        HwVendorEntry(
            HwVendorKind.Dram,
            0x01,
            HwVendorId.Samsung,
            HwVendorProvenance.Measured,
            "Redmi K50（rubens / 22041211AC，kernel 5.10.237-Fuutao）实测：D: 行 0x01（8 GB）",
        ),
        HwVendorEntry(
            HwVendorKind.Dram,
            0x06,
            HwVendorId.Powerchip,
            HwVendorProvenance.Measured,
            "13 Pro 与 15 Ultra 实测",
        ),
        // —— UFS：实测三条（都有 Linux 内核常量佐证）+ 公开资料两条 ——
        HwVendorEntry(
            HwVendorKind.Ufs,
            0x0198,
            HwVendorId.Kioxia,
            HwVendorProvenance.Measured,
            "13 Pro 实测（型号前缀 THG 佐证）；公开佐证：Linux 内核 UFS_VENDOR_TOSHIBA 0x198",
            LINUX_UFS_QUIRKS_URL,
        ),
        HwVendorEntry(
            HwVendorKind.Ufs,
            0x01AD,
            HwVendorId.SkHynix,
            HwVendorProvenance.Measured,
            "15 Ultra 实测；公开佐证：Linux 内核 UFS_VENDOR_SKHYNIX 0x1AD",
            LINUX_UFS_QUIRKS_URL,
        ),
        HwVendorEntry(
            HwVendorKind.Ufs,
            0x01CE,
            HwVendorId.Samsung,
            HwVendorProvenance.Measured,
            "Redmi K50（rubens / 22041211AC，kernel 5.10.237-Fuutao）实测：U: 行 0x01ce" +
                "（256 GB，型号 KLUEG8UHGC-B0E1，固件 0700）；公开佐证：Linux 内核 UFS_VENDOR_SAMSUNG 0x1CE",
            LINUX_UFS_QUIRKS_URL,
        ),
        HwVendorEntry(
            HwVendorKind.Ufs,
            0x012C,
            HwVendorId.Micron,
            HwVendorProvenance.Public,
            "Linux 内核 include/ufs/ufs_quirks.h：#define UFS_VENDOR_MICRON 0x12C",
            LINUX_UFS_QUIRKS_URL,
        ),
        HwVendorEntry(
            HwVendorKind.Ufs,
            0x0145,
            HwVendorId.SanDiskWd,
            HwVendorProvenance.Public,
            "Linux 内核 include/ufs/ufs_quirks.h：#define UFS_VENDOR_WDC 0x145" +
                "；JEP106 bank1 0x45 = Western Digital Technologies Inc",
            LINUX_UFS_QUIRKS_URL,
        ),
        // —— eMMC MID：公开整理表；本应用当前只记录 mmc 原文、不参与识别，仅供对照 ——
        HwVendorEntry(HwVendorKind.Emmc, 0x03, HwVendorId.Kioxia, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x03 = Toshiba", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x11, HwVendorId.Kioxia, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x11 = Toshiba", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x13, HwVendorId.Micron, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x13 = Micron", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x15, HwVendorId.Samsung, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x15 = Samsung", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x45, HwVendorId.SanDiskWd, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x45 = SanDisk", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x88, HwVendorId.Foresee, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x88 = Foresee", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0x9B, HwVendorId.Ymtc, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0x9b = YMTC", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0xD6, HwVendorId.Foresee, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0xd6 = Foresee", EDK2_MMC_MID_URL),
        HwVendorEntry(HwVendorKind.Emmc, 0xFE, HwVendorId.Micron, HwVendorProvenance.Public, "EDK2 mMmcManufacturers[]：0xfe = Micron", EDK2_MMC_MID_URL),
    )

    /** 器件类型 → 代码 → 条目。 */
    val table: Map<HwVendorKind, Map<Int, HwVendorEntry>> =
        HwVendorKind.values().associateWith { kind ->
            ALL.filter { it.kind == kind }.associateBy { it.code }
        }

    /** 全部条目（稳定顺序：按上表的登记顺序）。 */
    val entries: List<HwVendorEntry> = ALL

    init {
        // 数据驱动最容易出的错：同一类器件里把同一个代码登记两次
        for (kind in HwVendorKind.values()) {
            val codes = ALL.filter { it.kind == kind }.map { it.code }
            check(codes.size == codes.distinct().size) { kind.label + " 映射表里有重复代码：" + codes }
        }
        // 公开资料条目必须带可核实来源
        check(ALL.filter { it.provenance == HwVendorProvenance.Public }.all { !it.sourceUrl.isNullOrBlank() }) {
            "公开资料条目必须记录来源 URL"
        }
        // 型号前缀表与映射表共用厂商标识：两边的厂商名必须对得上
        check(HwVendorPrefixes.entries.all { it.vendor in HwVendorId.values() }) { "型号前缀表里有未知厂商" }
    }

    /** 查映射表；查不到返回 null（调用方必须显示「未知厂商」而不是猜一个名字）。 */
    fun lookup(kind: HwVendorKind, code: Int): HwVendorEntry? = table[kind]?.get(code)

    /** 展示名：命中给名字；查不到一律「未知厂商 (原值)」。只看代码，不看型号。 */
    fun displayName(kind: HwVendorKind, rawCode: String, code: Int?): String {
        val entry = code?.let { lookup(kind, it) }
        return entry?.displayName ?: "未知厂商 (" + rawCode + ")"
    }

    /** 代码的规范化十六进制写法：补到偶数位（0x06 / 0x0198 / 0x01ad）。 */
    fun hex(code: Int): String {
        val digits = code.toString(16)
        return "0x" + if (digits.length % 2 == 1) "0" + digits else digits
    }

    /** 整张表的文本（诊断里展示用）：每一条都带出处、来源说明与来源 URL。 */
    fun tableText(): String = entries.joinToString("；") {
        it.kind.label + " " + hex(it.code) + " → " + it.displayName + "（" + it.sourceText() + "）"
    }

    /**
     * 页面用的紧凑表：只到「代码 → 厂商（出处）」，来源说明与 URL 留给诊断文本
     * （页面那一行要是也铺开，整张卡片会把下面的「刷新」挤出首屏）。
     */
    fun compactTableText(): String = entries.joinToString("；") {
        it.kind.label + " " + hex(it.code) + " → " + it.displayName + "（" + it.provenance.label + "）"
    }

    /**
     * 代码 + 型号 → 厂商名。
     *
     * 1. 代码在映射表里 → 用映射表（**与型号前缀冲突时以代码表为准**，并在说明里写明前缀指向谁）；
     * 2. 代码能解析但不在表里、型号前缀能对上 → 按型号前缀推断（说明里写「代码 0xXX 未知，按型号前缀推断为 X」）；
     * 3. 其余 → null（调用方显示「未知厂商 (原值)」并保留原值）。
     *
     * 代码解析不出来（不是 0x 十六进制）时**不做推断**：那是解析失败，不是「代码未知」。
     */
    fun resolve(kind: HwVendorKind, code: Int?, rawCode: String?, model: String?): HwVendorResolution {
        val entry = code?.let { lookup(kind, it) }
        val prefix = HwVendorPrefixes.infer(model)
        if (entry != null) {
            val conflict = if (prefix != null && prefix.vendor != entry.vendor) {
                "；型号前缀 " + prefix.prefix + " 指向 " + prefix.displayName + "，以代码表为准"
            } else {
                ""
            }
            return HwVendorResolution(entry.displayName, HwVendorBasis.CodeTable, entry.source + conflict, entry, prefix)
        }
        if (code != null && prefix != null) {
            return HwVendorResolution(
                name = prefix.displayName,
                basis = HwVendorBasis.ModelPrefix,
                note = "代码 " + hex(code) + " 未知，按型号前缀推断为 " + prefix.displayName +
                    "（型号 " + model?.trim() + "，前缀 " + prefix.prefix + "）",
                entry = null,
                prefix = prefix,
            )
        }
        return HwVendorResolution(null, HwVendorBasis.Unknown, "映射表里没有这个代码")
    }
}
