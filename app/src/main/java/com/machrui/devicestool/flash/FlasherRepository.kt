package com.machrui.devicestool.flash

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.machrui.devicestool.util.RustBinary
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 底层刷写仓库：负责 root 检测、镜像拷贝、分区刷写与重启。
 *
 * 分区刷写优先使用随包分发的原生 Rust 引擎（rustflash，经 su 以 root 身份运行），
 * 若 assets 中未打包引擎，则自动回退到 `su dd` 方案。
 */
class FlasherRepository(
    /** 应用上下文：刷机脚本的 SAF 读写与 root shell 执行要用（[com.machrui.devicestool.flash.FlashScriptRunner]）。 */
    internal val context: Context,
) {

    /** AK3（AnyKernel3）压缩包刷入器：解压 / 校验 / 以 root 执行 anykernel.sh。 */
    private val ak3Flasher = Ak3Flasher(context)

    /** 分区备份执行器：root 流式读取 → 边读边打进 zip → root 管道写进 /sdcard。 */
    private val partitionBackup = PartitionBackup(context)

    /** 判断当前设备是否已授予本应用 root 权限（超时即视为未授权）。 */
    fun isRootAvailable(): Boolean {
        return try {
            val result = runSu(arrayOf("-c", "id -u"))
            result.first == 0 && result.second.trim() == "0"
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 是否随包提供了 Rust 刷写引擎。
     *
     * 注意：首次调用会触发从 assets 导出二进制到应用私有目录，属 I/O 操作，
     * 必须在后台线程调用。
     */
    fun hasRustEngine(): Boolean = RustBinary.binaryPath(context) != null

    /**
     * 探测设备上可刷写的分区名列表。
     *
     * 读取 `/dev/block/by-name` 目录下的符号链接名（即分区名），失败时返回空列表，
     * 由 UI 回退为手动输入。
     */
    fun listPartitions(): List<String> {
        return try {
            val result = runSu(arrayOf("-c", "ls -1 /dev/block/by-name"))
            if (result.first != 0) return emptyList()
            result.second.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .toList()
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /** 查询所选镜像的显示名与大小（字节），用于 UI 展示。 */
    fun imageInfo(uri: Uri): ImageInfo {
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } catch (t: Throwable) {
            // 忽略查询失败，使用兜底名称
        }
        return ImageInfo(
            name = name ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty(),
            size = size,
        )
    }

    /** 将用户选择的镜像（content Uri）拷贝到应用缓存目录，返回本地路径。 */
    @Throws(IOException::class)
    fun copyImage(uri: Uri): String {
        val dest = File(context.cacheDir, "flash_image_${System.currentTimeMillis()}")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IOException("Failed to read the selected image")
        return dest.absolutePath
    }

    /**
     * 将 [imagePath] 刷写到 [partition] 分区（如 boot、dtbo、system 等）。
     *
     * 优先使用 Rust 引擎；失败或无引擎时回退到 dd。
     *
     * @param verifyAfterFlash 刷写完成后是否回读校验。仅在 Rust 引擎可用时生效
     *   （dd 回退方案无法校验，此时会在日志中说明跳过原因）。
     * @param onPhase 阶段回调，用于让 UI 感知「拷贝中 / 刷写中 / 校验中」。
     * @return 成功则返回执行日志文本，失败抛 [FlashException]。
     */
    @Throws(FlashException::class)
    fun flashPartition(
        partition: String,
        imagePath: String,
        verifyAfterFlash: Boolean = false,
        onPhase: (FlashStep) -> Unit = {},
    ): String {
        // 1. 优先尝试 Rust 引擎：先把二进制暂存到 /data/local/tmp 以规避应用数据目录的 exec 限制
        val rustBin = RustBinary.binaryPath(context)
        if (rustBin != null) {
            onPhase(FlashStep.Flashing)
            val cmd = "cp ${shellQuote(rustBin)} /data/local/tmp/rustflash && " +
                "chmod 755 /data/local/tmp/rustflash && " +
                "/data/local/tmp/rustflash flash ${shellQuote(partition)} ${shellQuote(imagePath)}"
            val result = runSu(arrayOf("-c", cmd))
            if (result.first == 0) {
                val sb = StringBuilder(result.second.ifBlank { "rustflash: done" })

                if (verifyAfterFlash) {
                    onPhase(FlashStep.Verifying)
                    sb.append("\n\n--- verify ---")
                    val verifyCmd = "/data/local/tmp/rustflash verify " +
                        "${shellQuote(partition)} ${shellQuote(imagePath)}"
                    val v = runSu(arrayOf("-c", verifyCmd))
                    sb.append('\n').append(v.second.trim().ifBlank { "(no output)" })
                    if (v.first != 0) {
                        throw FlashException(FlashError.VERIFY_FAILED, sb.toString())
                    }
                }

                return sb.toString()
            }
            // 引擎执行失败，继续尝试 dd 回退
        }

        // 2. dd 回退方案
        onPhase(FlashStep.Flashing)
        val ddCmd = "dd if=${shellQuote(imagePath)} " +
            "of=/dev/block/by-name/$partition bs=4096"
        val result = runSu(arrayOf("-c", ddCmd))
        if (result.first != 0) {
            throw FlashException(FlashError.FLASH_FAILED, result.second.ifBlank { "dd: flash failed" })
        }
        val note = if (verifyAfterFlash) {
            "\n\n(no engine — verification skipped)"
        } else {
            ""
        }
        return "dd: ${result.second.trim()}\n\n(engine unavailable — fell back to dd)$note"
    }

    /**
     * 选中的文件是不是 AK3（AnyKernel3）压缩包。
     *
     * 先看扩展名（.zip），再退回读文件头 `PK\x03\x04`——有些文件选择器给出的显示名
     * 不带扩展名（如 `primary:Download/kernel`），只看名字会误判成裸镜像。
     */
    fun isAk3Archive(uri: Uri, displayName: String? = null): Boolean {
        val name = displayName ?: imageInfo(uri).name
        if (name.endsWith(".zip", ignoreCase = true)) return true
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val head = ByteArray(4)
                val read = input.read(head)
                read == 4 &&
                    head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                    head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
            } ?: false
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 走 AK3 路径刷入在内核页选中的 zip。
     *
     * 全流程（解压 / 校验 / 设备校验 / 依赖检测 / 执行 / 清理）都在 [Ak3Flasher] 里，
     * 这里只做转发，保持仓库层「一个动作一个入口」。
     *
     * @throws Ak3Exception 任一步失败，异常里带明确原因。
     */
    @Throws(Ak3Exception::class)
    fun flashAk3(uri: Uri, partition: String, onLine: (String) -> Unit): Int =
        ak3Flasher.flash(uri = uri, partition = partition, onLine = onLine)

    // ———— 分区备份（新增） ————

    /** 读分区字节数；读不到返回 0（UI 据此用不定长进度条）。 */
    fun backupPartitionSize(partition: String): Long = partitionBackup.partitionSize(partition)

    /**
     * 备份选中的分区为一个 zip（阻塞，须在 IO 线程调用）。
     *
     * 全流程（root 流式读取 / 边读边打包 / root 管道落盘 / 回退）都在 [PartitionBackup] 里。
     */
    @Throws(BackupException::class)
    fun backupPartitions(
        partitions: List<String>,
        onProgress: (BackupProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): BackupResult = partitionBackup.run(partitions = partitions, onProgress = onProgress, onLog = onLog)

    /** 取消正在进行的备份（destroy dd / cat 进程）。 */
    fun cancelBackup() = partitionBackup.cancel()

    /** 清理取消后残留的半成品 zip。 */
    fun cleanupBackup(): Boolean = partitionBackup.cleanupPending()

    /** 触发设备重启。 */
    fun reboot() {
        runSu(arrayOf("-c", "reboot"))
    }

    /**
     * 重启到指定模式（KernelSU 范式）：空串重启系统，其余为 `reboot <reason>`。
     * 常见 reason：recovery / bootloader（fastboot）/ edl（9008）。
     */
    fun rebootTo(reason: String) {
        if (reason.isBlank()) {
            reboot()
        } else {
            runSu(arrayOf("-c", shellQuote("reboot $reason")))
        }
    }

    /**
     * 读取 Bootloader 解锁状态（普通应用即可读，不需要 root）。
     *
     * 刷写分区的入口会先看它：已锁定 → 拒绝刷写；读不到（Unknown）→ 放行但警告。
     */
    fun bootloaderInfo(): BootloaderInfo = BootloaderProbe.read()

    /**
     * 以 root 身份执行命令。返回 (exitCode, 合并后的输出)。
     *
     * **必须带超时**：设备上没有 su、或 su 停在「是否授予权限」的提示上时，进程不会自己退出，
     * 旧实现会在这里无限阻塞——应用启动检测 root 时就卡死，用户看到的是「一直转圈」。
     * 超时按失败处理（exit = -1），这样无 root 设备也能正常进主界面。
     */
    private fun runSu(args: Array<String>): Pair<Int, String> {
        val commands = listOf("su") + args
        val process = try {
            ProcessBuilder(commands).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            return -1 to (t.message ?: "su: not available")
        }
        val output = StringBuilder()
        val sink = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(output) { output.append(line).append('\n') }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val finished = runCatching { process.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            runCatching { sink.join(500) }
            val text = synchronized(output) { output.toString() }
            return -1 to (text + "\n(su: 超时未返回，可能是没有授予 root 权限)")
        }
        runCatching { sink.join(500) }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        return exit to synchronized(output) { output.toString() }
    }

    /** 对 shell 参数进行单引号转义，避免路径含空格导致命令解析错误。 */
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        /** su 调用的最长等待时间：授权提示 / 无 su 时不再无限阻塞。 */
        const val SU_TIMEOUT_SECONDS = 5L
    }
}

/** 刷写过程抛出的异常，携带 [FlashError] 类型便于 UI 映射文案。 */
class FlashException(val error: FlashError, message: String) : Exception(message)

/** 所选镜像的基本信息，用于 UI 展示。 */
data class ImageInfo(val name: String, val size: Long) {

    /** 人类可读的大小文本；大小未知时返回 null。 */
    val readableSize: String?
        get() = when {
            size <= 0L -> null
            size < 1024L -> "$size B"
            size < 1024L * 1024 -> String.format("%.1f KB", size / 1024.0)
            size < 1024L * 1024 * 1024 -> String.format("%.1f MB", size / (1024.0 * 1024))
            else -> String.format("%.2f GB", size / (1024.0 * 1024 * 1024))
        }
}
