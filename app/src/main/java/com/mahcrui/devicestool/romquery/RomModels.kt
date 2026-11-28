package com.mahcrui.devicestool.romquery

/**
 * 一台上游设备：机型名 + 设备代号 + 设备码。
 *
 * 设备码（deviceCode，如 `GH` / `GV`）只出现在系统版本号的尾部，用来把
 * `…AUTO` 补全成 `…WGHCNXM` 这种完整后缀。
 */
data class RomDevice(
    val name: String,
    val codeName: String,
    val deviceCode: String,
)

/** 区域：对应 miotaV3 请求里的 `r` 与设备代号后的区域段。 */
data class RomRegion(
    /** 下拉里显示的名字（与上游一致，如 "Default (CN)" / "EEA (EU)"）。 */
    val label: String,
    /** 请求参数 `r`：CN / MI / EU / CL … */
    val regionCode: String,
    /** 追加到设备代号后的区域段："" / "_global" / "_eea_global" … */
    val append: String,
)

/** 渠道（运营商）：对应设备代号后的渠道段。 */
data class RomCarrier(
    val label: String,
    val code: String,
    /** "" / "_demo" / "_dc" / "_at" … */
    val append: String,
)

/**
 * 区域 / 渠道 / Android 版本的静态表。
 *
 * 逐条移植自上游 `domain/.../data/DeviceInfoHelper.kt` 的 regionList / carrierList /
 * androidList，数值不做任何改动（否则拼出来的 codeNameExt 与设备码会对不上）。
 */
object RomCatalog {

    val regions: List<RomRegion> = listOf(
        RomRegion("Default (CN)", "CN", ""),
        RomRegion("GL (MI)", "MI", "_global"),
        RomRegion("EEA (EU)", "EU", "_eea_global"),
        RomRegion("CL", "CL", "_cl_global"),
        RomRegion("GT", "GT", "_gt_global"),
        RomRegion("ID", "ID", "_id_global"),
        RomRegion("IN", "IN", "_in_global"),
        RomRegion("JP", "JP", "_jp_global"),
        RomRegion("KR", "KR", "_kr_global"),
        RomRegion("LM", "LM", "_lm_global"),
        RomRegion("MX", "MX", "_mx_global"),
        RomRegion("RU", "RU", "_ru_global"),
        RomRegion("TR", "TR", "_tr_global"),
        RomRegion("TW", "TW", "_tw_global"),
        RomRegion("ZA", "ZA", "_za_global"),
    )

    val carriers: List<RomCarrier> = listOf(
        RomCarrier("Default (Xiaomi)", "XM", ""),
        RomCarrier("MiStore (Demo)", "DM", ""),
        RomCarrier("DeviceLockController", "DC", "_dc"),
        RomCarrier("AT&T", "AT", "_at"),
        RomCarrier("Bouygues", "BY", "_by"),
        RomCarrier("Claro", "CR", "_cr"),
        RomCarrier("Entel", "EN", "_en"),
        RomCarrier("3HK", "HG", "_hg"),
        RomCarrier("KDDI", "KD", "_kd"),
        RomCarrier("Movistar", "MS", "_ms"),
        RomCarrier("MTN", "MT", "_mt"),
        RomCarrier("Orange", "OR", "_or"),
        RomCarrier("SoftBank", "SB", "_sb"),
        RomCarrier("Altice France", "SF", "_sf"),
        RomCarrier("Telcel", "TC", "_tc"),
        RomCarrier("Telefónica", "TF", "_tf"),
        RomCarrier("Tigo", "TG", "_tg"),
        RomCarrier("TIM", "TM", "_ti"),
        RomCarrier("Vodacom", "VC", "_vc"),
        RomCarrier("Vodafone", "VF", "_vf"),
        RomCarrier("Watu", "WT", "_wt"),
    )

    /** Android 版本号 → 版本号首字母（`16.0` → `W`）。8.0/8.1 都是 O，与上游一致。 */
    private val androidTable: List<Pair<String, String>> = listOf(
        "17.0" to "X",
        "16.0" to "W",
        "15.0" to "V",
        "14.0" to "U",
        "13.0" to "T",
        "12.0" to "S",
        "11.0" to "R",
        "10.0" to "Q",
        "9.0" to "P",
        "8.1" to "O",
        "8.0" to "O",
        "7.1" to "N",
        "7.0" to "N",
        "6.0" to "M",
        "5.1" to "L",
        "5.0" to "L",
        "4.4" to "K",
    )

    val androidVersions: List<String> = androidTable.map { it.first }

    const val DEFAULT_REGION: String = "Default (CN)"
    const val DEFAULT_CARRIER: String = "Default (Xiaomi)"
    const val DEFAULT_ANDROID: String = "16.0"

    fun androidLetterOf(version: String): String? =
        androidTable.firstOrNull { it.first == version }?.second

    fun regionOf(label: String): RomRegion? = regions.firstOrNull { it.label == label }

    fun carrierOf(label: String): RomCarrier? = carriers.firstOrNull { it.label == label }

    // —— 反查（供 romquery/RomDeviceInfo 从系统版本号末段反解参数用）——

    /**
     * 安卓字母 → 安卓版本号（`W` → `16.0`）。
     *
     * 与上游 `DeviceInfoHelper.androidLetterCodeToVersion` 的 `associateBy` 语义一致：
     * 同一个字母有多条时取**最后一条**（`O` → 8.0 而不是 8.1，`L` → 5.0 而不是 5.1）。
     */
    fun androidVersionOfLetter(letter: String): String? {
        val key = letter.uppercase()
        return androidTable.lastOrNull { it.second == key }?.first
    }

    /** 区域码 → 下拉里显示的区域名（`CN` → Default (CN)）。 */
    fun regionOfCode(code: String): String? =
        regions.firstOrNull { it.regionCode.equals(code, ignoreCase = true) }?.label

    /** 渠道码 → 下拉里显示的渠道名（`XM` → Default (Xiaomi)）。 */
    fun carrierOfCode(code: String): String? =
        carriers.firstOrNull { it.code.equals(code, ignoreCase = true) }?.label
}

/** 查询表单（页面上的可编辑状态）。 */
data class RomQueryForm(
    val codeName: String = "",
    val deviceName: String = "",
    val regionLabel: String = RomCatalog.DEFAULT_REGION,
    val carrierLabel: String = RomCatalog.DEFAULT_CARRIER,
    val androidVersion: String = RomCatalog.DEFAULT_ANDROID,
    val systemVersion: String = "",
)

/** 结果卡片的类别，对应 miotaV3 返回的四个 ROM 节点。 */
enum class RomEntryKind { Current, Latest, Incremental, Cross }

/** 一条下载线路。 */
data class RomDownload(val label: String, val url: String)

/** 一张结果卡片。字段全部来自 miotaV3 的 `CurrentRom/LatestRom/IncrementRom/CrossRom` 节点。 */
data class RomEntry(
    val kind: RomEntryKind,
    val version: String,
    /** 展示用大版本：`MIUI 14` / `HyperOS 2.0`。 */
    val bigVersion: String,
    /** 底层 Android 版本（`codebase`）。 */
    val androidBase: String,
    /** F = 稳定版，X = 开发版。 */
    val branch: String,
    /** rom = 整包，ota = 增量包（`type`）。 */
    val packageType: String,
    val device: String,
    val fileName: String,
    val fileSize: String,
    val md5: String,
    val isBeta: Boolean,
    val isGov: Boolean,
    /**
     * 是否给出了两条官方直链（ultimateota / superota）。
     *
     * 对应 RNA `_xiaomi_official()` 的第三段返回值：服务端没下发可下载的文件名（连「不带分支」
     * 的补查也没拿到）时，官方直链不可用，只保留 CDN 两条。false 时结果卡片会多一行说明。
     */
    val officialAvailable: Boolean = true,
    val downloads: List<RomDownload>,
    val changelog: List<String> = emptyList(),
) {
    val id: String get() = "${kind.name}-$version-$fileName"
}

/** 出错类别：UI 侧映射到文案，`detail` 是可选的补充说明（如具体异常）。 */
enum class RomErrorKind {
    /** 网络不可达 / 超时 / 非 200。 */
    Network,

    /** 服务端返回空串或解密后为空。 */
    EmptyResponse,

    /** 解密或 JSON 解析失败（接口改版时出现）。 */
    Parse,

    /** 设备不在内置表 / 远端表里，无法补全 AUTO 后缀。 */
    UnknownDevice,

    /** 表单不完整（缺设备代号 / 系统版本号）。 */
    BadInput,
}

/** ROM 查询页的状态机。 */
sealed interface RomQueryState {

    /** 还没查过。 */
    data object Idle : RomQueryState

    /** 查询中（页面显示 LinearProgressIndicator）。 */
    data object Loading : RomQueryState

    /** 查到结果。`notice` 是服务端下发的小米温馨提示（可能为空）。 */
    data class Success(
        val entries: List<RomEntry>,
        val notice: String = "",
    ) : RomQueryState

    /** 请求成功但四个 ROM 节点都为空（该版本号在小米服务器上不存在）。 */
    data object Empty : RomQueryState

    /** 失败。 */
    data class Error(val kind: RomErrorKind, val detail: String = "") : RomQueryState
}

/**
 * XMS（小米应用商店随系统推送的安装包集合）区块的数据。
 *
 * 字段分两跳到达（见 [RomXms]）：第一跳是 miotaV3 响应里的 `xmsUpdateInfo`
 * （目标版本 / 包数 / 包名列表 / 注意事项），第二跳是 `getXmsVer` 返回的逐个安装包
 * （[apps]）。第一跳就有、第二跳没拿到时，[apps] 为空但其余字段照常显示。
 */
data class RomXmsInfo(
    val hasUpdate: Boolean = false,
    /** 当前版本（服务端 `curVer`，可能为空）。 */
    val curVer: String = "",
    /** 目标版本（服务端 `lstVer`），如 `C11`。 */
    val lstVer: String = "",
    /** 安装包数量（服务端 `pkgCnt`）。 */
    val pkgCnt: Int = 0,
    /** 优先级（服务端 `prio`，1 = 高）。 */
    val prio: Int = 0,
    /** 第一跳给出的包名列表。 */
    val packages: List<String> = emptyList(),
    /** 第二跳给出的逐个安装包。 */
    val apps: List<RomXmsApp> = emptyList(),
    /** 注意事项（服务端 `gentleNotice`，已去 HTML）。 */
    val gentleNotice: String = "",
    /** XMS 的更新日志（分类行 + `· ` 条目行）。 */
    val changelog: List<String> = emptyList(),
)

/**
 * XMS 区块的状态。
 *
 * 与 ROM 元数据一样：**每种状态都要在界面上说得出话**，不允许出现空白区块。
 */
sealed interface RomXmsState {

    /** 还没查过。 */
    data object Idle : RomXmsState

    /** 正在请求 `getXmsVer`。 */
    data object Loading : RomXmsState

    /** 这次查询的响应里没有 `xmsUpdateInfo`（该机型 / 该版本没有 XMS 内容）。 */
    data object NotAvailable : RomXmsState

    /** 拿到了（[info].apps 可能为空——那说明服务端只给了第一跳）。 */
    data class Ready(val info: RomXmsInfo) : RomXmsState

    /** 失败，[reason] 是给用户看的原因（HTTP 状态 / 服务端文案 / 解码失败摘要）。 */
    data class Failed(val reason: String) : RomXmsState
}
