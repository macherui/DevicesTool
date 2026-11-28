package com.machrui.devicestool.flash

/**
 * 应用启动时的 root 权限检测状态机。
 */
sealed interface RootUiState {
    /** 正在检测 root 权限 */
    data object Checking : RootUiState

    /** 已获取 root 权限，可正常进入主界面 */
    data object Granted : RootUiState

    /** 未检测到 root 权限 */
    data object Denied : RootUiState

    /** 检测过程出现异常 */
    data object Error : RootUiState
}

/**
 * 刷写流程的各个阶段。
 */
enum class FlashStep {
    Idle,
    Preparing,
    Flashing,

    /** 刷写完成后，逐块比对分区内容与镜像 */
    Verifying,
    Done;

    fun isRunning(): Boolean = this in setOf(Preparing, Flashing, Verifying)
}

/**
 * 刷写过程的具体错误类型，用于映射到提示文案。
 */
enum class FlashError {
    NO_ROOT,

    /** Bootloader 未解锁：分区刷写被拒绝（写进去也会被 AVB 拒绝启动）。 */
    BOOTLOADER_LOCKED,

    IMAGE_OPEN_FAILED,
    FLASH_FAILED,

    /** 写入完成但回读校验不一致 */
    VERIFY_FAILED,
    REBOOT_FAILED,
}

/**
 * 刷写前置判定（纯函数，单测直接钉住「只有确认为锁定才拦」）。
 *
 * 「能不能刷本机分区」= 有 root 且 Bootloader 未锁定。Bootloader 这一半只在**确认为锁定**
 * （[BootloaderState.Locked]）时拦：
 *
 *  - [BootloaderState.Unknown]：读不到信号 → 放行，由 UI / 日志给警告（硬拦会误伤隐藏了属性的 ROM）；
 *  - [BootloaderState.SpoofedUnlocked]：系统属性把锁定伪装成「已锁定」、内核 bootconfig 说已解锁
 *    → 放行（这种机器其实能刷，getprop 撒了谎）。
 *
 * @param rootGranted 是否已拿到 root 权限
 * @param bootloader 最近一次 Bootloader 探测结果（null = 还没探测完）
 */
fun flashBlockReasonFor(rootGranted: Boolean, bootloader: BootloaderInfo?): FlashError? = when {
    !rootGranted -> FlashError.NO_ROOT
    bootloader?.state == BootloaderState.Locked -> FlashError.BOOTLOADER_LOCKED
    else -> null
}

/**
 * 刷写流程的 UI 状态。
 */
data class FlashUiState(
    val step: FlashStep = FlashStep.Idle,
    val error: FlashError? = null,
)
