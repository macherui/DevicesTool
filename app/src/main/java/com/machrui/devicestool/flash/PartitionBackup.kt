package com.machrui.devicestool.flash

import android.content.Context
import android.os.Build
import com.machrui.devicestool.logging.AppLog
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** AppLog 的 tag：与刷写链路共用 flash，日志页里一眼能筛出来。 */
private const val TAG = "flash"

/**
 * 一次备份的实时进度（UI 直接消费）。
 *
 * @param partition 当前正在读的分区名（空串 = 还没开始）
 * @param partitionIndex 当前分区序号（1 起）
 * @param partitionCount 本次要备份的分区总数
 * @param bytesRead 已读（= 已写入 zip）的字节数，跨分区累计
 * @param totalBytes 所有分区大小之和；**0 表示未知**（读不到 blockdev / proc 信息），
 *   UI 据此把进度条切成不定长
 * @param bytesPerSecond 实测速率（字节/秒）
 */
data class BackupProgress(
    val partition: String = "",
    val partitionIndex: Int = 0,
    val partitionCount: Int = 0,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
) {

    /** 总量已知 → 进度条用确定进度。 */
    val hasKnownTotal: Boolean get() = totalBytes > 0L

    /** 0f..1f；总量未知返回 null（官方 LinearProgressIndicator 收 null 即不定长）。 */
    val fraction: Float?
        get() = if (hasKnownTotal) (bytesRead.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else null
}

/** 备份失败分类（UI 侧映射成本地化文案，而不是甩一句「备份失败」）。 */
enum class BackupFailure {
    /** 没有 root：读不了 /dev/block/by-name。 */
    NoRoot,

    /** 一个分区都没选。 */
    NoPartitions,

    /** 分区名非法（含路径分隔符 / .. / 空串）。 */
    InvalidName,

    /** 读分区失败（dd 打不开或退出码非 0）。 */
    ReadFailed,

    /** 写 zip 失败（root 管道与应用外部目录都写不进去）。 */
    WriteFailed,
}

/** 带明确分类的备份异常。 */
class BackupException(val failure: BackupFailure, message: String) : Exception(message)

/** 用户取消：与「失败」分开，UI 显示「已取消」而不是错误色。 */
class BackupCancelledException : Exception("backup cancelled")

/** 备份成功后返回给 UI 的信息。 */
data class BackupResult(
    /** 最终文件（root 管道成功时是 /sdcard 下的路径对应的 File；回退时在应用外部目录）。 */
    val file: File,
    /** 展示用路径：root 管道写入时就是 /sdcard/DevicesTool/Backups/xxx.zip。 */
    val displayPath: String,
    /** 文件大小（字节）。 */
    val sizeBytes: Long,
    /** 非 null 表示发生了回退，这句就是 UI 上要显示的「回退原因」。 */
    val fallbackReason: String?,
    /** 每个分区的条目信息（name / 字节数 / md5 / 来源设备路径）。 */
    val entries: List<PartitionBackupArchive.EntryMeta>,
)

/**
 * 分区备份的**纯 Java I/O 核心**：流式打包、进度回调、MD5、manifest / README 生成。
 *
 * 这里刻意不碰任何 Android API —— 全部是 File / Stream / 字符串处理，
 * 因此可以在纯 JVM 单元测试里直接跑（见 PartitionBackupTest）。
 *
 * ## 为什么是「流式」
 *
 * 大分区（super / userdata 动辄数个 GB）如果先落盘成 img 再压缩，等于瞬间吃掉双份空间。
 * 这里除了 zip 本身以外不产生任何临时文件：读取流 → 边算 MD5 → 边写进 [ZipOutputStream]，
 * 每块都回调一次进度。
 */
object PartitionBackupArchive {

    /** root 管道写入的目标目录（sdcard 根下的应用目录，不需要任何存储权限）。 */
    const val SDCARD_DIR: String = "/sdcard/DevicesTool/Backups"

    /** manifest 条目名。 */
    const val MANIFEST_NAME: String = "manifest.json"

    /** 说明文件条目名。 */
    const val README_NAME: String = "README.txt"

    /** 文件名前缀：DevicesTool-backup-<yyyyMMdd-HHmmss>.zip */
    const val FILE_PREFIX: String = "DevicesTool-backup-"

    /** 边读边写的块大小（256 KB）。 */
    private const val CHUNK = 256 * 1024

    /** manifest 的 schema 版本（以后加字段时用它区分）。 */
    const val MANIFEST_SCHEMA: Int = 1

    /** 单个分区的读取源：名字、设备路径、期望大小（0 = 未知）、以及打开输入流的动作。 */
    class Source(
        val partition: String,
        val devicePath: String,
        val sizeBytes: Long,
        val open: () -> InputStream,
    )

    /** 写进 manifest 的设备 / 应用信息（全部是纯字符串，便于测试断言）。 */
    data class ManifestMeta(
        val appVersion: String,
        val deviceCodename: String,
        val deviceModel: String,
        val androidVersion: String,
        val buildFingerprint: String,
        val backupTimeIso: String,
        val sdkInt: Int = 0,
    )

    /** 单个分区条目在 manifest 里的记录（也是 UI 展示的条目清单）。 */
    data class EntryMeta(
        val partition: String,
        val file: String,
        val bytes: Long,
        val md5: String,
        val devicePath: String,
    )

    /**
     * 生成文件名：DevicesTool-backup-<yyyyMMdd-HHmmss>.zip，时间取**本地时区**。
     *
     * @param nowMs 毫秒时间戳
     * @param zone 时区，默认系统时区（测试可注入固定时区）
     */
    fun fileName(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        format.timeZone = zone
        return FILE_PREFIX + format.format(Date(nowMs)) + ".zip"
    }

    /**
     * 分区名合法性：只允许字母 / 数字 / 下划线 / 连字符 / 点，且不能以点开头，
     * 不能是 . 或 ..，长度 1..64。
     *
     * 分区名会被拼进设备路径与 shell 命令，**必须先过这一关**：
     * by-name/../../data 这种名字会把读取（以及之后的 rm）带出 /dev/block。
     */
    fun isValidPartitionName(name: String): Boolean {
        if (name.isEmpty() || name.length > 64) return false
        if (name.startsWith(".")) return false
        return name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
    }

    /** 条目的文件名：<partition>.img */
    fun imgName(partition: String): String = partition + ".img"

    /**
     * 流式打包：按 [sources] 的顺序写 <partition>.img，随后写 manifest.json 与 README.txt。
     *
     * @param out zip 的输出目标（root 管道的 cat stdin / 应用外部目录的 FileOutputStream）
     * @param onProgress 每块回调一次（分区名、已读字节、总字节、速率）
     * @param isCancelled 每块检查一次，返回 true 立即抛 [BackupCancelledException]
     * @return 各条目的 name / 字节数 / MD5（顺序与 [sources] 一致）
     */
    fun write(
        out: OutputStream,
        sources: List<Source>,
        meta: ManifestMeta,
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): List<EntryMeta> {
        if (sources.isEmpty()) throw BackupException(BackupFailure.NoPartitions, "没有选择任何分区")
        val totalBytes = if (sources.all { it.sizeBytes > 0L }) sources.sumOf { it.sizeBytes } else 0L
        val startedNs = System.nanoTime()
        var written = 0L
        val entries = ArrayList<EntryMeta>(sources.size)
        val zip = ZipOutputStream(BufferedOutputStream(out, CHUNK))
        try {
            sources.forEachIndexed { index, source ->
                if (isCancelled()) throw BackupCancelledException()
                val digest = MessageDigest.getInstance("MD5")
                var entryBytes = 0L
                zip.putNextEntry(ZipEntry(imgName(source.partition)))
                val input = try {
                    source.open()
                } catch (t: Throwable) {
                    throw BackupException(
                        BackupFailure.ReadFailed,
                        "打不开分区 " + source.devicePath + "：" + (t.message ?: t.javaClass.simpleName),
                    )
                }
                input.use { stream ->
                    val buffer = ByteArray(CHUNK)
                    while (true) {
                        if (isCancelled()) throw BackupCancelledException()
                        val read = try {
                            stream.read(buffer)
                        } catch (t: IOException) {
                            throw BackupException(
                                BackupFailure.ReadFailed,
                                "读取分区 " + source.devicePath + " 失败：" + (t.message ?: "io error"),
                            )
                        }
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        try {
                            zip.write(buffer, 0, read)
                        } catch (t: IOException) {
                            throw BackupException(
                                BackupFailure.WriteFailed,
                                "写入压缩包失败：" + (t.message ?: "io error"),
                            )
                        }
                        entryBytes += read
                        written += read
                        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                        onProgress(
                            BackupProgress(
                                partition = source.partition,
                                partitionIndex = index + 1,
                                partitionCount = sources.size,
                                bytesRead = written,
                                totalBytes = totalBytes,
                                bytesPerSecond = if (elapsedMs > 0) written * 1000L / elapsedMs else 0L,
                            ),
                        )
                    }
                }
                zip.closeEntry()
                entries += EntryMeta(
                    partition = source.partition,
                    file = imgName(source.partition),
                    bytes = entryBytes,
                    md5 = digest.digest().toHex(),
                    devicePath = source.devicePath,
                )
            }
            // manifest 必须在所有 img 之后写：每个条目的字节数与 md5 这时才知道
            zip.putNextEntry(ZipEntry(MANIFEST_NAME))
            zip.write(buildManifestJson(meta, entries).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(README_NAME))
            zip.write(buildReadme(meta, entries).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
            zip.flush()
        } finally {
            // 取消 / 失败时也要把底层流关掉：root 管道下这是给 cat 的 EOF，
            // 文件写入下这是让调用方能安全删除半成品。
            runCatching { zip.close() }
        }
        return entries
    }

    /** manifest.json 的内容（字段齐全，纯手写 JSON，不依赖 org.json —— 纯 JVM 测试里也能跑）。 */
    fun buildManifestJson(meta: ManifestMeta, entries: List<EntryMeta>): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"schema\": ").append(MANIFEST_SCHEMA).append(",\n")
        sb.append("  \"app\": {\n")
        sb.append("    \"name\": \"Devices Tool\",\n")
        sb.append("    \"package\": \"com.machrui.devicestool\",\n")
        sb.append("    \"version\": ").append(jsonString(meta.appVersion)).append('\n')
        sb.append("  },\n")
        sb.append("  \"device\": {\n")
        sb.append("    \"codename\": ").append(jsonString(meta.deviceCodename)).append(",\n")
        sb.append("    \"model\": ").append(jsonString(meta.deviceModel)).append(",\n")
        sb.append("    \"androidVersion\": ").append(jsonString(meta.androidVersion)).append(",\n")
        sb.append("    \"sdkInt\": ").append(meta.sdkInt).append(",\n")
        sb.append("    \"buildFingerprint\": ").append(jsonString(meta.buildFingerprint)).append('\n')
        sb.append("  },\n")
        sb.append("  \"backupTime\": ").append(jsonString(meta.backupTimeIso)).append(",\n")
        sb.append("  \"format\": \"zip/raw-partition-images\",\n")
        // 中文说明字段（key 保持英文，值中文化）：manifest.json 是给人和脚本一起看的
        sb.append("  \"note\": \"原始分区镜像备份：每个 .img 应写回同名分区，步骤与校验方法见 README.txt\",\n")
        sb.append("  \"totalBytes\": ").append(entries.sumOf { it.bytes }).append(",\n")
        sb.append("  \"partitions\": [\n")
        entries.forEachIndexed { index, entry ->
            sb.append("    {\n")
            sb.append("      \"name\": ").append(jsonString(entry.partition)).append(",\n")
            sb.append("      \"file\": ").append(jsonString(entry.file)).append(",\n")
            sb.append("      \"bytes\": ").append(entry.bytes).append(",\n")
            sb.append("      \"md5\": ").append(jsonString(entry.md5)).append(",\n")
            sb.append("      \"source\": ").append(jsonString(entry.devicePath)).append('\n')
            sb.append("    }")
            if (index != entries.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    /**
     * README.txt：**全中文**说明——这是什么、怎么写回去、每个分区的块设备路径与 MD5、
     * 怎么校验、备份时间与设备信息，以及「写错分区可能开不了机」的警告。
     *
     * @param meta 备份时间与设备信息（与 manifest.json 同源）
     * @param entries 每个分区的文件名 / 字节数 / MD5 / 来源块设备路径
     */
    fun buildReadme(meta: ManifestMeta, entries: List<EntryMeta>): String = buildString {
        appendLine("Devices Tool · 分区备份（原始分区镜像）")
        appendLine("============================================================")
        appendLine()
        appendLine("这是从本机分区逐字节读取出来的**原始镜像**：没有转换、没有修改、没有重新打包，")
        appendLine("每个 .img 都与设备上那块分区的内容完全一致。需要时可以按下面的方式写回对应分区。")
        appendLine()
        appendLine("写回方式：")
        appendLine("  1) 本应用：「分区刷写/备份」页 →「刷写」→ 选择目标分区与 .img →「开始刷写」")
        appendLine("  2) fastboot：fastboot flash <分区> <分区>.img（目标机需进入 bootloader 模式）")
        appendLine("  3) root shell：dd if=<分区>.img of=/dev/block/by-name/<分区> bs=1M")
        appendLine()
        appendLine("备份时间：" + meta.backupTimeIso)
        appendLine("设备信息：" + meta.deviceModel + "（代号 " + meta.deviceCodename + "）")
        appendLine("            Android " + meta.androidVersion + "（SDK " + meta.sdkInt + "）")
        appendLine("            构建指纹 " + meta.buildFingerprint)
        appendLine("应用版本：" + meta.appVersion)
        appendLine()
        appendLine("分区清单（文件名 → 块设备路径 / 字节数 / MD5）：")
        entries.forEach { entry ->
            appendLine("  " + entry.file)
            appendLine("      块设备：" + entry.devicePath)
            appendLine("      大小：" + entry.bytes + " 字节（" + formatBytes(entry.bytes) + "）")
            appendLine("      MD5：" + entry.md5)
        }
        appendLine("  manifest.json")
        appendLine("      机器可读的同一份信息（设备信息、每个镜像的字节数与 MD5）")
        appendLine("  README.txt")
        appendLine("      本说明文件")
        appendLine()
        appendLine("校验 MD5（与上面列出的值对比，不一致说明镜像损坏或备份不完整）：")
        appendLine("  Linux / macOS：md5sum <分区>.img")
        appendLine("  Windows：      certutil -hashfile <分区>.img MD5")
        appendLine("  Android / Termux：md5sum /sdcard/DevicesTool/Backups/<分区>.img")
        appendLine()
        appendLine("警告：")
        appendLine("  - 写回错误的分区、或把别机型的镜像写进本机，都可能导致设备无法开机；")
        appendLine("  - 刷写前请确认分区名与镜像一一对应，并保证电量充足、重要数据已另行备份。")
    }

    /**
     * 删除半成品（取消 / 失败后调用）。
     *
     * @return true 表示文件确实不在了（本来就是干净的也算成功）
     */
    fun discardPartial(file: File): Boolean {
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        return deleted || !file.exists()
    }

    /**
     * 从 /proc/partitions 的内容里取某个分区的字节数（blockdev 不可用时的退路）。
     *
     * 行格式：major minor #blocks name，#blocks 单位是 1024 字节。同名分区取最大的一行。
     */
    fun parseProcPartitions(text: String, partition: String): Long? {
        var best: Long? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 4) continue
            if (parts[0] == "major") continue
            val blocks = parts[2].toLongOrNull() ?: continue
            if (parts[3] != partition) continue
            val bytes = blocks * 1024L
            val previous = best
            if (previous == null || bytes > previous) best = bytes
        }
        return best
    }

    /** ISO 8601 时间（带时区偏移），例如 2025-01-02T03:04:05+08:00 */
    fun iso8601(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        format.timeZone = zone
        val offsetMs = zone.getOffset(nowMs)
        val totalMinutes = offsetMs / 60_000
        val sign = if (totalMinutes < 0) '-' else '+'
        val abs = if (totalMinutes < 0) -totalMinutes else totalMinutes
        val hh = (abs / 60).toString().padStart(2, '0')
        val mm = (abs % 60).toString().padStart(2, '0')
        return format.format(Date(nowMs)) + sign + hh + ":" + mm
    }

    /** 人类可读大小（1024 进制），用于「已写入 12.3 MB」这类文案。 */
    fun formatBytes(bytes: Long): String = when {
        // 0 在备份链路里的语义是「未知」（blockdev / proc 都读不到），显示成 0 B 会误导
        bytes <= 0L -> "—"
        bytes < 1024L -> bytes.toString() + " B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    /** 人类可读速率，用于「12.3 MB/s」。 */
    fun formatRate(bytesPerSecond: Long): String =
        if (bytesPerSecond <= 0L) "—" else formatBytes(bytesPerSecond) + "/s"

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (byte in this) out.append(String.format(Locale.US, "%02x", byte.toInt() and 0xFF))
        return out.toString()
    }

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append(String.format(Locale.US, "\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}

/**
 * 分区备份执行器：**读 / 打包 / 落盘**三条链路的 Android 侧编排。
 *
 *  1. 读：su -c "dd if=/dev/block/by-name/<name> bs=1M 2>/dev/null" 拿输入流，
 *     大小先问 blockdev --getsize64，失败退回 /proc/partitions，再失败按未知处理；
 *  2. 打包：[PartitionBackupArchive.write] 边读边写 [ZipOutputStream]，同时算每个条目的 MD5；
 *  3. 落盘：优先走 root 管道 su -c "cat > /sdcard/DevicesTool/Backups/xxx.zip"（分区存储 / SAF
 *     都不参与，root 想写哪就写哪）；root 管道不可用（无 root / SELinux 拦住）时回退到
 *     context.getExternalFilesDir("backups")，并把回退原因一起返回给 UI。
 */
class PartitionBackup(private val context: Context) {

    @Volatile
    private var cancelled = false

    /** 当前正在读的分区进程（取消时 destroy）。 */
    @Volatile
    private var readProcess: Process? = null

    /** 当前 root 管道写入进程（取消时 destroy）。 */
    @Volatile
    private var sinkProcess: Process? = null

    /** 最近一次备份的展示路径（取消后删半成品要用）。 */
    @Volatile
    private var pendingPath: String? = null

    /** 用户取消：置标志 + 直接干掉两个进程（dd 与 cat）。 */
    fun cancel() {
        cancelled = true
        runCatching { readProcess?.destroyForcibly() }
        runCatching { sinkProcess?.destroyForcibly() }
    }

    /** 读分区字节数；读不到返回 0（UI 据此把进度条切成不定长）。 */
    fun partitionSize(partition: String): Long {
        if (!PartitionBackupArchive.isValidPartitionName(partition)) return 0L
        val path = PARTITION_DIR + partition
        val direct = exec("blockdev --getsize64 " + shellQuote(path), 15_000L)
        if (direct.first == 0) {
            direct.second.trim().toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        val table = exec("cat /proc/partitions", 15_000L)
        if (table.first == 0) {
            PartitionBackupArchive.parseProcPartitions(table.second, partition)?.let { return it }
        }
        return 0L
    }

    /** 是否有 root（备份前置条件）。 */
    fun hasRoot(): Boolean {
        val result = exec("id -u", 8_000L)
        return result.first == 0 && result.second.trim() == "0"
    }

    /**
     * 执行一次备份（阻塞，必须在 IO 线程调用）。
     *
     * @param partitions 选中的分区名（顺序即 zip 里条目的顺序）
     * @param onProgress 逐块进度回调
     * @param onLog 过程日志（写进页面日志面板）
     * @return 成功后的文件信息（含实际保存路径与回退原因）
     * @throws BackupException 失败（带分类）
     * @throws BackupCancelledException 用户取消（调用方负责删半成品）
     */
    fun run(
        partitions: List<String>,
        onProgress: (BackupProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): BackupResult {
        cancelled = false
        val requested = partitions.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (requested.isEmpty()) {
            throw BackupException(BackupFailure.NoPartitions, "没有选择任何分区")
        }
        for (name in requested) {
            if (!PartitionBackupArchive.isValidPartitionName(name)) {
                throw BackupException(BackupFailure.InvalidName, "分区名非法：" + name)
            }
        }
        if (!hasRoot()) {
            throw BackupException(BackupFailure.NoRoot, "没有 root 权限，读不到 /dev/block/by-name")
        }

        val nowMs = System.currentTimeMillis()
        val fileName = PartitionBackupArchive.fileName(nowMs)
        val sources = requested.map { partition ->
            val size = partitionSize(partition)
            onLog(
                "[backup] " + partition + " -> " + PARTITION_DIR + partition + " (" +
                    PartitionBackupArchive.formatBytes(size) + (if (size <= 0L) ", 大小未知" else "") + ")",
            )
            PartitionBackupArchive.Source(
                partition = partition,
                devicePath = PARTITION_DIR + partition,
                sizeBytes = size,
                open = { openPartition(partition) },
            )
        }
        val meta = PartitionBackupArchive.ManifestMeta(
            appVersion = appVersion(),
            deviceCodename = Build.DEVICE.orEmpty(),
            deviceModel = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            backupTimeIso = PartitionBackupArchive.iso8601(nowMs),
            sdkInt = Build.VERSION.SDK_INT,
        )

        // —— 1) 先试 root 管道：能写 /sdcard/DevicesTool/Backups 就直接写在那儿 ——
        val rootDirOk = canWriteViaRoot()
        if (rootDirOk) {
            onLog("[backup] 目标目录可写：" + PartitionBackupArchive.SDCARD_DIR)
            val rootPath = PartitionBackupArchive.SDCARD_DIR + "/" + fileName
            pendingPath = rootPath
            val pipe = try {
                openRootPipe(rootPath)
            } catch (t: Throwable) {
                null
            }
            if (pipe != null) {
                try {
                    val entries = PartitionBackupArchive.write(
                        out = pipe.stream,
                        sources = sources,
                        meta = meta,
                        onProgress = onProgress,
                        isCancelled = { cancelled },
                    )
                    closeStreamQuietly(pipe.stream)
                    val exit = waitFor(pipe.process, 60_000L)
                    if (exit == 0) {
                        onLog("[backup] 已写入 " + rootPath)
                        AppLog.info(TAG, "backup written via root pipe: " + rootPath)
                        return BackupResult(
                            file = File(rootPath),
                            displayPath = rootPath,
                            sizeBytes = runCatching { File(rootPath).length() }.getOrDefault(0L),
                            fallbackReason = null,
                            entries = entries,
                        )
                    }
                    onLog("[backup] root 管道退出码 " + exit + "，回退到应用外部目录")
                } catch (e: BackupCancelledException) {
                    runCatching { pipe.process.destroyForcibly() }
                    deleteViaRoot(rootPath)
                    throw e
                } catch (e: BackupException) {
                    runCatching { pipe.process.destroyForcibly() }
                    deleteViaRoot(rootPath)
                    if (e.failure == BackupFailure.ReadFailed) throw e
                    onLog("[backup] root 管道写入失败：" + (e.message ?: "") + "，回退到应用外部目录")
                } catch (t: Throwable) {
                    runCatching { pipe.process.destroyForcibly() }
                    deleteViaRoot(rootPath)
                    onLog("[backup] root 管道异常：" + (t.message ?: t.javaClass.simpleName) + "，回退到应用外部目录")
                }
            }
        } else {
            onLog("[backup] " + PartitionBackupArchive.SDCARD_DIR + " 不可写（无 root 或被 SELinux 拦住）")
        }

        // —— 2) 回退：应用外部目录（getExternalFilesDir 不需要任何权限，卸载即清理） ——
        val fallbackReason = if (rootDirOk) {
            "root 写入 /sdcard 失败，已改存应用外部目录"
        } else {
            "无法用 root 写入 /sdcard/DevicesTool/Backups，已改存应用外部目录"
        }
        val dir = context.getExternalFilesDir("backups") ?: File(context.filesDir, "backups")
        if (!dir.exists() && !dir.mkdirs()) {
            throw BackupException(BackupFailure.WriteFailed, "无法创建目录：" + dir.absolutePath)
        }
        val file = File(dir, fileName)
        pendingPath = file.absolutePath
        onLog("[backup] 回退保存到 " + file.absolutePath + "（" + fallbackReason + "）")
        val entries = try {
            file.outputStream().use { out ->
                PartitionBackupArchive.write(
                    out = out,
                    sources = sources,
                    meta = meta,
                    onProgress = onProgress,
                    isCancelled = { cancelled },
                )
            }
        } catch (e: BackupCancelledException) {
            PartitionBackupArchive.discardPartial(file)
            throw e
        } catch (e: BackupException) {
            PartitionBackupArchive.discardPartial(file)
            throw e
        } catch (t: Throwable) {
            PartitionBackupArchive.discardPartial(file)
            throw BackupException(BackupFailure.WriteFailed, "写入失败：" + (t.message ?: t.javaClass.simpleName))
        }
        AppLog.info(TAG, "backup written (fallback): " + file.absolutePath + " bytes=" + file.length())
        return BackupResult(
            file = file,
            displayPath = file.absolutePath,
            sizeBytes = file.length(),
            fallbackReason = fallbackReason,
            entries = entries,
        )
    }

    /** 取消后清理最近一次备份的半成品；返回 true 表示已经清理干净。 */
    fun cleanupPending(): Boolean {
        val path = pendingPath ?: return true
        pendingPath = null
        return if (path.startsWith(PartitionBackupArchive.SDCARD_DIR)) {
            deleteViaRoot(path)
        } else {
            PartitionBackupArchive.discardPartial(File(path))
        }
    }

    /** 打开分区读取流：dd 的输出直接当输入流用，**不落盘**。 */
    private fun openPartition(partition: String): InputStream {
        val path = PARTITION_DIR + partition
        val command = "dd if=" + shellQuote(path) + " bs=1M 2>/dev/null"
        AppLog.debug(TAG, "backup read: " + command)
        val process = ProcessBuilder("su", "-c", command).start()
        readProcess = process
        return ProcessInputStream(process)
    }

    /** dd 进程的输出流：close 时等进程退出，非 0 退出码转成 IOException（→ ReadFailed）。 */
    private class ProcessInputStream(private val process: Process) : FilterInputStream(process.inputStream) {

        override fun close() {
            val finished = runCatching { process.waitFor(30, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!finished) runCatching { process.destroyForcibly() }
            runCatching { super.close() }
            val exit = runCatching { process.exitValue() }.getOrDefault(-1)
            if (exit != 0) throw IOException("dd exit " + exit)
        }
    }

    /** root 管道写入句柄。 */
    private class RootPipe(val process: Process, val stream: OutputStream)

    /** 打开 root 管道写入：su -c "cat > <path>"，把 zip 字节喂给它的 stdin。 */
    private fun openRootPipe(path: String): RootPipe {
        val process = ProcessBuilder("su", "-c", "cat > " + shellQuote(path)).start()
        sinkProcess = process
        return RootPipe(process, process.outputStream)
    }

    /** 目标目录可写吗：mkdir + touch + rm 三步都成功才算（root 是否真的能写 sdcard）。 */
    private fun canWriteViaRoot(): Boolean {
        val dir = PartitionBackupArchive.SDCARD_DIR
        val probe = dir + "/.devicestool-probe"
        val command = "mkdir -p " + shellQuote(dir) +
            " && touch " + shellQuote(probe) +
            " && rm -f " + shellQuote(probe)
        val result = exec(command, 20_000L)
        return result.first == 0
    }

    /** root 删除单个文件（半成品清理）。 */
    private fun deleteViaRoot(path: String): Boolean {
        val result = exec("rm -f " + shellQuote(path), 20_000L)
        return result.first == 0
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty()

    private fun waitFor(process: Process, timeoutMs: Long): Int {
        val finished = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            return -1
        }
        return runCatching { process.exitValue() }.getOrDefault(-1)
    }

    private fun closeStreamQuietly(stream: OutputStream) {
        // 关闭 cat 的 stdin：这是给它的 EOF（ZipOutputStream 关完之后还会走到这里）
        runCatching { stream.flush() }
        runCatching { stream.close() }
    }

    /** 以 root 执行命令并收集输出；返回 (exitCode, 输出)。 */
    private fun exec(command: String, timeoutMs: Long): Pair<Int, String> {
        val process = try {
            ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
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
        val finished = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            runCatching { sink.join(500) }
            return -1 to (synchronized(output) { output.toString() } + "\n(su: 超时未返回)")
        }
        runCatching { sink.join(500) }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        return exit to synchronized(output) { output.toString() }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        /** 设备上分区符号链接所在目录。 */
        const val PARTITION_DIR = "/dev/block/by-name/"
    }
}
