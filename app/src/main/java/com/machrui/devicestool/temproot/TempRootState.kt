package com.machrui.devicestool.temproot

/**
 * 「临时 Root」的状态机与失败分类（纯 JVM，无 Android 依赖）。
 *
 * 状态只能沿一条线往前走：
 *
 * ```
 * Idle ──beginCheck──> Checking ──beginRun──> Running ──succeed──> Succeeded
 *   ^                     │                     │
 *   │                     └──────fail───────────┴──> Failed
 *   └──────────────── reset（Running 之外都能回 Idle）
 * ```
 *
 * 两条硬规则，单测里钉死：
 *  1. **不允许从 Idle / Failed 直接进 Running** —— 每次运行都必须先过一遍检查
 *     （检查里会重新读设备事实并做 profile 比对）；
 *  2. **Running 期间不许重复启动** —— 同一时间只允许一次提权尝试
 *     （利用链「一个 boot 只能打一发」，重复触发可能 panic）。
 */

/** 失败原因。[TempRootFailure.text] 是给日志/页面用的**固定中文说明**，不含设备信息。 */
enum class TempRootFailureReason(val text: String) {
    /** 设备 / 内核不在内置 profile 表里，或没有打包对应二进制。 */
    UnsupportedProfile("设备不在支持列表内，已拒绝执行"),

    /** assets 里缺少该 profile 的二进制 / 配置文件。 */
    MissingAsset("安装包内缺少该机型的二进制"),

    /** 解压或 chmod 失败（存储满 / 目录不可写 / 二进制内容为空）。 */
    StageFailed("导出二进制失败"),

    /** 进程起不来（exec 被拒、路径不存在等）。 */
    ProcessStartFailed("无法启动二进制"),

    /** 180s 超时后被强杀。 */
    Timeout("执行超时，已强制结束"),

    /** 二进制自己拒绝运行（`vuln_precheck` 的 refusing to run / tracefs 不可用）。 */
    PrecheckRefused("二进制自检未通过，主动拒绝执行"),

    /** 非 0 退出码。 */
    NonZeroExit("执行失败（退出码非 0）"),

    /** 执行完但 `su -c id` 不是 uid=0。 */
    RootNotGranted("执行结束，但没有拿到 root（su -c id 不是 uid=0）"),

    /**
     * 输出里出现 SELinux / tracefs / uhid 拒绝，说明当前进程不在 shell 域。
     *
     * 这是本应用最可能遇到的失败：利用链的入口全部是 **shell 域（uid 2000）** 才有的权限
     * （`/dev/uhid`、`kmem/rss_stat/trigger`），普通应用进程（untrusted_app）没有这些授权。
     */
    ShellDomainRequired("入口需要 shell 域（uid 2000），普通应用身份无法完成"),

    /** 设备已经有 root（su 可用），临时提权没有意义，也不该再打一发。 */
    AlreadyRooted("设备已存在 root，已跳过"),

    /** 这个机型族需要导入链路包才能跑，但清单里没有（或没有选中）。 */
    PackMissing("未导入该机型族的链路包"),

    /** 链路包结构不对（缺文件 / 缺清单 / 字段不符）。 */
    PackInvalid("链路包校验未通过（文件缺失或格式不符）"),

    /** 运行前复核发现包内容与导入记录不一致（被替换过），或内核已经不再匹配。 */
    PackChanged("链路包内容与导入记录不一致，请重新导入"),

    /**
     * 没有可用的 Shizuku（未安装 / 未运行 / 未授权），无法以 shell 身份执行。
     *
     * 三族链路的入口都在 shell 域（uid 2000）：应用进程（untrusted_app）没有
     * `/dev/uhid` 与 tracefs 权限，直接在应用内 exec 必然失败。所以「Shizuku 不可用」
     * 本身就是一个明确的失败原因，而不是笼统的「启动失败」。
     */
    ShizukuUnavailable("未授权或未运行 Shizuku，无法以 shell 身份执行"),

    /**
     * 选了 root 通道，但执行前 `su -c id` 没有再返回 uid=0（root 授权被撤销 / su 被移除）。
     *
     * 与 [AlreadyRooted] 是相反的一对：那条是「非 root 通道但设备其实已经有 root」，
     * 这条是「root 通道但设备其实已经没有 root」。
     */
    RootUnavailable("未检测到 root（su 不可用或授权被拒），无法以 root 身份执行"),
}

/** 临时 Root 的状态（UI 直接观察这个）。 */
sealed interface TempRootState {

    /** 还没动过。 */
    data object Idle : TempRootState

    /** 正在读设备事实 + 比对 profile（不执行任何二进制）。 */
    data object Checking : TempRootState

    /** 正在执行。[profileId] 是当前链路。 */
    data class Running(val profileId: String) : TempRootState

    /** 成功：`su -c id` 返回 uid=0。 */
    data class Succeeded(
        val profileId: String,
        val rootIdLine: String,
        val elapsedMs: Long,
    ) : TempRootState

    /** 失败：[reason] 是分类结果，[detail] 是给用户/日志的补充说明（不含设备标识）。 */
    data class Failed(
        val reason: TempRootFailureReason,
        val detail: String = "",
    ) : TempRootState

    /** 是否正在跑（UI 用它禁用按钮 / 显示进度）。 */
    val isBusy: Boolean
        get() = this is Checking || this is Running

    /** 是否已经跑完（成功或失败）。 */
    val isFinished: Boolean
        get() = this is Succeeded || this is Failed
}

/**
 * 状态机的持有者。
 *
 * 刻意做成**不依赖协程 / Compose / Android** 的普通类：页面在协程里调用它，
 * 单测里直接同步调用断言即可。所有转移方法都是**布尔返回**——转移不合法时返回 false
 * 且状态不变，调用方据此拒绝重复点击。
 */
class TempRootSession(
    /** 墙上时间（毫秒），单测注入假时钟。 */
    private val now: () -> Long = System::currentTimeMillis,
) {

    /** 当前状态；只读。 */
    var state: TempRootState = TempRootState.Idle
        private set

    /** 本次运行的起始时间（[beginRun] 时记录）；不在 Running 时为 0。 */
    private var startedAt: Long = 0L

    /** Idle / Failed / Succeeded -> Checking。Running 或 Checking 期间返回 false。 */
    fun beginCheck(): Boolean {
        if (state.isBusy) return false
        state = TempRootState.Checking
        return true
    }

    /** Checking -> Running。其它状态返回 false（不允许跳过检查直接跑）。 */
    fun beginRun(profileId: String): Boolean {
        if (state !is TempRootState.Checking) return false
        startedAt = now()
        state = TempRootState.Running(profileId)
        return true
    }

    /** Checking / Running 期间就地失败（例如检查发现不支持）。 */
    fun fail(reason: TempRootFailureReason, detail: String = ""): Boolean {
        val from = state
        if (from is TempRootState.Succeeded) return false
        // Idle 也允许直接失败：页面可以在进入时先做一次「检查」并当场报不支持
        state = TempRootState.Failed(reason, detail)
        return true
    }

    /** Running -> Succeeded。其它状态返回 false。 */
    fun succeed(rootIdLine: String): Boolean {
        if (state !is TempRootState.Running) return false
        val profileId = (state as TempRootState.Running).profileId
        state = TempRootState.Succeeded(
            profileId = profileId,
            rootIdLine = rootIdLine,
            elapsedMs = (now() - startedAt).coerceAtLeast(0L),
        )
        return true
    }

    /** 回到 Idle（Running 期间拒绝）。 */
    fun reset(): Boolean {
        if (state is TempRootState.Running) return false
        startedAt = 0L
        state = TempRootState.Idle
        return true
    }
}
