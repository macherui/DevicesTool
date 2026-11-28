package com.machrui.devicestool.temproot

/**
 * 临时 Root 的 profile 表与设备比对。
 *
 * 这里的所有结论都来自 CVE 仓库里的**原文**（`README*.md` / `docs/exp.md` /
 * `tools/realcred/README.md` / `tools/w61258/README.md` / `pyb110-61821-cve99491-profile.json` /
 * `src/vuln_precheck.h`），不是猜的：
 *
 *  - `vuln_precheck.h` 的 `vuln_precheck_known[]` 只登记了**一个** release：
 *    `5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987`（Redmi K70 / vermeer）；
 *    不在表里的 release 被它当作「无法确认」并**拒绝运行**（除非 `--force`）。
 *  - 所以本文件也以 **uname -r 精确串** 作为唯一主键；机型 / 平台只做二次确认，
 *    绝不用机型名反推内核，也不做「同厂商即兼容」这类模糊匹配。
 *  - 仓库里**真正有预编译 ELF**的只有 6.18.21 那条（OnePlus PYB110，两个交付：
 *    `tools/k61821w` 与 `tools/realcred/exp`）；5.15.178 与 6.12.58 只有源码，
 *    需要 NDK 自行编译 —— 这两个 profile 在应用里只能显示「不支持」。
 *
 * 本文件**不依赖 Android**，可直接在纯 JVM 单测里跑（见 TempRootProfileTest）。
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
    /** `ro.product.device`（机型代号，如 `vermeer` / `PYB110`）。 */
    val productDevice: String = "",
    /** `ro.board.platform`（SoC 平台，如 `taro` / `pineapple`）。 */
    val boardPlatform: String = "",
    /** 页大小：利用链假设 4 KiB 页（`vuln_precheck.h` 的 `page != 4096` 直接拦掉）。 */
    val pageSize: Int = 4096,
    /** 主 ABI：链路只有 aarch64 静态 ELF。 */
    val abi: String = "arm64-v8a",
) {
    /** 是否是 64 位 ARM（链路只支持 arm64）。 */
    val isArm64: Boolean get() = abi == "arm64-v8a" || abi == "arm64"
}

/**
 * 利用链入口，决定「要打包什么」和「跑起来需要什么」。
 *
 * 判定依据（逐条来自仓库文档）：
 *  - [RealCred]：`tools/realcred/exp` 是预编译静态 aarch64 ELF，**不需要内核符号表**，
 *    运行时读 profile.json；管理器 APK 的 `lib/arm64/libksud.so` 由它自己解析。
 *  - [UpstreamExp]：`src/exp.c` 只有源码（`make exp` 用 NDK 交叉编译），运行时要
 *    `/data/local/tmp/ksu-a13.ko` + `ko-syms-5.15.178.txt`，仓库里**没有 ko 二进制**。
 *  - [KoBind]：`tools/k61821w` 是预编译 ELF（离线绑定符号），但运行时**硬编码**要求
 *    `/data/local/tmp/hold`（`W61821_agent.c` 打开它）与 `/data/local/tmp/capdump`
 *    （`W61821_plant.c` 执行它）—— 这两个路径普通应用**无法写入**（`/data/local/tmp` 是
 *    `shell:shell 0771`），所以本应用不打包它。
 *  - [SourceOnly]：`tools/w61258/` 下的 W61258_* 与 `tools/hold|capdump|tinycred` 都是源码或辅助探针，
 *    没有可直接用的成品链路。
 */
enum class TempRootChain(
    /** 是否需要设备上装有 KernelSU 系管理器 APK（提供 ksud / libksud.so）。 */
    val needsManagerApk: Boolean,
) {
    RealCred(needsManagerApk = true),
    UpstreamExp(needsManagerApk = true),
    KoBind(needsManagerApk = true),
    SourceOnly(needsManagerApk = false),
}

/**
 * 一个 profile = 一个**精确的内核构建**。
 *
 * @param id 稳定 id，同时是 assets 目录名（`assets/temproot/<id>/`）
 * @param label 页面展示名（机型 + Android + 内核短版本）
 * @param chain 入口链类型
 * @param kernelRelease `uname -r` 精确串（唯一主键）
 * @param productDevice `ro.product.device`；null = 该构建没有可靠的机型名可校验
 * @param boardPlatform `ro.board.platform`；null = 仓库没记录
 * @param binary 打包进 assets 的可执行文件名；**null = 没有预编译二进制，应用内只能显示不支持**
 * @param extras 需要一并释放到工作目录的配置文件（assets 内同名）
 * @param arguments 传给二进制的固定参数（不含 argv[0]）
 * @param measuredOnDevice 作者是否在真机上跑通过（仓库 README 的实测记录）
 * @param profileVerified 仓库自己的 `verified` 标记（profile.json 的 `verified` 字段）
 */
data class TempRootProfile(
    val id: String,
    val label: String,
    val chain: TempRootChain,
    val kernelRelease: String,
    val productDevice: String?,
    val boardPlatform: String?,
    val binary: String?,
    val extras: List<String> = emptyList(),
    val arguments: List<String> = emptyList(),
    val measuredOnDevice: Boolean = false,
    val profileVerified: Boolean = false,
)

/** 不支持的具体原因（页面按它选文案，不拼字符串）。 */
enum class TempRootUnsupportedReason {
    /** 读不到 uname -r（权限 / 属性异常）。 */
    EmptyKernel,

    /** 内核 release 不在内置 profile 表里 —— `vuln_precheck` 同样会拒绝运行。 */
    UnknownKernel,

    /** 内核命中，但 ro.product.device 对不上（同内核不同机型）。 */
    DeviceMismatch,

    /** 内核命中，但 ro.board.platform 对不上。 */
    PlatformMismatch,

    /** 内核命中，但该构建没有可用的预编译二进制（只有源码，需自行用 NDK 编译）。 */
    NoPackagedBinary,

    /** 页大小不是 4 KiB（链路假设 4 KiB 页）。 */
    UnsupportedPageSize,

    /** 不是 arm64（链路只有 aarch64 静态 ELF）。 */
    UnsupportedAbi,
}

/** 比对结果。 */
sealed interface TempRootMatch {

    /**
     * 支持：profile 命中且本应用打包了它的二进制。
     *
     * @param deviceConfirmed 机型是否也核对上了（false = 只核对了内核，机型为空或未记录）
     */
    data class Supported(
        val profile: TempRootProfile,
        val deviceConfirmed: Boolean,
    ) : TempRootMatch

    /** 不支持：[reason] 说明为什么，[candidate] 是内核命中但没通过二次校验的那个 profile（可空）。 */
    data class Unsupported(
        val reason: TempRootUnsupportedReason,
        val kernelRelease: String,
        val candidate: TempRootProfile? = null,
    ) : TempRootMatch

    /** 本应用是否打包了这一条链路的二进制。 */
    val profileOrNull: TempRootProfile?
        get() = when (this) {
            is Supported -> profile
            is Unsupported -> candidate
        }
}

/** 内置 profile 表 + 比对逻辑（纯函数，无 Android 依赖）。 */
object TempRootProfiles {

    /**
     * 内置 profile 表。
     *
     * 只有 [TempRootChain.RealCred] 那一条带二进制：
     * `app/src/main/assets/temproot/pyb110-61821/{exp,profile.json}`。
     * 另外两条保留在表里，是为了在**命中的设备**上给出「支持但本包未内置二进制」这种
     * 精确结论，而不是笼统地说「未知设备」。
     */
    val all: List<TempRootProfile> = listOf(
        TempRootProfile(
            id = "pyb110-61821",
            label = "OnePlus PYB110 \u00b7 Android 17 \u00b7 6.18.21",
            chain = TempRootChain.RealCred,
            kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
            productDevice = "PYB110",
            boardPlatform = null,
            binary = "exp",
            extras = listOf("profile.json"),
            arguments = listOf("--mode=real_cred"),
            measuredOnDevice = true,
            profileVerified = false,
        ),
        TempRootProfile(
            id = "vermeer-515178",
            label = "Redmi K70 vermeer \u00b7 Android 13 \u00b7 5.15.178",
            chain = TempRootChain.UpstreamExp,
            kernelRelease = "5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987",
            productDevice = "vermeer",
            boardPlatform = null,
            binary = null,
            measuredOnDevice = true,
            profileVerified = false,
        ),
        TempRootProfile(
            id = "pd2505-61258",
            label = "iQOO 15 PD2505 \u00b7 Android 16 \u00b7 6.12.58",
            chain = TempRootChain.SourceOnly,
            kernelRelease = "6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k",
            productDevice = "PD2505",
            boardPlatform = null,
            binary = null,
            measuredOnDevice = true,
            profileVerified = false,
        ),
    )

    /**
     * 比对设备事实。
     *
     * 顺序与 `vuln_precheck.h` 一致：先看 release 是否在表里（它是最硬的判据），
     * 再看 arm64 / 4 KiB 页这两个环境硬条件，最后看机型 / 平台与「有没有二进制」。
     * 任何一步不过都返回 [TempRootMatch.Unsupported]，绝不「尽力尝试」。
     */
    fun match(
        facts: DeviceFacts,
        profiles: List<TempRootProfile> = all,
    ): TempRootMatch {
        val release = facts.kernelRelease.trim()
        if (release.isEmpty()) {
            return TempRootMatch.Unsupported(TempRootUnsupportedReason.EmptyKernel, release)
        }

        // 1) 环境硬条件：arm64 + 4 KiB 页（与 vuln_precheck 的 machine / page 判定一一对应）
        if (!facts.isArm64) {
            return TempRootMatch.Unsupported(TempRootUnsupportedReason.UnsupportedAbi, release)
        }
        if (facts.pageSize != 4096) {
            return TempRootMatch.Unsupported(TempRootUnsupportedReason.UnsupportedPageSize, release)
        }

        // 2) 内核精确匹配
        val candidate = profiles.firstOrNull { it.kernelRelease == release }
            ?: return TempRootMatch.Unsupported(TempRootUnsupportedReason.UnknownKernel, release)

        // 3) 机型 / 平台二次确认（事实为空时不算不匹配，只标记 deviceConfirmed=false）
        val device = facts.productDevice.trim()
        val expectedDevice = candidate.productDevice
        if (!expectedDevice.isNullOrBlank() && device.isNotEmpty() &&
            !expectedDevice.equals(device, ignoreCase = true)
        ) {
            return TempRootMatch.Unsupported(
                TempRootUnsupportedReason.DeviceMismatch,
                release,
                candidate,
            )
        }
        val platform = facts.boardPlatform.trim()
        val expectedPlatform = candidate.boardPlatform
        if (!expectedPlatform.isNullOrBlank() && platform.isNotEmpty() &&
            !expectedPlatform.equals(platform, ignoreCase = true)
        ) {
            return TempRootMatch.Unsupported(
                TempRootUnsupportedReason.PlatformMismatch,
                release,
                candidate,
            )
        }

        // 4) 有没有可跑的二进制
        if (candidate.binary.isNullOrBlank()) {
            return TempRootMatch.Unsupported(
                TempRootUnsupportedReason.NoPackagedBinary,
                release,
                candidate,
            )
        }

        val deviceConfirmed = !expectedDevice.isNullOrBlank() &&
            expectedDevice.equals(device, ignoreCase = true)
        return TempRootMatch.Supported(candidate, deviceConfirmed)
    }

    /** 按 id 取 profile（assets 目录名 -> profile）。 */
    fun byId(id: String): TempRootProfile? = all.firstOrNull { it.id == id }
}
