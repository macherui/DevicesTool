package com.machrui.devicestool.flash

import java.io.File
import java.util.Locale

/**
 * 刷机脚本（flash_auto.sh）的**纯 JVM 核心**：扫描镜像、按目标机分区表生成脚本、文件名与槽位解析。
 *
 * 这一层刻意不碰任何 Android API（只用 [File] 与字符串），所以能在纯 JVM 单测里直接跑
 * （见 FlashScriptTest）。SAF 目录授权、脚本落盘与执行在 [FlashScriptRunner] / FlashingViewModel 里。
 *
 * 生成的脚本带 `# DevicesTool:line-mode` 标记：Devices Tool 执行这种脚本时**逐行分派**
 * （`fastboot ...` 行走内置 USB fastboot 客户端，其它行走 root shell），
 * 因此 C-to-C 场景下即使目标机没有 fastboot 二进制也能刷。
 */
object FlashScript {

    /** 生成的文件名（固定名，方便用户重复生成时覆盖旧的）。 */
    const val FILE_NAME: String = "flash_auto.sh"

    /** 本机分区的块设备目录。 */
    const val BY_NAME_DIR: String = "/dev/block/by-name"

    /** dd 的块大小。 */
    const val DD_BS: String = "1M"

    /** 生成脚本的首行标记：有它才按「逐行分派」执行（没有则整份交给 root shell）。 */
    const val LINE_MODE_MARKER: String = "# DevicesTool:line-mode"

    /** mi_ 前缀：小米私有的镜像（modem / 校准数据等），不在「一键刷机」范围内。 */
    const val MI_PREFIX: String = "mi_"

    /** 生成脚本的文件名。 */
    fun scriptFileName(): String = FILE_NAME

    /** 是否是镜像文件（扩展名 .img，大小写不敏感）。 */
    fun isImageName(fileName: String): Boolean = fileName.endsWith(".img", ignoreCase = true)

    /**
     * 槽位解析：`boot_a` → `a`、`boot_b` → `b`，其余（含 `init_boot` 这种自带下划线的名字）→ null。
     *
     * 只认**最后一个** `_a` / `_b` 后缀，且后缀前必须还有名字。
     */
    fun parseSlot(partition: String): String? {
        if (partition.length < 3) return null
        if (!partition.endsWith("_a") && !partition.endsWith("_b")) return null
        return partition.substring(partition.length - 1)
    }

    /** 去掉 `.img` 后缀（大小写不敏感），得到镜像的主名。 */
    fun stemImageName(fileName: String): String =
        if (isImageName(fileName)) fileName.substring(0, fileName.length - 4) else fileName

    /** 去掉槽位后缀：`boot_a` → `boot`（没有槽位后缀时原样返回）。 */
    fun stripSlot(partition: String): String =
        parseSlot(partition)?.let { partition.substring(0, partition.length - 2) } ?: partition

    /** 是否是 mi_ 开头的镜像（大小写不敏感）。 */
    fun isMiImage(fileName: String): Boolean =
        stemImageName(fileName).startsWith(MI_PREFIX, ignoreCase = true)

    /**
     * SAF 目录 ID → 文件系统路径。
     *
     * `primary:Download/flash` → `/storage/emulated/0/Download/flash`；
     * 其它卷 `1234-ABCD:flash` → `/storage/1234-ABCD/flash`。
     * 解析不了（云盘 / 无卷 ID）返回 null —— 调用方据此提示用户把镜像放到主存储。
     */
    fun safDocumentIdToPath(documentId: String): String? {
        val index = documentId.indexOf(':')
        if (index <= 0) return null
        val volume = documentId.substring(0, index)
        val relative = documentId.substring(index + 1).trim('/')
        val root = when {
            volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
            volume.isEmpty() -> return null
            else -> "/storage/" + volume
        }
        return if (relative.isEmpty()) root else root + "/" + relative
    }

    /**
     * 扫描一批文件名，按**目标机分区表**挑出可写入的镜像。
     *
     * 规则（与界面上的选项一致）：
     *  - 只认 `.img`（大小写不敏感），其余算「非镜像」；
     *  - 跳过 `mi_` 开头的镜像（[skipMi] 默认开，关掉时一并列出，由生成阶段再过滤）；
     *  - 文件名匹配 `<partition>.img` 或 `<partition>_a.img` / `<partition>_b.img`；
     *  - 分区名不在 [partitionTable] 里的**直接丢弃**（写错分区比不刷更危险）；
     *  - 同一个「分区 + 槽位」出现多次时只保留第一个。
     *
     * @param names 目录里的文件名（不含路径）
     * @param partitionTable 目标机分区名（本机读出来的列表，或 `fastboot getvar all` 解析结果）
     */
    fun scanReport(
        names: List<String>,
        partitionTable: List<String>,
        skipMi: Boolean = true,
    ): ScanReport {
        val table = partitionTable.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        val entries = ArrayList<ImgEntry>(names.size)
        val seen = HashSet<String>()
        var ignoredMi = 0
        var ignoredUnknown = 0
        var ignoredNotImage = 0
        for (raw in names.sorted()) {
            val name = raw.trim()
            if (name.isEmpty()) continue
            if (!isImageName(name)) {
                ignoredNotImage++
                continue
            }
            val stem = stemImageName(name)
            if (isMiImage(name)) {
                ignoredMi++
                if (skipMi) continue
            }
            val slot = parseSlot(stem)
            val base = if (slot != null) stem.substring(0, stem.length - 2) else stem
            val partition = base.lowercase(Locale.US)
            if (partition.isEmpty() || partition !in table) {
                ignoredUnknown++
                continue
            }
            val key = if (slot == null) partition else partition + "_" + slot
            if (!seen.add(key)) continue
            entries += ImgEntry(
                fileName = name,
                partition = partition,
                slot = slot,
                path = name,
            )
        }
        return ScanReport(
            entries = entries,
            ignoredMi = ignoredMi,
            ignoredUnknown = ignoredUnknown,
            ignoredNotImage = ignoredNotImage,
        )
    }

    /** 扫描结果里的镜像列表（[scanReport] 的便捷版）。 */
    fun scanImages(
        names: List<String>,
        partitionTable: List<String>,
        skipMi: Boolean = true,
    ): List<ImgEntry> = scanReport(names, partitionTable, skipMi).entries

    /**
     * 扫描一个真实目录（纯 JVM 用；Android 侧走 SAF 的名字列表）。
     *
     * 目录读不到时返回空列表（不抛异常：用户选错目录不该崩）。
     */
    fun scanImages(
        dir: File,
        partitionTable: List<String>,
        skipMi: Boolean = true,
    ): List<ImgEntry> {
        val names = runCatching { dir.listFiles()?.filter { it.isFile }?.map { it.name } }.getOrNull()
            ?: return emptyList()
        // 纯 JVM 目录扫描也要带绝对路径：生成的 dd 命令行里必须是 shell 能打开的路径
        return withBasePath(scanImages(names, partitionTable, skipMi), dir.absolutePath)
    }

    /** 把 [scanReport] 的条目补上真实路径（SAF 解析出来的目录路径 + 文件名）。 */
    fun withBasePath(entries: List<ImgEntry>, basePath: String?): List<ImgEntry> {
        if (basePath.isNullOrBlank()) return entries
        val prefix = basePath.trimEnd('/')
        return entries.map { it.copy(path = prefix + "/" + it.fileName) }
    }

    /**
     * 生成 `flash_auto.sh`。
     *
     * @param images [scanReport] 的结果（已经丢掉不认识的镜像）
     * @param partitionTable 目标机分区表（生成时再校验一次，防止调用方传错）
     * @param options 跳过 mi_ / 清数据 / 切换槽位 / 重启 / 目标（本机 dd 或 fastboot）
     */
    fun buildScript(
        images: List<ImgEntry>,
        partitionTable: List<String>,
        options: ScriptOptions,
    ): String {
        val table = partitionTable.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        val commands = ArrayList<String>()
        var skippedMi = 0
        var skippedUnknown = 0
        var skippedSlot = 0
        for (entry in images) {
            if (options.skipMiImages && isMiImage(entry.fileName)) {
                skippedMi++
                continue
            }
            if (table.isNotEmpty() && entry.partition !in table) {
                skippedUnknown++
                continue
            }
            if (options.slot != null && entry.slot != null && entry.slot != options.slot) {
                skippedSlot++
                continue
            }
            val target = targetPartition(entry, options)
            commands += when (options.target) {
                ScriptTarget.LOCAL ->
                    "dd if=" + shellQuote(entry.path) + " of=" + shellQuote(BY_NAME_DIR + "/" + target) +
                        " bs=" + DD_BS

                ScriptTarget.FASTBOOT ->
                    "fastboot flash " + target + " " + shellQuote(entry.path)
            }
            commands += echoLine("==> " + describe(entry, target))
        }

        val sb = StringBuilder()
        sb.append("#!/system/bin/sh").append('\n')
        sb.append("# ==============================================================").append('\n')
        sb.append("# Devices Tool · 自动刷机脚本（").append(FILE_NAME).append("）").append('\n')
        sb.append("# 由「USB 线刷 → 生成刷机脚本」按目标机分区表自动生成，请逐行核对再执行。").append('\n')
        sb.append("# 执行方式：本页「选择刷机脚本」选中本文件后点「执行脚本」，或 root shell：sh ").append(FILE_NAME).append('\n')
        sb.append("# 目标：").append(targetLabel(options.target)).append('\n')
        sb.append("# 选项：").append(optionsSummary(options)).append('\n')
        sb.append("# 统计：可写入 ").append(commands.count { !it.startsWith("echo ") })
            .append(" 条命令，跳过 mi_ ").append(skippedMi)
            .append(" / 未知分区 ").append(skippedUnknown)
            .append(" / 槽位不符 ").append(skippedSlot).append('\n')
        sb.append("# 警告：写错分区可能导致无法开机；镜像来源不明时不要执行。").append('\n')
        sb.append("# ==============================================================").append('\n')
        sb.append(LINE_MODE_MARKER).append('\n')
        if (options.target == ScriptTarget.LOCAL) {
            sb.append("[ \"$(id -u)\" = \"0\" ] || { echo \"需要 root：请用 su 执行本脚本\"; exit 1; }").append('\n')
        } else {
            sb.append("command -v fastboot >/dev/null 2>&1 || echo \"提示：没有 fastboot 命令，Devices Tool 会改用内置 USB 客户端\"").append('\n')
        }
        sb.append('\n')
        if (commands.isEmpty()) {
            sb.append("echo \"没有可写入的镜像：请确认镜像文件名与目标机分区名一致\"").append('\n')
        } else {
            commands.forEach { sb.append(it).append('\n') }
        }
        if (options.eraseData) {
            sb.append('\n')
            sb.append(echoLine("==> 清数据（格式化 userdata）")).append('\n')
            sb.append(
                when (options.target) {
                    ScriptTarget.LOCAL -> "mkfs.ext4 -F " + shellQuote(BY_NAME_DIR + "/userdata")
                    ScriptTarget.FASTBOOT -> "fastboot -w"
                },
            ).append('\n')
        }
        val slot = options.slot
        if (slot != null) {
            sb.append('\n')
            sb.append(echoLine("==> 切换槽位到 " + slot)).append('\n')
            sb.append(
                when (options.target) {
                    ScriptTarget.LOCAL -> "bootctl set-active-boot-slot " + slot
                    ScriptTarget.FASTBOOT -> "fastboot --set-active=" + slot
                },
            ).append('\n')
        }
        if (options.reboot) {
            sb.append('\n')
            sb.append(echoLine("==> 重启")).append('\n')
            sb.append(
                when (options.target) {
                    ScriptTarget.LOCAL -> "reboot"
                    ScriptTarget.FASTBOOT -> "fastboot reboot"
                },
            ).append('\n')
        }
        sb.append('\n')
        sb.append(echoLine("==> 全部完成")).append('\n')
        return sb.toString()
    }

    /** 某个镜像最终写到的分区名（考虑槽位选项与文件名自带的槽位后缀）。 */
    fun targetPartition(entry: ImgEntry, options: ScriptOptions): String {
        val slot = options.slot ?: entry.slot
        return if (slot == null) entry.partition else entry.partition + "_" + slot
    }

    /** 脚本是否是 Devices Tool 生成的（逐行分派执行）。 */
    fun isLineModeScript(script: String): Boolean =
        script.lineSequence().take(40).any { it.trim() == LINE_MODE_MARKER }

    /** 逐行执行时要跳过的行：空行 / 注释 / shebang。 */
    fun isExecutableLine(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed.isNotEmpty() && !trimmed.startsWith("#")
    }

    /** 解析 `fastboot getvar all` 的分区表（`partition-size:boot:...` / `partition-type:boot:...`）。 */
    fun parsePartitionTable(getVarAll: String): List<String> {
        val names = LinkedHashSet<String>()
        for (raw in getVarAll.lineSequence()) {
            // 真机返回的行都带 "(bootloader) " 前缀，先剥掉再匹配
            val line = raw.trim().removePrefix("(bootloader) ").trim()
            if (!line.startsWith("partition-size:") && !line.startsWith("partition-type:")) continue
            val rest = line.substringAfter(':')
            val name = rest.substringBefore(':').trim()
            if (name.isNotEmpty()) names += name
        }
        return names.toList()
    }

    /** 扫描日志行（界面日志面板 / 单测共用；格式固定，便于 grep）。 */
    fun formatScanLog(source: String, report: ScanReport): String {
        val label = if (source.isBlank()) "目录" else source
        return "[flashscript] 扫描 " + label + "：" + report.total + " 个可写入镜像" +
            "（mi_ " + report.ignoredMi + " / 未知分区 " + report.ignoredUnknown +
            " / 非镜像 " + report.ignoredNotImage + " 已忽略）"
    }

    /** 生成日志行：保存路径 + 行数 + 目标。 */
    fun formatGenerateLog(path: String, script: String, options: ScriptOptions): String =
        "[flashscript] 生成 " + FILE_NAME + " → " + path +
            "（" + script.lines().size + " 行，目标=" + targetLabel(options.target) + "，" + optionsSummary(options) + "）"

    /** 执行日志行：开始执行的脚本。 */
    fun formatRunLog(name: String, lineCount: Int): String =
        "[flashscript] 执行 " + name + "（" + lineCount + " 行，逐行回显）"

    /** 目标的中文名（脚本注释 / 日志共用）。 */
    fun targetLabel(target: ScriptTarget): String = when (target) {
        ScriptTarget.LOCAL -> "本机（root dd）"
        ScriptTarget.FASTBOOT -> "另一台机（fastboot）"
    }

    /** 选项摘要（脚本注释 / 日志共用）。 */
    fun optionsSummary(options: ScriptOptions): String =
        "跳过 mi_=" + onOff(options.skipMiImages) +
            "｜清数据=" + onOff(options.eraseData) +
            "｜切换槽位=" + (options.slot ?: "无") +
            "｜重启=" + onOff(options.reboot)

    private fun onOff(value: Boolean): String = if (value) "开" else "关"

    private fun describe(entry: ImgEntry, target: String): String =
        "刷写 " + target + " ← " + entry.fileName + "（" + entry.path + "）"

    /** shell 单引号转义：路径里可能有空格 / 引号。 */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** echo 一行（统一用双引号，内容里的双引号做转义）。 */
    private fun echoLine(text: String): String =
        "echo \"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/** 脚本目标：本机 root dd，或通过 fastboot 的另一台机。 */
enum class ScriptTarget {
    /** 本机（当前运行 Devices Tool 的这台）：su + dd 写 /dev/block/by-name。 */
    LOCAL,

    /** 通过 USB 连着的另一台机：脚本走 fastboot 子命令。 */
    FASTBOOT,
}

/** 扫描到的一个镜像：文件名、所在路径、目标分区、槽位。 */
data class ImgEntry(
    val fileName: String,
    val partition: String,
    val slot: String?,
    /** 文件系统路径（SAF 解析出来的绝对路径；解析不了时退化为文件名）。 */
    val path: String,
)

/** 扫描统计：日志里要说明「为什么某些文件没被写入」。 */
data class ScanReport(
    val entries: List<ImgEntry> = emptyList(),
    val ignoredMi: Int = 0,
    val ignoredUnknown: Int = 0,
    val ignoredNotImage: Int = 0,
) {
    /** 可写入的镜像数量。 */
    val total: Int get() = entries.size
}

/**
 * 生成选项。
 *
 * @param skipMiImages 跳过 mi_ 开头的镜像（默认开）
 * @param eraseData 刷完清数据（格式化 userdata / fastboot -w，默认关）
 * @param slot 切换槽位（null = 不切；"a" / "b"）
 * @param reboot 刷完重启（默认关）
 * @param target 脚本目标（本机 dd / fastboot 另一台机）
 */
data class ScriptOptions(
    val skipMiImages: Boolean = true,
    val eraseData: Boolean = false,
    val slot: String? = null,
    val reboot: Boolean = false,
    val target: ScriptTarget = ScriptTarget.LOCAL,
)

/**
 * 「刷机脚本」区块的状态（USB 线刷页 → 刷机脚本 / 生成刷机脚本）。
 *
 * 与 [BackupUiState] 同一个思路：状态全是纯数据，界面只读不算，
 * 因此截图测试可以直接把「扫到 12 个镜像」「已生成到 /sdcard/…」喂进来。
 */
data class FlashScriptUiState(
    /** 已选脚本的文件名（用户选的 .sh，或刚生成的 flash_auto.sh）。 */
    val scriptName: String? = null,
    /** 脚本正文（逐行分派 / 整份 root shell 二选一，见 [FlashScript.isLineModeScript]）。 */
    val scriptText: String? = null,
    /** 已选镜像目录的展示名。 */
    val directoryName: String? = null,
    /** 目录里匹配上目标机分区的镜像（含被选项过滤的 mi_）。 */
    val images: List<ImgEntry> = emptyList(),
    /** 生成选项（跳过 mi_ / 清数据 / 切换槽位 / 重启 / 目标）。 */
    val options: ScriptOptions = ScriptOptions(),
    /** 正在生成脚本。 */
    val generating: Boolean = false,
    /** 正在执行脚本。 */
    val running: Boolean = false,
    /** 上次生成脚本的保存路径（展示给用户，也用于「执行刚生成的脚本」）。 */
    val generatedPath: String? = null,
    /** 脚本日志（生成与执行的输出，逐行追加）。 */
    val log: String = "",
) {
    /** 真正会被写进脚本的镜像数量（开启「跳过 mi_」时不算 mi_ 镜像）。 */
    val writableCount: Int
        get() = if (options.skipMiImages) images.count { !FlashScript.isMiImage(it.fileName) } else images.size

    /** 有脚本、且没有在生成 / 执行时才能点「执行脚本」。 */
    val canRun: Boolean get() = !scriptText.isNullOrBlank() && !running && !generating
}
