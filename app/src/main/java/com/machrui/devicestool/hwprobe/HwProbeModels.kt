package com.machrui.devicestool.hwprobe

/**
 * 「RAM/ROM 厂商」识别页的数据模型。
 *
 * 全部是纯数据 / 纯函数，不碰 Android API，所以「探测 → 聚合 → 诊断」整条链路都能在普通 JVM
 * 单测里跑（执行域用假的 [HwProbeShell] 顶替）。
 *
 * ## 绝不编造
 *
 * 每个字段要么有值并且记着它来自哪个节点（[HwField.source]），要么没有值并且写明原因
 * （[HwField.reason] + 原文 [HwField.detail]）。厂商代码只在 [HwVendorCodes] 里有出处的
 * 条目才映射成名字；表外的代码按 [HwVendorPrefixes] 推断时会标注「按型号前缀推断」，
 * 两者都认不出才显示「未知厂商 (0xXX)」并保留原值。
 */

/** 探测分类：执行域自检 / RAM / ROM。 */
enum class HwProbeKind(val label: String) {
    Root("域"),
    Ram("RAM"),
    Rom("ROM"),
}

/** 读法：一条探测到底是怎么读那个节点的（诊断里逐条展示）。 */
enum class HwReadMethod(val label: String) {
    Id("id -u"),
    List("ls -l"),
    Cat("cat"),
    ShCat("sh -c cat"),
    Dd("dd bs=4096 count=1"),
    Od("od -c"),
    OdBytes("od -An -v -tu1"),
    Dmesg("dmesg"),
    Blockdev("blockdev --getsize64"),
}

/** 一条探测的用途。 */
enum class HwProbeRole {
    /** 执行域自检（`id -u`）。 */
    RootCheck,

    /** `ls -l`：只为判定节点是否存在 / 把目录里的属性名记进诊断。 */
    List,

    /** 真正读内容。 */
    Read,
}

/**
 * 执行域。
 *
 * 同一台机器上 `/proc/mv` 这类节点能不能读出来**取决于执行域**（实测：adb 的 su 能 cat，
 * 应用内 `su -c` 却返回 ENOENT），所以每条命令按 [Su] → [Shizuku] → [Wireless] 的顺序逐域尝试，
 * 每个域的失败原文都进探测明细。
 */
enum class HwProbeDomain(val label: String) {
    /** 应用内 `su -c <命令>`（uid 0）。 */
    Su("app-su（应用内 su -c）"),

    /** Shizuku（shell 域 uid 2000）。 */
    Shizuku("shizuku（shell 域）"),

    /** 无线调试（adb shell，shell 域 uid 2000）。 */
    Wireless("wireless-adb（shell 域）"),

    /** 一个可用的执行域都没有时，探测明细里占位用。 */
    None("无"),
}

/** 一条探测：读哪个节点、用什么读法、交给 shell 的那一行命令是什么（只读）。 */
data class HwProbeSpec(
    val id: String,
    val kind: HwProbeKind,
    val role: HwProbeRole,
    val path: String,
    val method: HwReadMethod,
    val command: String,
    /** 由哪条探测判定「节点是否存在」（自身或父目录的 ls）；null = 没法判定。 */
    val existsFrom: String? = null,
    /** 目录型 ls：输出要整份解析成属性名列表。 */
    val directory: Boolean = false,
    /** 敏感字段（序列号）：读到了也只记「读到了」，值不进原始内容 / 诊断。 */
    val sensitive: Boolean = false,
)

/** 一次 shell 执行的原始结果（shell 层返回什么就记什么，不做任何加工）。 */
data class HwShellResult(
    val exitCode: Int? = null,
    val stdout: String = "",
    val stderr: String = "",
    val timedOut: Boolean = false,
    val launchError: String? = null,
    val truncated: Boolean = false,
)

/** 一条探测在某执行域里的结论。 */
enum class HwProbeStatus(val label: String) {
    /** 读到了非空内容。 */
    Ok("读到了内容"),

    /** 存在、退出码 0，但内容为空。 */
    Empty("存在但内容为空"),

    /** 节点不存在。 */
    Missing("节点不存在"),

    /** 节点存在，但 read 返回 ENOENT（`/proc/mv` 在应用内 su 域就是这个表现）。 */
    ReadEnoent("存在但 read 返回 ENOENT"),

    /** 存在，但读取失败（权限 / 其它错误）。 */
    ReadFailed("读取失败"),

    /** 超时。 */
    Timeout("超时"),

    /** 命令起不来（su 不存在 / 通道不可用）。 */
    LaunchFailed("命令无法执行"),

    /** 没有 root，也没有可用的 shell 通道。 */
    NoRoot("无 root"),
}

/** 字段取不到时的原因（[HwProbeStatus] 的超集：多出「来源不提供」与「解析失败」）。 */
enum class HwMissingReason(val label: String) {
    NoRoot("无 root"),
    NodeMissing("节点不存在"),
    ReadEnoent("存在但 read 返回 ENOENT"),
    ReadFailed("读取失败"),
    Empty("节点内容为空"),
    Timeout("超时"),
    LaunchFailed("命令无法执行"),
    NotProvided("该来源不提供此字段"),
    ParseFailed("内容无法解析"),
}

/** 探测结论 → 字段缺失原因。 */
fun HwProbeStatus.toMissingReason(): HwMissingReason = when (this) {
    HwProbeStatus.Ok, HwProbeStatus.Empty -> HwMissingReason.Empty
    HwProbeStatus.Missing -> HwMissingReason.NodeMissing
    HwProbeStatus.ReadEnoent -> HwMissingReason.ReadEnoent
    HwProbeStatus.ReadFailed -> HwMissingReason.ReadFailed
    HwProbeStatus.Timeout -> HwMissingReason.Timeout
    HwProbeStatus.LaunchFailed -> HwMissingReason.LaunchFailed
    HwProbeStatus.NoRoot -> HwMissingReason.NoRoot
}

/** 一条探测在某个执行域里的一次尝试。 */
data class HwProbeAttempt(
    val spec: HwProbeSpec,
    val domain: HwProbeDomain,
    val result: HwShellResult,
    /** 节点是否存在；null = 没法判定（没跑 ls / 无执行域 / ls 本身起不来）。 */
    val exists: Boolean?,
    val status: HwProbeStatus,
    /** 备注（如「dmesg 已按关键字过滤」「该机型无 mmc_host」）；诊断与页面都会展示。 */
    val note: String = "",
) {
    val id: String get() = spec.id
    val kind: HwProbeKind get() = spec.kind
    val path: String get() = spec.path
    val method: HwReadMethod get() = spec.method
    val command: String get() = spec.command
    val stdout: String get() = result.stdout
    val stderr: String get() = result.stderr
    val exitCode: Int? get() = result.exitCode
    val timedOut: Boolean get() = result.timedOut

    /** 是否读到了内容。 */
    val readable: Boolean get() = status == HwProbeStatus.Ok

    /** 探测明细里展示的路径：执行域自检那一行展示域的名字。 */
    val displayPath: String get() = if (kind == HwProbeKind.Root) domain.label else path

    /** 错误原文（诊断里逐字带上）；读到了内容 / 内容为空时是空串。 */
    val errorText: String
        get() = when (status) {
            HwProbeStatus.Ok, HwProbeStatus.Empty -> ""
            HwProbeStatus.NoRoot -> "无 root（没有可用的执行域）"
            HwProbeStatus.Timeout -> "超时（" + HwProbePlan.TIMEOUT_SECONDS + " 秒）"
            HwProbeStatus.LaunchFailed -> result.launchError.orEmpty().ifBlank { "命令无法执行" }
            HwProbeStatus.Missing, HwProbeStatus.ReadEnoent, HwProbeStatus.ReadFailed ->
                result.stderr.trim().ifBlank { "退出码 " + (result.exitCode?.toString() ?: "-") + "，无错误输出" }
        }
}

/** 一条探测跨所有可用执行域的汇总。 */
data class HwProbeOutcome(
    val spec: HwProbeSpec,
    /** 按执行域顺序的尝试（第一个域失败且不是「节点不存在」时才会落到下一个域）。 */
    val attempts: List<HwProbeAttempt>,
    val status: HwProbeStatus,
    val exists: Boolean?,
) {
    val id: String get() = spec.id

    /** 读成功的那一次（没有则为 null）。 */
    val winner: HwProbeAttempt? get() = attempts.firstOrNull { it.status == HwProbeStatus.Ok }

    /** 第一个域的那次尝试（汇总失败原因时以它为准）。 */
    val primary: HwProbeAttempt? get() = attempts.firstOrNull()

    /** 各执行域的失败原文，按域顺序拼成一行。 */
    val failureText: String
        get() = attempts.filter { it.status != HwProbeStatus.Ok }
            .joinToString("；") { it.domain.label + "：" + it.errorText }
}

/** 一个字段：有值就记来源，没值就记原因与原文。 */
data class HwField<out T>(
    val value: T?,
    val source: String? = null,
    val reason: HwMissingReason? = null,
    val detail: String = "",
)

/** 容量的换算口径。 */
enum class HwCapacityKind(val label: String) {
    /** D:/U: 文本里直接给的 GB 数值（不做任何假设，UI 同时给出 10^9 与 2^30 两种换算）。 */
    Text("文本原值"),

    /** `/sys/block/sda/size` 扇区数 × 512。 */
    Sectors("扇区数×512"),

    /** `blockdev --getsize64`。 */
    Blockdev("blockdev"),

    /** `/proc/meminfo` 的 MemTotal（系统可见内存，不等于颗粒标称容量）。 */
    MemTotal("MemTotal"),
}

/** 容量：要么有精确字节数，要么只有文本里给的 GB 数值。 */
data class HwCapacityInfo(
    val bytes: Long?,
    val nominalGb: Double?,
    val source: String,
    val kind: HwCapacityKind,
)

/** 厂商代码：原文、数值、映射表命中的名字；查不到名字时 [name] 为 null，原值照留。 */
data class HwVendor(
    val rawCode: String?,
    val code: Int?,
    val name: String?,
    val source: String?,
    val reason: HwMissingReason?,
    val detail: String = "",
    /** 名字的依据：代码映射表 / 按型号前缀推断 / 未知（[name] 为 null）。 */
    val basis: HwVendorBasis = HwVendorBasis.Unknown,
) {
    /** 主页摘要用的名字：按型号前缀推断的名字带上标注，不让它看起来像实测结论。 */
    val summaryName: String?
        get() = name?.let { if (basis == HwVendorBasis.ModelPrefix) it + "（按型号前缀推断）" else it }
}

data class HwRamInfo(
    val vendor: HwVendor,
    val capacity: HwField<HwCapacityInfo>,
)

data class HwRomInfo(
    /** 厂商代码（D:/U: 文本）。 */
    val vendor: HwVendor,
    /** sysfs `vendor` 原值（不提供代码，只给名字）。 */
    val vendorText: HwField<String>,
    /** 主容量：U: 行给的标称 GB 优先，否则就是块设备的实际字节数。 */
    val capacity: HwField<HwCapacityInfo>,
    /** 块设备的实际字节数（`/sys/block/sda/size` 扇区×512 或 `blockdev --getsize64`）。 */
    val blockCapacity: HwField<HwCapacityInfo>,
    val model: HwField<String>,
    val firmware: HwField<String>,
    /** 序列号节点是否读到了内容（值不展示、不进诊断）。 */
    val serialPresent: Boolean,
)

/** 一段可复制的原始内容。 */
data class HwRawText(val label: String, val text: String)

/** 一次目录 ls 解析出来的属性名。 */
data class HwDirListing(val path: String, val names: List<String>)

/** 一个执行域的可用性。 */
data class HwDomainStatus(
    val domain: HwProbeDomain,
    val available: Boolean,
    /** `id -u` 的输出（可用时）。 */
    val uid: String,
    /** 可用时是 `uid=N`；不可用时是不可用的原文。 */
    val detail: String,
)

/** 主页摘要：两个厂商名都拿不到时整行不显示（返回 null）。 */
data class HwProbeSummary(val ramVendor: String?, val romVendor: String?)

/** 一次完整探测的报告。 */
data class HwProbeReport(
    val domains: List<HwDomainStatus>,
    val ram: HwRamInfo,
    val rom: HwRomInfo,
    val outcomes: List<HwProbeOutcome>,
    /** 每个执行域的自检（`id -u`）。 */
    val domainChecks: List<HwProbeAttempt>,
    val listings: List<HwDirListing>,
    val rawTexts: List<HwRawText>,
) {
    /** 是否至少有一个可用的执行域。 */
    val anyDomain: Boolean get() = domains.any { it.available }

    /** 探测明细：先执行域自检，再按探测顺序逐域列出每一次尝试。 */
    val attempts: List<HwProbeAttempt> get() = domainChecks + outcomes.flatMap { it.attempts }

    /** 实际取到数据、并且被 RAM / ROM 字段用上的节点。 */
    val sources: List<String> = buildList {
        ram.vendor.source?.let(::add)
        ram.capacity.source?.let(::add)
        rom.vendor.source?.let(::add)
        rom.vendorText.source?.let(::add)
        rom.capacity.source?.let(::add)
        rom.blockCapacity.source?.let(::add)
        rom.model.source?.let(::add)
        rom.firmware.source?.let(::add)
    }.distinct()

    /** 主页摘要：RAM 与 ROM 的厂商名都拿不到时返回 null（整行不显示）。 */
    fun summary(): HwProbeSummary? {
        val ramVendor = ram.vendor.summaryName
        val romVendor = rom.vendor.summaryName ?: rom.vendorText.value?.takeIf { it.isNotBlank() }
        return if (ramVendor == null && romVendor == null) null else HwProbeSummary(ramVendor, romVendor)
    }

    /** 原始内容（可复制）：每段带节点名。 */
    fun rawText(): String = rawTexts.joinToString("\n\n") { it.label + ":\n" + it.text }
}
