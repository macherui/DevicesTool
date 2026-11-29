package com.machrui.devicestool.temproot

import com.machrui.devicestool.temproot.payload.PayloadMatch

/**
 * 工作台的**提权模式**与**可用性判定**（纯 JVM，单测见 `TempRootModeTest`）。
 *
 * ## 为什么要有这一层
 *
 * 月虹提权助手的核心 UX 是「Root 管理器与提权模式在**同一个工作台**里选，页面只显示当前
 * 模式需要的控件」（`assistant/.../ui/ModeSelectionScreen.kt` +
 * `manager/.../ui/features/workbench/PrivilegeWorkbenchScreen.kt`）。
 * 本应用照这个结构来，但把「模式」映射到我们已经有的四条执行路径：
 *
 * | 模式 | 执行身份 | 前置条件 |
 * |---|---|---|
 * | [TempRootMode.Root] | `su -c`（uid 0） | 设备已 root |
 * | [TempRootMode.Wireless] | 无线调试（adb shell，uid 2000） | Android 11+（API 30） |
 * | [TempRootMode.Shizuku] | Shizuku（shell 域，uid 2000） | Shizuku 已授权 |
 * | [TempRootMode.ExternalPayload] | 上面任一身份 + 导入的载荷 | 载荷库非空 + 至少一个身份 |
 *
 * 判定结果**必须带原因**（[ModeAvailability.blocker]），页面据此禁用并写清楚为什么——
 * 这是需求里「不满足时给具体原因」的落点，也是单测逐格覆盖的对象。
 */

/** 工作台的四个模式。 */
enum class TempRootMode(
    /** 稳定 id（日志 / 单测 / 存储用）。 */
    val id: String,
    /** 日志里的中文名（与 `ExecutionChannel.logTag` 同口径）。 */
    val logTag: String,
) {

    /** 已 root：直接 `su -c`。 */
    Root("root", "Root"),

    /** 无线调试：adb over TLS，权限等价于 shell（uid 2000）。 */
    Wireless("wireless", "无线调试"),

    /** Shizuku：借它的 shell 身份。 */
    Shizuku("shizuku", "Shizuku"),

    /** 外部载荷包：`.so` 载荷 + 上面任一执行身份。 */
    ExternalPayload("payload", "外部载荷包"),
    ;

    /** 是否需要设备已有 root。 */
    val needsRoot: Boolean get() = this == Root

    /** 是否与「无线调试」有关。 */
    val needsWireless: Boolean get() = this == Wireless

    /** 是否依赖 Shizuku。 */
    val needsShizuku: Boolean get() = this == Shizuku

    /** 是否走「外部载荷」这条路（与三条链路包走的是不同的载荷体系）。 */
    val isPayloadMode: Boolean get() = this == ExternalPayload

    /** 该模式对应的执行通道（`外部载荷包` 自己没有固定通道，返回 null）。 */
    val executionChannel: ExecutionChannel?
        get() = when (this) {
            Root -> ExecutionChannel.Root
            Wireless -> null
            Shizuku -> ExecutionChannel.Shizuku
            ExternalPayload -> null
        }

    companion object {

        /** id → 模式（未知返回 null）。 */
        fun fromId(id: String): TempRootMode? =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}

/** 模式不可用的原因（页面按 case 选文案，不拼字符串）。 */
enum class ModeBlocker(val code: String) {

    /** 可用。 */
    None("none"),

    /** 没有 root（`su -c id` 不是 uid=0）。 */
    NoRoot("no-root"),

    /** 系统版本太低（无线调试要 Android 11 / API 30）。 */
    AndroidTooOld("android-too-old"),

    /** 没装 Shizuku。 */
    ShizukuNotInstalled("shizuku-not-installed"),

    /** 装了但没在运行。 */
    ShizukuNotRunning("shizuku-not-running"),

    /** 在运行但本应用没被授权。 */
    ShizukuDenied("shizuku-denied"),

    /** 载荷库是空的（一条都没导入）。 */
    PayloadLibraryEmpty("payload-library-empty"),

    /** 载荷库有东西，但没有任何可用的执行身份（既没有 root 也没有授权 Shizuku）。 */
    NoExecutionIdentity("no-execution-identity"),
}

/**
 * 判定一个模式能否使用。
 *
 * @param enabled 是否可用（false 时页面禁用按钮）
 * @param blocker 不可用的原因（可用时为 [ModeBlocker.None]）
 * @param detail 给日志 / 详情用的补充（例如 Shizuku 的实际状态名）
 */
data class ModeAvailability(
    val mode: TempRootMode,
    val enabled: Boolean,
    val blocker: ModeBlocker = ModeBlocker.None,
    val detail: String = "",
) {
    /** 可用（页面里读起来比 `enabled` 顺一点）。 */
    val isEnabled: Boolean get() = enabled
}

/**
 * 判定所需的输入。
 *
 * 全部是**已经读好的事实**，不在这个层里做任何 IO —— 页面读一次、单测直接构造。
 */
data class ModeInputs(
    /** `su -c id` 是否是 uid=0。 */
    val rootAvailable: Boolean = false,
    /** `Build.VERSION.SDK_INT`（-1 = 未知，按「不满足」处理）。 */
    val sdkInt: Int = -1,
    /** Shizuku 状态。 */
    val shizuku: ShizukuStatus = ShizukuStatus.NotInstalled,
    /** 载荷库里的载荷条数（0 = 空库）。 */
    val payloadCount: Int = 0,
)

/** 模式可用性判定（纯函数）。 */
object TempRootModes {

    /** 无线调试要求的最低 API：Android 11（`adb pair` 从 11 才有）。 */
    const val WIRELESS_MIN_SDK: Int = 30

    /** 判定单个模式。 */
    fun availability(mode: TempRootMode, inputs: ModeInputs): ModeAvailability = when (mode) {
        TempRootMode.Root -> if (inputs.rootAvailable) {
            ModeAvailability(mode, enabled = true)
        } else {
            ModeAvailability(mode, enabled = false, blocker = ModeBlocker.NoRoot)
        }

        TempRootMode.Wireless -> if (inputs.sdkInt >= WIRELESS_MIN_SDK) {
            ModeAvailability(mode, enabled = true)
        } else {
            ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.AndroidTooOld,
                detail = "API " + inputs.sdkInt + " < " + WIRELESS_MIN_SDK,
            )
        }

        TempRootMode.Shizuku -> when {
            inputs.shizuku.isAuthorized -> ModeAvailability(mode, enabled = true)
            inputs.shizuku is ShizukuStatus.NotRunning -> ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.ShizukuNotRunning,
                detail = inputs.shizuku.logText,
            )

            inputs.shizuku is ShizukuStatus.PermissionDenied -> ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.ShizukuDenied,
                detail = inputs.shizuku.logText,
            )

            else -> ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.ShizukuNotInstalled,
                detail = inputs.shizuku.logText,
            )
        }

        TempRootMode.ExternalPayload -> when {
            inputs.payloadCount <= 0 -> ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.PayloadLibraryEmpty,
            )

            // 载荷解出来了一份，但没有任何身份能把它跑起来。
            // 这里**只认 root 与 Shizuku**：无线调试没有 stdin 管道把 200 KB 的 .so 搬进
            // /data/local/tmp（应用进程写不进去、shell 又读不到应用私有目录），
            // 撑不起载荷执行，所以不能算「有身份」。
            !inputs.rootAvailable && !inputs.shizuku.isAuthorized -> ModeAvailability(
                mode,
                enabled = false,
                blocker = ModeBlocker.NoExecutionIdentity,
            )

            else -> ModeAvailability(mode, enabled = true)
        }
    }

    /** 四个模式一起判（顺序固定，页面顶部的选择器直接用这个顺序）。 */
    fun all(inputs: ModeInputs): List<ModeAvailability> =
        TempRootMode.entries.map { availability(it, inputs) }

    /**
     * 默认选中的模式：**按偏好顺序第一个可用的**；一个都不可用时给 [TempRootMode.Root]。
     *
     * 偏好顺序与 UI 上的排列顺序**不同**，故意的：
     *  1. [TempRootMode.Root] —— 设备已经有 root，一条 `su -c` 就够，最省事；
     *  2. [TempRootMode.Shizuku] —— 已授权就立刻能用，不用配对；
     *  3. [TempRootMode.Wireless] —— 要用户拿配对码走一遍，比 Shizuku 多几步；
     *  4. [TempRootMode.ExternalPayload] —— 还要先导入载荷，门槛最高。
     */
    private val DEFAULT_PREFERENCE: List<TempRootMode> = listOf(
        TempRootMode.Root,
        TempRootMode.Shizuku,
        TempRootMode.Wireless,
        TempRootMode.ExternalPayload,
    )

    /** 见 [DEFAULT_PREFERENCE]。 */
    fun defaultMode(inputs: ModeInputs): TempRootMode =
        DEFAULT_PREFERENCE.firstOrNull { availability(it, inputs).isEnabled } ?: TempRootMode.Root
}

/** 前置条件的种类（页面按它选标签文案）。 */
enum class PrerequisiteKind(val code: String) {

    /** 内核范围（`uname -r`）。 */
    Kernel("kernel"),

    /** 系统版本（API / Android 大版本）。 */
    System("system"),

    /** ABI。 */
    Abi("abi"),

    /** 页大小。 */
    PageSize("page-size"),

    /** 需要的东西（管理器 / boot.img / OTA 链接 / 配对 / 载荷 …）。 */
    Tool("tool"),
}

/**
 * 一条前置条件检查结果。
 *
 * @param requirement 技术要求（语言中立的技术值，例如 `arm64-v8a` / `API 30+` / `su`）
 * @param actual 设备的实际值
 * @param satisfied 是否满足
 */
data class PrerequisiteCheck(
    val kind: PrerequisiteKind,
    val requirement: String,
    val actual: String,
    val satisfied: Boolean,
)

/**
 * 每个模式的**前置条件清单**（内核范围 / 系统版本 / ABI / 页大小 / 需要的东西）。
 *
 * 与 [TempRootModes.availability] 的分工：
 *  - 可用性只看「身份类」硬条件（有没有 root / 系统够不够新 / 有没有授权 / 载荷库空不空）；
 *  - 这里看「设备与链路」的匹配（内核 / 系统 / ABI / 页大小 / 依赖物），
 *    结果直接渲染成卡片里的「前置条件检查结果」那一栏。
 *
 * 参照月虹的做法：GhostLock 的「缓存 → 内置精确 profile → ROM V2 OTA」与 GhostKey 的
 * 「内置 profile → 用户 boot.img → OTA 链接」都是**有序的准备步骤**，每一步都有自己的
 * 前置与判定；这里把同一件事收敛成同一张检查表，避免把「为什么不行」散在 UI 里。
 */
object TempRootPrerequisites {

    /** 链路要求的页大小（三条上游链路都假设 4 KiB）。 */
    const val REQUIRED_PAGE_SIZE: Int = 4096

    /** 链路要求的 ABI。 */
    const val REQUIRED_ABI: String = "arm64-v8a"

    /**
     * 生成某个模式的检查表。
     *
     * @param mode 当前模式
     * @param facts 设备事实
     * @param inputs 身份类输入（与 [TempRootModes.availability] 同一份）
     * @param payloadMatch 载荷匹配结论（只有 [TempRootMode.ExternalPayload] 用得到）
     */
    fun checks(
        mode: TempRootMode,
        facts: DeviceFacts,
        inputs: ModeInputs,
        payloadMatch: PayloadMatch? = null,
    ): List<PrerequisiteCheck> {
        val abiOk = facts.isArm64
        val pageOk = facts.pageSize == REQUIRED_PAGE_SIZE
        val checks = mutableListOf<PrerequisiteCheck>()

        // —— 内核范围：三条链路按完整串 / 后缀精确匹配；载荷模式按载荷的内核提示 ——
        val kernelRequirement = when (mode) {
            TempRootMode.ExternalPayload -> payloadMatch?.let { describeKernel(it) } ?: "—"
            else -> "exact build / suffix"
        }
        checks += PrerequisiteCheck(
            kind = PrerequisiteKind.Kernel,
            requirement = kernelRequirement,
            actual = facts.kernelRelease.ifBlank { "—" },
            satisfied = facts.kernelRelease.isNotBlank(),
        )

        // —— 系统版本 ——
        val system = when (mode) {
            TempRootMode.Wireless -> PrerequisiteCheck(
                kind = PrerequisiteKind.System,
                requirement = "API " + TempRootModes.WIRELESS_MIN_SDK + "+",
                actual = if (inputs.sdkInt < 0) "—" else "API " + inputs.sdkInt,
                satisfied = inputs.sdkInt >= TempRootModes.WIRELESS_MIN_SDK,
            )

            TempRootMode.Shizuku -> PrerequisiteCheck(
                kind = PrerequisiteKind.System,
                requirement = "Android 6.0+",
                actual = if (inputs.sdkInt < 0) "—" else "API " + inputs.sdkInt,
                satisfied = inputs.sdkInt < 0 || inputs.sdkInt >= 23,
            )

            else -> PrerequisiteCheck(
                kind = PrerequisiteKind.System,
                requirement = "any",
                actual = if (inputs.sdkInt < 0) "—" else "API " + inputs.sdkInt,
                satisfied = true,
            )
        }
        checks += system

        // —— ABI / 页大小：四条路径都走同一套上游二进制，要求一致 ——
        checks += PrerequisiteCheck(
            kind = PrerequisiteKind.Abi,
            requirement = REQUIRED_ABI,
            actual = facts.abi.ifBlank { "—" },
            satisfied = abiOk,
        )
        checks += PrerequisiteCheck(
            kind = PrerequisiteKind.PageSize,
            requirement = REQUIRED_PAGE_SIZE.toString(),
            actual = facts.pageSize.toString(),
            satisfied = pageOk,
        )

        // —— 需要的东西 ——
        when (mode) {
            TempRootMode.Root -> checks += tool(
                requirement = "su",
                satisfied = inputs.rootAvailable,
            )

            TempRootMode.Wireless -> checks += tool(
                requirement = "wireless-pairing",
                satisfied = inputs.sdkInt >= TempRootModes.WIRELESS_MIN_SDK,
            )

            TempRootMode.Shizuku -> checks += tool(
                requirement = "shizuku",
                satisfied = inputs.shizuku.isAuthorized,
            )

            TempRootMode.ExternalPayload -> {
                checks += tool(
                    requirement = "payload",
                    satisfied = payloadMatch?.isMatched == true,
                )
                checks += tool(
                    requirement = "execution-identity",
                    satisfied = inputs.rootAvailable || inputs.shizuku.isAuthorized ||
                        inputs.sdkInt >= TempRootModes.WIRELESS_MIN_SDK,
                )
            }
        }
        return checks
    }

    /** 是否**全部**满足（卡片上的「前置条件」总判定）。 */
    fun allSatisfied(checks: List<PrerequisiteCheck>): Boolean = checks.all { it.satisfied }

    private fun tool(requirement: String, satisfied: Boolean) = PrerequisiteCheck(
        kind = PrerequisiteKind.Tool,
        requirement = requirement,
        actual = if (satisfied) "ok" else "—",
        satisfied = satisfied,
    )

    private fun describeKernel(match: PayloadMatch): String = when (match) {
        is PayloadMatch.Matched -> match.entry.hintDisplay
        is PayloadMatch.KernelMismatch -> match.expected.joinToString(" / ")
        is PayloadMatch.DeviceMismatch -> "no payload for this device"
        is PayloadMatch.AbiMismatch -> "no payload for this ABI"
        PayloadMatch.NoPayload -> "empty library"
    }
}
