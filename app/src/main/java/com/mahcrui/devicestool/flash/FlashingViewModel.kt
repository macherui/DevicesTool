package com.mahcrui.devicestool.flash

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mahcrui.devicestool.logging.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 应用内日志的 tag（与 BootloaderProbe / Ak3Flasher 同一个 flash tag）。 */
private const val TAG = "flash"

/**
 * 编排刷写流程的 ViewModel。
 *
 * 职责：
 *  - 应用启动时检测 root 权限，驱动 [RootUiState] 状态机；
 *  - 处理分区刷写（[flashImageToPartition]）的完整生命周期；
 *  - 管理重启对话框与刷写日志。
 *
 * 每个刷写操作自包含：调用方传入分区名与镜像 [Uri]，内部先拷贝到缓存、再执行
 * Rust 引擎（或 dd 回退）写入分区。
 */
class FlashingViewModel(private val repository: FlasherRepository) : ViewModel() {

    private val _rootState = MutableStateFlow<RootUiState>(RootUiState.Checking)
    val rootState: StateFlow<RootUiState> = _rootState.asStateFlow()

    /**
     * Bootloader 解锁状态。
     *
     * 无 root 也能读（getprop），所以在 root 检测的同一趟里一起读出来：
     * 终端 / ROM 查询 / USB 刷写（目标机侧）不依赖它，只有「刷本机分区」要求它已解锁。
     */
    private val _bootloader = MutableStateFlow<BootloaderInfo?>(null)
    val bootloader: StateFlow<BootloaderInfo?> = _bootloader.asStateFlow()

    /**
     * 刷写被权限挡下时的一次性提示（NO_ROOT / BOOTLOADER_LOCKED）。
     * 与 [FlashUiState.error] 分开：刷写根本没启动，不应该出现「刷写失败」对话框。
     */
    private val _privilegeNotice = MutableStateFlow<FlashError?>(null)
    val privilegeNotice: StateFlow<FlashError?> = _privilegeNotice.asStateFlow()

    fun clearPrivilegeNotice() {
        _privilegeNotice.value = null
    }

    /** 把「被权限挡下」的原因登记成一次性提示（由 UI 弹 Snackbar 后清掉）。 */
    fun reportBlocked(reason: FlashError) {
        _privilegeNotice.value = reason
    }

    /**
     * 现在能不能刷写分区；返回 null 表示可以，否则是挡下来的原因。
     *
     * **只有确认为锁定**（[BootloaderState.Locked]）才拦：读不到（Unknown）放行但警告；
     * 系统属性被 resetprop 类模块伪装成锁定、而内核 bootconfig 说已解锁（SpoofedUnlocked）
     * 时同样放行 —— 那台机器其实能刷（判定优先级见 [BootloaderProbe]）。
     */
    fun flashBlockReason(): FlashError? = flashBlockReasonFor(
        rootGranted = _rootState.value == RootUiState.Granted,
        bootloader = _bootloader.value,
    )

    /**
     * 放行但有风险时的一句说明（写进刷写日志 + 应用日志）。
     *
     * 「读不到」与被伪装成锁定的机器都必须放行，但不能让它们跟「真的已解锁」在界面上没区别：
     * 前者可能写进去起不来，后者是属性撒了谎（内核参数才是真话）。
     */
    private fun bootloaderWarning(info: BootloaderInfo?): String? = when (info?.state) {
        BootloaderState.Unknown ->
            "warning: bootloader lock state is unreadable — flashing continues, it fails if actually locked"

        BootloaderState.SpoofedUnlocked ->
            "notice: system properties report locked but /proc/bootconfig says unlocked" +
                " (properties spoofed) — flashing allowed"

        else -> null
    }

    private val _flashState = MutableStateFlow(FlashUiState())
    val flashState: StateFlow<FlashUiState> = _flashState.asStateFlow()

    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log.asStateFlow()

    /** 设备上探测到的分区名列表（空表示探测失败，UI 回退为手动输入）。 */
    private val _partitions = MutableStateFlow<List<String>>(emptyList())
    val partitions: StateFlow<List<String>> = _partitions.asStateFlow()

    private val _partitionsLoading = MutableStateFlow(false)
    val partitionsLoading: StateFlow<Boolean> = _partitionsLoading.asStateFlow()

    /** 是否随包提供了 Rust 刷写引擎（决定主页状态文案与校验能力）。 */
    private val _hasRustEngine = MutableStateFlow(false)
    val hasRustEngine: StateFlow<Boolean> = _hasRustEngine.asStateFlow()

    /**
     * AK3 流程的「明确失败原因」（一次性提示）。
     *
     * 刷写结果本身仍走 [FlashUiState.error]（只有 FLASH_FAILED 这类粗粒度枚举），
     * 但 AK3 的失败原因必须说清楚（缺 busybox / 设备不匹配 / 脚本非 0 退出…），
     * 所以单独开一条一次性消息通道，由 UI 用 Snackbar 弹出后清空。
     */
    private val _ak3Notice = MutableStateFlow<String?>(null)
    val ak3Notice: StateFlow<String?> = _ak3Notice.asStateFlow()

    /** 提示已展示，清掉避免旋转屏幕后重复弹。 */
    fun clearAk3Notice() {
        _ak3Notice.value = null
    }

    init {
        checkRoot()
        // 探测引擎可用性（涉及 assets 导出，放到 IO 线程）
        viewModelScope.launch {
            _hasRustEngine.value = withContext(Dispatchers.IO) { repository.hasRustEngine() }
        }
    }

    /**
     * 重新检测 root 权限 + Bootloader 解锁状态。
     *
     * 两者互不依赖：没有 root 也照样读 Bootloader（普通应用就能读 getprop），
     * 这样「无 root 也能用终端 / ROM 查询」的界面能同时显示刷写前置条件。
     */
    fun checkRoot() {
        _rootState.value = RootUiState.Checking
        viewModelScope.launch {
            val (granted, bootloader) = withContext(Dispatchers.IO) {
                repository.isRootAvailable() to runCatching { repository.bootloaderInfo() }.getOrNull()
            }
            _bootloader.value = bootloader
            // 放行但有风险的状态（读不到 / 属性被伪装）先记一条警告，设置页的日志里能看到
            bootloaderWarning(bootloader)?.let { AppLog.warn(TAG, it) }
            _rootState.value = if (granted) RootUiState.Granted else RootUiState.Denied
            if (granted) loadPartitions()
        }
    }

    /** 重启到指定模式（KernelSU 范式）：""=系统、recovery、bootloader、edl。 */
    fun rebootTo(reason: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.rebootTo(reason) }
        }
    }

    /** 探测设备分区列表（需要 root）。 */
    fun loadPartitions() {
        if (_partitionsLoading.value) return
        viewModelScope.launch {
            _partitionsLoading.value = true
            _partitions.value = withContext(Dispatchers.IO) { repository.listPartitions() }
            _partitionsLoading.value = false
        }
    }

    /** 查询所选镜像的显示名与大小。 */
    suspend fun queryImageInfo(uri: Uri): ImageInfo = withContext(Dispatchers.IO) {
        repository.imageInfo(uri)
    }

    /**
     * 将指定的镜像刷写到 [partition] 分区。
     *
     * @param partition 分区名，如 boot / dtbo / system 等。
     * @param uri 用户选择的镜像文件的 content Uri。
     * @param verifyAfterFlash 刷写完成后是否回读校验（仅 Rust 引擎可用时生效）。
     */
    fun flashImageToPartition(
        partition: String,
        uri: Uri?,
        verifyAfterFlash: Boolean = false,
    ) {
        val target = partition.trim()
        if (target.isBlank() || uri == null) return
        if (_flashState.value.step.isRunning()) return
        // 刷写前置条件：root + Bootloader 已解锁（无 root / 已锁定时直接挡下并说明原因）
        flashBlockReason()?.let { reason ->
            _privilegeNotice.value = reason
            appendLog("flash blocked: $reason ($target)")
            return
        }
        // 放行但有风险（读不到 / 属性被伪装）：把警告写进刷写日志，别让用户以为一切正常
        bootloaderWarning(_bootloader.value)?.let { warning ->
            appendLog(warning)
            AppLog.warn(TAG, warning)
        }

        viewModelScope.launch {
            _flashState.value = FlashUiState(step = FlashStep.Preparing)
            appendLog("preparing partition: $target")
            try {
                // 0. AK3（AnyKernel3）压缩包走脚本路径：不是 dd 一个镜像，而是在目标机上
                //    以 root 跑 anykernel.sh，由脚本自己解包 ramdisk / 重打包 / 写回分区
                val info = withContext(Dispatchers.IO) { repository.imageInfo(uri) }
                val isAk3 = withContext(Dispatchers.IO) { repository.isAk3Archive(uri, info.name) }
                if (isAk3) {
                    appendLog("kernel package (AK3): ${info.name}")
                    _flashState.value = FlashUiState(step = FlashStep.Flashing)
                    withContext(Dispatchers.IO) {
                        // 脚本输出逐行回传，直接写进日志面板
                        repository.flashAk3(uri = uri, partition = target) { line -> appendLog(line) }
                    }
                    _flashState.value = FlashUiState(step = FlashStep.Done)
                    return@launch
                }

                // 1. 拷贝镜像到应用缓存
                val path = withContext(Dispatchers.IO) { repository.copyImage(uri) }
                appendLog("image ready: $path")

                // 2. 执行刷写（可选：刷写后回读校验）
                val output = withContext(Dispatchers.IO) {
                    repository.flashPartition(
                        partition = target,
                        imagePath = path,
                        verifyAfterFlash = verifyAfterFlash,
                        onPhase = { phase -> _flashState.value = FlashUiState(step = phase) },
                    )
                }
                appendLog(output)
                _flashState.value = FlashUiState(step = FlashStep.Done)
            } catch (e: Ak3Exception) {
                // AK3 的失败原因必须原样告诉用户（缺 busybox / 设备不匹配 / 超时 …）
                _flashState.value = FlashUiState(step = FlashStep.Idle, error = FlashError.FLASH_FAILED)
                _ak3Notice.value = e.message
                appendLog("AK3 failed: [${e.failure.name}] ${e.message}")
            } catch (e: FlashException) {
                _flashState.value = FlashUiState(step = FlashStep.Idle, error = e.error)
                // 校验失败时 e.message 里带有引擎输出，一并写入日志便于排查
                appendLog("failed: ${e.message}")
            } catch (t: Throwable) {
                _flashState.value = FlashUiState(step = FlashStep.Idle, error = FlashError.FLASH_FAILED)
                appendLog("failed: ${t.message}")
            }
        }
    }

    /** 主动放弃本次刷写状态，清空日志。 */
    fun reset() {
        _flashState.value = FlashUiState()
        _log.value = ""
    }

    /** 触发重启。 */
    fun reboot() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.reboot() }
        }
    }

    private fun appendLog(line: String) {
        _log.value = if (_log.value.isBlank()) line else _log.value + "\n\n" + line
    }

    companion object {
        /** 由 Activity 注入依赖时使用。 */
        fun factory(context: Context): FlashingViewModel =
            FlashingViewModel(FlasherRepository(context.applicationContext))
    }
}
