package com.machrui.devicestool.temproot

/**
 * 临时 Root 的**机型族注册表**与设备比对（纯 JVM，无 Android 依赖，单测直接跑）。
 *
 * 这张表的每一条都来自上游仓库的**原文**，不是猜的：
 *
 *  | 族 | 机型（ro.product.device） | 内核（uname -r） | 上游 |
 *  |---|---|---|---|
 *  | [TempRootFamily.Pyb110] | `PYB110` | 6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k（**完整串**） | CVE-2026-99491-main |
 *  | [TempRootFamily.Vermeer] | `vermeer` | 5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987（**完整串**） | 同上（`vuln_precheck.h` 的 `vuln_precheck_known[]`） |
 *  | [TempRootFamily.Pd2505] | `PD2505` | 6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k（**完整串**） | 同上 |
 *  | [TempRootFamily.Prague] | `prague` / `yili` | `-abogki536749445-4k`（**后缀**） | prague-CVE-2026-99491（JANUS-KSU） |
 *  | [TempRootFamily.Xring] | `violin` / `jinghu` / `dijun` | `-abogki553682993-4k`（**后缀**） | XRING-CVE-2026-99491（XRING-KSU） |
 *
 * 三条硬规则（单测里逐条钉死）：
 *  1. **只按 `uname -r` 匹配**：要么完整串相等，要么后缀精确相等；绝不用机型名反推内核，
 *     也不做「同厂商即兼容」这类模糊匹配 —— 预编译二进制是**按内核 build 精确适配**的，
 *     上游脚本 build 不符直接 `exit 32`（机型不符 `exit 33`）；
 *  2. **环境硬条件先行**：不是 arm64、或页大小不是 4 KiB，任何链路都不成立（与
 *     `vuln_precheck.h` 的 `machine` / `page` 判定一一对应）；
 *  3. **已知不兼容的 build 单独给结论**：XRING 的 `-abogki538445360-4k`（OS4.0.0.14 及更早）
 *     符号表与 `-abogki553682993-4k` 完全不同，带着错地址跑会 panic。它必须是
 *     [TempRootMatch.KnownIncompatibleBuild]，而不是笼统的「内核不在表里」。
 *
 * 打包策略（[TempRootPackaging]）：**没有任何一族内置在 APK 里**。pyb110 / prague / xring 三族
 * 合计约 7.5 MB 的预编译二进制一律走**外部链路包导入**（见 [TempRootPack]），避免 APK 涨到 25 MB+；
 * 其中 pyb110 的 `exp` 是 **GPL-2.0-only** 的第三方预编译二进制，与本项目的 GPL-3.0 不兼容，
 * 更不能随 APK 分发（v2.13 起改为导入，见 NOTICE.md）；
 * vermeer / pd2505 在上游仓库里只有源码，本应用不提供链路（[TempRootPackaging.SourceOnly]）。
 */

/**
 * 设备事实：全部来自只读接口（uname / getprop / Build），不含任何可识别用户的信息，
 * 也不会离开设备（本功能不采集、不上传任何数据）。
 */
data class DeviceFacts(
    /** `uname -r`（Android 上取 `System.getProperty("os.version")`）。 */
    val kernelRelease: String = "",
    /** `ro.build.id`。 */
    val buildId: String = "",
    /** `ro.product.device`（机型代号，如 `vermeer` / `PYB110` / `prague`）。 */
    val productDevice: String = "",
    /** `ro.board.platform`（SoC 平台，如 `taro` / `sun`）。 */
    val boardPlatform: String = "",
    /** 页大小：所有已知链路都假设 4 KiB 页（`vuln_precheck.h` 的 `page != 4096` 直接拦掉）。 */
    val pageSize: Int = 4096,
    /** 主 ABI：链路只有 aarch64 静态 ELF。 */
    val abi: String = "arm64-v8a",
) {
    /** 是否是 64 位 ARM（链路只支持 arm64）。 */
    val isArm64: Boolean get() = abi == "arm64-v8a" || abi == "arm64"
}

/** ABI 要求（链路只有 aarch64）。 */
enum class TempRootAbi(val id: String, val label: String) {
    Arm64("arm64", "arm64 · AArch64"),
    Arm32("arm", "arm · 32 位"),
    X86_64("x86_64", "x86_64"),
    ;

    /** 设备主 ABI 是否满足本要求。 */
    fun accepts(factsAbi: String): Boolean {
        val abi = factsAbi.trim()
        return when (this) {
            Arm64 -> abi == "arm64-v8a" || abi == "arm64"
            Arm32 -> abi.startsWith("armeabi")
            X86_64 -> abi.startsWith("x86")
        }
    }
}

/**
 * 入口域：链路要求以哪个 SELinux 域执行。
 *
 * 三条上游链路（RealCred / JANUS-KSU / XRING-KSU）的入口**全部**是 shell 域（uid 2000）：
 * `/dev/uhid` 与 `kmem/rss_stat/trigger` 只对 shell 授权，普通应用进程（untrusted_app）没有这些权限。
 * 这个结论决定了「应用内执行通常停在「需要 shell 域」」，页面必须写清楚。
 */
enum class TempRootEntryDomain(val label: String, val uid: Int) {
    /** `u:r:shell:s0`，uid 2000（adb shell / Shizuku）。 */
    Shell("u:r:shell:s0", 2000),
    ;

    companion object {
        /** 由 `pack.json` 的 `entry` 字段解析（大小写不敏感；未知返回 null）。 */
        fun fromId(id: String): TempRootEntryDomain? =
            entries.firstOrNull { it.name.equals(id.trim(), ignoreCase = true) || it.label.equals(id.trim()) }
    }
}

/**
 * 链路类型：决定「要打包什么」以及「跑起来还需要什么」。
 *
 * @param needsManagerApk 是否需要设备上装有 KernelSU 系管理器 APK（提供 ksud / libksud.so）
 */
enum class TempRootChain(val needsManagerApk: Boolean) {
    /** `tools/realcred/exp`：预编译静态 aarch64 ELF，不需要内核符号表，运行时读 profile.json。 */
    RealCred(needsManagerApk = true),

    /** `src/exp.c`：只有源码（`make exp` 需 NDK 交叉编译），运行时还要 ko + 符号表。 */
    UpstreamExp(needsManagerApk = true),

    /** `tools/k61821w`：预编译，但硬编码要求 `/data/local/tmp/{hold,capdump}`，普通应用写不进。 */
    KoBind(needsManagerApk = true),

    /** `tools/w61258/`：只有源码与辅助探针，没有成品链路。 */
    SourceOnly(needsManagerApk = false),

    /** JANUS-KSU：`bin/exploit-prague-99491` + `kernelsu-prague.ko` + `ksud-*`。 */
    JanusKsu(needsManagerApk = true),

    /** XRING-KSU：`libexploit*.so`（ELF 可执行）+ `*-violin.ko` + `ksud-*`。 */
    XringKsu(needsManagerApk = true),
}

/** 机型族（一族可能对应多台机型，例如 prague / yili 共用同一份内核构建）。 */
enum class TempRootFamily(
    /** 稳定 id，同时是链路包 `pack.json` 的 `family` 字段与 `filesDir/temproot/packs/<id>/`。 */
    val id: String,
    /** 页面展示名。 */
    val label: String,
    /** 链路类型。 */
    val chain: TempRootChain,
) {
    Pyb110("pyb110", "OnePlus PYB110 · RealCred", TempRootChain.RealCred),
    Vermeer("vermeer", "Redmi K70 vermeer · upstream exp", TempRootChain.UpstreamExp),
    Pd2505("pd2505", "iQOO 15 PD2505 · 源码", TempRootChain.SourceOnly),
    Prague("prague", "REDMI K90 Max / K Pad 2 · JANUS-KSU", TempRootChain.JanusKsu),
    Xring("xring", "玄戒 O1（violin / jinghu / dijun）· XRING-KSU", TempRootChain.XringKsu),
    ;

    companion object {
        /** `pack.json` 的 `family` 字段 → 族；未知返回 null（导入时据此拒绝）。 */
        fun fromId(id: String): TempRootFamily? =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}

/**
 * 一台机型：`ro.product.device` 是唯一判据；型号 / 商品名只用于页面与文档展示。
 *
 * @param codename `ro.product.device`
 * @param marketing 商品名
 * @param model 型号（未知留空，绝不编）
 */
data class TempRootDevice(
    val codename: String,
    val marketing: String = "",
    val model: String = "",
) {
    /** 与设备上报的 `ro.product.device` 比对（大小写不敏感）。 */
    fun matches(productDevice: String): Boolean =
        productDevice.isNotBlank() && codename.equals(productDevice.trim(), ignoreCase = true)

    /** 展示名：`prague · REDMI K90 Max (2604FRK1EC)`。 */
    val display: String
        get() {
            val tail = listOf(marketing, model).filter { it.isNotBlank() }
            return if (tail.isEmpty()) codename else codename + " · " + tail.joinToString(" / ")
        }
}

/**
 * 内核 build 匹配规则。
 *
 * 两种形态都要求**精确**：
 *  - [Exact]：`uname -r` 与登记串完全一致（`vuln_precheck.h` 的 `vuln_precheck_known[]` 就是完整串表）；
 *  - [Suffix]：`uname -r` 以登记后缀结尾（上游 App 的 `TARGET_KERNEL_SUFFIXES` 就是这么判的，
 *    例如 `-abogki536749445-4k`）。后缀里带着内核分支与 `abogki` 构建号，等价于一个精确 build 指纹。
 */
sealed interface TempRootKernelRule {

    /** 页面 / 文档展示用（后缀形态带 `*`）。 */
    val display: String

    /** 设备 `uname -r` 是否满足本规则。 */
    fun matches(release: String): Boolean

    /** `uname -r` 完整串相等。 */
    data class Exact(val release: String) : TempRootKernelRule {
        override val display: String get() = release
        override fun matches(release: String): Boolean = release.trim() == this.release
    }

    /** `uname -r` 后缀相等（例如 `-abogki553682993-4k`）。 */
    data class Suffix(val suffix: String) : TempRootKernelRule {
        override val display: String get() = "*" + suffix
        override fun matches(release: String): Boolean {
            val value = release.trim()
            return value.length > suffix.length && value.endsWith(suffix)
        }
    }

    companion object {
        /** 由 `pack.json` 的 `kernelSuffix` 构造（必须以 `-` 开头，否则拒绝）。 */
        fun fromPackSuffix(suffix: String): Suffix? {
            val value = suffix.trim()
            if (value.length < 4 || !value.startsWith("-") || value.contains(' ')) return null
            return Suffix(value)
        }
    }
}

/** 已知不兼容的 build（页面要把原因讲清楚，而不是说「不匹配」）。 */
data class TempRootKnownIncompatible(
    val rule: TempRootKernelRule,
    /** 为什么不行（页面直接显示）。 */
    val note: String,
) {
    fun matches(release: String): Boolean = rule.matches(release)
}

/** 链路的打包方式：决定「能不能直接跑」以及「页面要不要提示导入」。 */
enum class TempRootPackaging {
    /** 内置在 APK 的 `assets/temproot/<entryId>/`。 */
    Builtin,

    /** 需要用户导入外部链路包（`*.dtpack`）。 */
    ExternalPack,

    /** 上游只有源码，本应用不提供链路。 */
    SourceOnly,
}

/**
 * 一条 profile = 一个**机型族**（可含多台机型）+ 一条内核 build 规则。
 *
 * @param id 稳定 id（内置资产的目录名 / 日志里的链路名）
 * @param family 机型族
 * @param label 页面展示名
 * @param devices 该族机型清单（`ro.product.device`）
 * @param kernel 内核 build 规则
 * @param pageSize 页大小要求
 * @param abi ABI 要求
 * @param domain 所需入口域
 * @param exploit 链路入口二进制名（pack 内 / assets 内的文件名）；null = 没有可用二进制
 * @param module 内核模块名（可缺省，缺省时页面提示「需自备 .ko」）
 * @param ksud ksud 二进制名（可缺省）
 * @param extras 需要一并释放的同目录配置文件（如 `profile.json`）
 * @param arguments 传给二进制的固定参数
 * @param packaging 打包方式
 * @param notes 说明（页面「为什么」那一栏）
 * @param knownIncompatible 已知不兼容的 build（会单独给出结论）
 * @param platform 可选的平台二次确认（未记录则不做）
 * @param measuredOnDevice 上游是否在真机上跑通
 */
data class TempRootEntry(
    val id: String,
    val family: TempRootFamily,
    val label: String,
    val devices: List<TempRootDevice>,
    val kernel: TempRootKernelRule,
    val pageSize: Int = TempRootProfiles.REQUIRED_PAGE_SIZE,
    val abi: TempRootAbi = TempRootAbi.Arm64,
    val domain: TempRootEntryDomain = TempRootEntryDomain.Shell,
    val exploit: String? = null,
    val module: String? = null,
    val ksud: String? = null,
    val extras: List<String> = emptyList(),
    val arguments: List<String> = emptyList(),
    val packaging: TempRootPackaging = TempRootPackaging.SourceOnly,
    val notes: String = "",
    val knownIncompatible: List<TempRootKnownIncompatible> = emptyList(),
    val platform: String? = null,
    val measuredOnDevice: Boolean = false,
) {

    /** 链路类型（由族决定）。 */
    val chain: TempRootChain get() = family.chain

    /** 该族的机型代号清单。 */
    val codenames: List<String> get() = devices.map { it.codename }

    /** 链路二进制名（入口在前）—— 与 assets / 链路包内的文件名一致。 */
    val binaries: List<String>
        get() = listOfNotNull(exploit?.takeIf { it.isNotBlank() }, module, ksud) + extras

    /** 是否内置在 APK 里。 */
    val isBuiltin: Boolean get() = packaging == TempRootPackaging.Builtin

    /** 是否需要导入外部链路包。 */
    val needsPack: Boolean get() = packaging == TempRootPackaging.ExternalPack

    /** 上游只有源码、本应用没有可用链路。 */
    val isSourceOnly: Boolean get() = packaging == TempRootPackaging.SourceOnly || exploit.isNullOrBlank()
}

/** 匹配结果：**为什么行 / 为什么不行**都要说清楚，页面按 case 选文案，不拼字符串。 */
sealed interface TempRootMatch {

    /** 命中：内核 + 机型 + 页大小 + ABI 全部对上。 */
    data class Supported(
        val entry: TempRootEntry,
        /** 机型是否也核对上了（false = 只核对了内核，设备没报 `ro.product.device`）。 */
        val deviceConfirmed: Boolean = false,
    ) : TempRootMatch

    /**
     * 内核不在任何族的规则里。
     *
     * @param expected 注册表里所有可接受的内核（完整串或 `*后缀`）
     * @param actual 设备实际的 `uname -r`
     */
    data class KernelMismatch(
        val expected: List<String>,
        val actual: String,
        val family: TempRootFamily? = null,
    ) : TempRootMatch

    /** 内核命中某一族，但 `ro.product.device` 不在该族机型清单里。 */
    data class DeviceMismatch(
        val family: TempRootFamily,
        val expected: List<String>,
        val actual: String,
    ) : TempRootMatch

    /** 页大小不是链路要求的 4 KiB。 */
    data class PageSizeMismatch(
        val expected: Int,
        val actual: Int,
    ) : TempRootMatch

    /** 不是 arm64。 */
    data class AbiMismatch(
        val expected: String,
        val actual: String,
    ) : TempRootMatch

    /**
     * 命中「已知不兼容」的 build（例如 XRING 的 `-abogki538445360-4k`）。
     *
     * @param build 设备实际的 `uname -r`
     * @param matched 命中的那条不兼容规则
     * @param note 为什么不行
     */
    data class KnownIncompatibleBuild(
        val family: TempRootFamily,
        val build: String,
        val matched: String,
        val note: String,
    ) : TempRootMatch

    /** 读不到 `uname -r`（属性异常 / 权限）。 */
    data object EmptyKernel : TempRootMatch

    /** 稳定代号（日志 / 详情用；不参与 UI 文案映射）。 */
    val code: String
        get() = when (this) {
            is Supported -> "Supported"
            is KernelMismatch -> "KernelMismatch"
            is DeviceMismatch -> "DeviceMismatch"
            is PageSizeMismatch -> "PageSizeMismatch"
            is AbiMismatch -> "AbiMismatch"
            is KnownIncompatibleBuild -> "KnownIncompatibleBuild"
            is EmptyKernel -> "EmptyKernel"
        }

    /** 命中的 entry（只有 [Supported] 有；其余一律 null，便于「不支持就别跑」的写法）。 */
    val entryOrNull: TempRootEntry?
        get() = (this as? Supported)?.entry
}

/** 机型族注册表 + 比对逻辑（纯函数，无 Android 依赖）。 */
object TempRootProfiles {

    /** 链路要求的页大小（三条上游链路都是 4 KiB 页）。 */
    const val REQUIRED_PAGE_SIZE: Int = 4096

    /** 链路要求的 ABI。 */
    const val REQUIRED_ABI: String = "arm64"

    /**
     * 注册表。
     *
     * `pyb110-61821` / `prague-61269` / `xring-61821` 都是 [TempRootPackaging.ExternalPack]（导入链路包）；
     * `vermeer-515178` / `pd2505-61258` 是 [TempRootPackaging.SourceOnly]（仓库只有源码）。
     *
     * 保留后两条的理由：在**命中的设备**上可以给出「内核命中，但这条链路只有源码」这种精确结论，
     * 而不是笼统地说「未知设备」。
     */
    val all: List<TempRootEntry> = listOf(
        TempRootEntry(
            id = "pyb110-61821",
            family = TempRootFamily.Pyb110,
            label = "OnePlus PYB110 · Android 17 · 6.18.21",
            devices = listOf(TempRootDevice("PYB110", marketing = "OnePlus PYB110", model = "PYB110")),
            kernel = TempRootKernelRule.Exact("6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k"),
            exploit = TempRootPackFormat.EXPLOIT,
            extras = listOf("profile.json"),
            arguments = listOf("--mode=real_cred"),
            packaging = TempRootPackaging.ExternalPack,
            notes = "CVE-2026-99491 原始仓库的 RealCred 链路：预编译静态 aarch64 ELF，" +
                "不需要内核符号表，运行时读 profile.json。这一条是 GPL-2.0-only 的第三方二进制，" +
                "不随 APK 分发，需要自行导入链路包（包内入口名为 exploit，profile.json 随包带上）。",
            measuredOnDevice = true,
        ),
        TempRootEntry(
            id = "vermeer-515178",
            family = TempRootFamily.Vermeer,
            label = "Redmi K70 vermeer · Android 13 · 5.15.178",
            devices = listOf(TempRootDevice("vermeer", marketing = "Redmi K70")),
            kernel = TempRootKernelRule.Exact("5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987"),
            packaging = TempRootPackaging.SourceOnly,
            notes = "仓库里只有 src/exp.c（make exp 需 NDK 交叉编译），且运行时还要 ksu.ko + " +
                "ko-syms-5.15.178.txt；本应用不提供该链路。",
            measuredOnDevice = true,
        ),
        TempRootEntry(
            id = "pd2505-61258",
            family = TempRootFamily.Pd2505,
            label = "iQOO 15 PD2505 · Android 16 · 6.12.58",
            devices = listOf(TempRootDevice("PD2505", marketing = "iQOO 15", model = "PD2505")),
            kernel = TempRootKernelRule.Exact("6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k"),
            packaging = TempRootPackaging.SourceOnly,
            notes = "tools/w61258/ 只有源码与探针（W61258_*），没有可直接执行的成品链路；" +
                "k61821w 那条又硬编码要求 /data/local/tmp/{hold,capdump}，普通应用写不进去。",
            measuredOnDevice = true,
        ),
        TempRootEntry(
            id = "prague-61269",
            family = TempRootFamily.Prague,
            label = "REDMI K90 Max / K Pad 2 · Android 17 · 6.12.69",
            devices = listOf(
                TempRootDevice("prague", marketing = "REDMI K90 Max", model = "2604FRK1EC"),
                TempRootDevice("yili", marketing = "REDMI K Pad 2", model = "26048RP6AC"),
            ),
            kernel = TempRootKernelRule.Suffix("-abogki536749445-4k"),
            exploit = TempRootPackFormat.EXPLOIT,
            module = TempRootPackFormat.MODULE,
            ksud = TempRootPackFormat.KSUD,
            packaging = TempRootPackaging.ExternalPack,
            notes = "JANUS-KSU：bin/exploit-prague-99491（aarch64 静态）+ kernelsu-prague.ko + ksud-*。" +
                "两台机器共用同一份内核构建，符号布局一致。链路包需自行导入。",
            measuredOnDevice = true,
        ),
        TempRootEntry(
            id = "xring-61821",
            family = TempRootFamily.Xring,
            label = "玄戒 O1（violin / jinghu / dijun）· Android 17 · 6.18.21",
            devices = listOf(
                TempRootDevice("violin", marketing = "Xiaomi Pad 7S Pro 12.5", model = "25053RP5CC"),
                TempRootDevice("jinghu", marketing = "Xiaomi Pad 7 Ultra"),
                TempRootDevice("dijun", marketing = "Xiaomi 15S Pro"),
            ),
            kernel = TempRootKernelRule.Suffix("-abogki553682993-4k"),
            exploit = TempRootPackFormat.EXPLOIT,
            module = TempRootPackFormat.MODULE,
            ksud = TempRootPackFormat.KSUD,
            packaging = TempRootPackaging.ExternalPack,
            notes = "XRING-KSU：libexploit*.so（本身就是可执行 ELF）+ *-violin.ko + ksud-*。" +
                "只认 -abogki553682993-4k（OS4.0.5.0 起）；更早的 build 符号表不同，必须拒绝。",
            knownIncompatible = listOf(
                TempRootKnownIncompatible(
                    rule = TempRootKernelRule.Suffix("-abogki538445360-4k"),
                    note = "OS4.0.0.14 及更早的 build（-abogki538445360-4k）符号表与 v2 完全不同，" +
                        "带着错地址跑会 panic；上游把它直接从 TARGET_KERNEL_SUFFIXES 里排除了。",
                ),
            ),
            measuredOnDevice = true,
        ),
    )

    /** 注册表里所有可接受的内核（完整串 / `*后缀`）。 */
    val kernelDisplays: List<String> get() = all.map { it.kernel.display }.distinct()

    /** 按 id 取 entry（assets 目录名 / 日志里的链路名）。 */
    fun byId(id: String): TempRootEntry? = all.firstOrNull { it.id == id }

    /** 按族取 entry。 */
    fun byFamily(family: TempRootFamily): TempRootEntry? = all.firstOrNull { it.family == family }

    /**
     * 比对设备事实。
     *
     * 顺序（与 `vuln_precheck.h` 一致，单测里钉死）：
     *  1. `uname -r` 为空 → [TempRootMatch.EmptyKernel]；
     *  2. 不是 arm64 → [TempRootMatch.AbiMismatch]；
     *  3. 页大小不是 4 KiB → [TempRootMatch.PageSizeMismatch]；
     *  4. 命中「已知不兼容」build → [TempRootMatch.KnownIncompatibleBuild]（比「不在表里」更精确）；
     *  5. 内核规则不命中 → [TempRootMatch.KernelMismatch]；
     *  6. 内核命中但机型不对 → [TempRootMatch.DeviceMismatch]；
     *  7. 全过 → [TempRootMatch.Supported]。
     *
     * 任何一步不过都返回一个**具体**结论，绝不「尽力尝试」。
     */
    fun match(
        facts: DeviceFacts,
        entries: List<TempRootEntry> = all,
    ): TempRootMatch {
        val release = facts.kernelRelease.trim()
        if (release.isEmpty()) return TempRootMatch.EmptyKernel

        // 1) 环境硬条件：arm64 + 4 KiB 页
        if (!facts.isArm64) {
            return TempRootMatch.AbiMismatch(expected = REQUIRED_ABI, actual = facts.abi.ifBlank { "—" })
        }
        val expectedPage = entries.map { it.pageSize }.distinct().firstOrNull() ?: REQUIRED_PAGE_SIZE
        if (facts.pageSize != expectedPage) {
            return TempRootMatch.PageSizeMismatch(expected = expectedPage, actual = facts.pageSize)
        }

        // 2) 已知不兼容的 build：单独给结论（别让用户以为「只是没适配」）
        entries.forEach { entry ->
            val hit = entry.knownIncompatible.firstOrNull { it.matches(release) }
            if (hit != null) {
                return TempRootMatch.KnownIncompatibleBuild(
                    family = entry.family,
                    build = release,
                    matched = hit.rule.display,
                    note = hit.note,
                )
            }
        }

        // 3) 内核 build 匹配（完整串 / 后缀，都是精确比对）
        val candidates = entries.filter { it.kernel.matches(release) }
        if (candidates.isEmpty()) {
            return TempRootMatch.KernelMismatch(
                expected = entries.map { it.kernel.display }.distinct(),
                actual = release,
            )
        }

        // 4) 机型二次确认（设备没报 ro.product.device 时不算不匹配，只标记 deviceConfirmed=false）
        val device = facts.productDevice.trim()
        val deviceHit = candidates.firstOrNull { entry -> entry.devices.any { it.matches(device) } }
        if (deviceHit != null) return TempRootMatch.Supported(deviceHit, deviceConfirmed = true)
        if (device.isEmpty()) return TempRootMatch.Supported(candidates.first(), deviceConfirmed = false)

        // 5) 剩下的候选都不认这台机型 → 报「内核命中、机型不匹配」，并列出该族机型
        val first = candidates.first()
        return TempRootMatch.DeviceMismatch(
            family = first.family,
            expected = first.codenames,
            actual = device,
        )
    }

    /** 页面用：某族的所有机型代号（含商品名展示）。 */
    fun devicesOf(family: TempRootFamily): List<TempRootDevice> =
        all.firstOrNull { it.family == family }?.devices.orEmpty()
}
