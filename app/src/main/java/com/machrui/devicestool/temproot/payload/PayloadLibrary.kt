package com.machrui.devicestool.temproot.payload

import java.security.MessageDigest
import java.util.Locale

/**
 * 载荷库：把「磁盘上的若干目录」变成一张**可查询、可去重、可合并**的索引
 * （纯 JVM，单测见 `PayloadLibraryTest`）。
 *
 * 扫描范围（生产由 `PayloadLibraryAndroid` 组装）：
 *  1. `filesDir/temproot/payloads/`（载荷库目录，用户手动放入或工具解出）；
 *  2. `filesDir/temproot/payloads/<packId>/`（用户导入的 `.dtpack` 载荷包）。
 *
 * ## 为什么索引在「字节」上做，而不是在 File 上做
 *
 * sha256 / ELF 头 / 体积都要读内容，而单测跑在**纯 JVM**（没有真机文件系统也照样要能测）。
 * 所以这一层只认 [PayloadFile]（名字 + 字节），Android 的 `File` 适配放在
 * `PayloadLibraryAndroid`：逻辑在这里可测，胶水在那边可换。
 *
 * ## 去重规则
 *
 *  - **同一个 id + 同一个 sha256** → 只留第一条（先扫到的来源优先）；
 *  - **同一个 id + 不同 sha256**（同名不同内容，例如用户换了一份）→ 两条都留，
 *    后一条 id 追加 `#2`，页面上能同时看到、也能分别选；
 *  - id 相同的两条**不会**被静默合并成一条 —— 静默合并会让「运行前复核 sha256」失去意义。
 */
object PayloadLibrary {

    /** 载荷库目录名（`filesDir/temproot/payloads`）。 */
    const val LIBRARY_DIR: String = "payloads"

    /** 载荷包清单文件名。 */
    const val MANIFEST: String = "payloads.json"

    /** 清单 schema。 */
    const val MANIFEST_SCHEMA: String = "devicestool-payloads/1"

    /** 扫描时跳过、不当成载荷的文件名。 */
    val RESERVED: Set<String> = setOf(MANIFEST, "pack.json", "SHA256SUMS", "README.md")

    /** 单条载荷体积上限：48 MB（与链条包的单项上限一致）。 */
    const val MAX_ENTRY_BYTES: Long = 48L * 1024L * 1024L

    /** 单条载荷体积下限：低于 1 KB 的一定不是 ELF（也不可能是有用的共享对象）。 */
    const val MIN_ENTRY_BYTES: Long = 1024L

    // ------------------------------------------------------------------ 索引

    /**
     * 建索引。
     *
     * @param dirs 目录列表，**顺序即优先级**（先扫到的同 id 同 sha256 条目胜出）
     */
    fun index(dirs: List<PayloadDir>): PayloadIndex {
        val entries = mutableListOf<PayloadEntry>()
        val rejections = mutableListOf<PayloadRejection>()
        val seen = HashSet<String>()
        val usedIds = HashMap<String, Int>()
        var duplicates = 0

        dirs.forEach { dir ->
            dir.files.sortedBy { it.name }.forEach { file ->
                if (file.name in RESERVED) return@forEach
                val source = PayloadSource(kind = dir.kind, label = dir.label, fileName = file.name)
                when (val parsed = PayloadName.parse(file.name)) {
                    is PayloadNameResult.Invalid -> {
                        rejections += PayloadRejection(
                            fileName = file.name,
                            sourceLabel = dir.label,
                            issue = parsed.issue,
                            detail = parsed.detail,
                        )
                    }

                    is PayloadNameResult.Ok -> {
                        val size = file.bytes.size.toLong()
                        if (size > MAX_ENTRY_BYTES) {
                            rejections += PayloadRejection(
                                file.name,
                                dir.label,
                                PayloadIndexIssue.TooLarge,
                                PayloadEntry.formatSize(size),
                            )
                            return@forEach
                        }
                        val elf = inspectElf(file.bytes)
                        if (elf == null) {
                            rejections += PayloadRejection(
                                file.name,
                                dir.label,
                                PayloadIndexIssue.NotElf,
                                "",
                            )
                            return@forEach
                        }
                        val sha256 = sha256(file.bytes)
                        val dedupeKey = parsed.id + ":" + sha256
                        if (!seen.add(dedupeKey)) {
                            duplicates++
                            return@forEach
                        }
                        val ordinal = (usedIds[parsed.id] ?: 0) + 1
                        usedIds[parsed.id] = ordinal
                        val id = if (ordinal == 1) parsed.id else parsed.id + "#" + ordinal
                        val manifest = dir.manifest[file.name]
                        entries += PayloadEntry(
                            id = id,
                            vendor = parsed.vendor,
                            device = parsed.device,
                            kernelHint = parsed.hint.token,
                            cve = manifest?.cve?.trim().orEmpty(),
                            abi = manifest?.abi?.trim()?.takeIf { it.isNotEmpty() } ?: elf.abi,
                            size = size,
                            sha256 = sha256,
                            source = source,
                            tag = parsed.tag,
                            kind = elf.kind,
                            command = manifest?.command?.trim()?.takeIf { it.isNotEmpty() }
                                ?: defaultCommandFor(elf.kind),
                        )
                    }
                }
            }
        }
        return PayloadIndex(
            entries = entries.sortedWith(ENTRY_ORDER),
            rejections = rejections.sortedWith(compareBy({ it.sourceLabel }, { it.fileName })),
            duplicates = duplicates,
        )
    }

    /** 合并多份索引（导入包 + 载荷库目录），并**按 id + sha256 再去一次重**。 */
    fun merge(vararg indexes: PayloadIndex): PayloadIndex {
        val entries = mutableListOf<PayloadEntry>()
        val rejections = mutableListOf<PayloadRejection>()
        var duplicates = 0
        val seen = HashSet<String>()
        val usedIds = HashMap<String, Int>()
        indexes.forEach { index ->
            index.rejections.forEach { rejections += it }
            duplicates += index.duplicates
            index.entries.forEach { entry ->
                val key = entryKey(entry)
                if (!seen.add(key)) {
                    duplicates++
                    return@forEach
                }
                val baseId = entry.id.substringBefore('#')
                val ordinal = (usedIds[baseId] ?: 0) + 1
                usedIds[baseId] = ordinal
                entries += if (ordinal == 1) {
                    entry.copy(id = baseId)
                } else {
                    entry.copy(id = baseId + "#" + ordinal)
                }
            }
        }
        return PayloadIndex(
            entries = entries.sortedWith(ENTRY_ORDER),
            rejections = rejections.sortedWith(compareBy({ it.sourceLabel }, { it.fileName })),
            duplicates = duplicates,
        )
    }

    /** 空索引（尚未导入任何载荷）。 */
    fun empty(): PayloadIndex = PayloadIndex(emptyList(), emptyList(), duplicates = 0)

    // ------------------------------------------------------- 内置载荷（APK assets）

    /**
     * 内置清单 → 索引。
     *
     * 内置条目与「扫目录扫出来的」完全同构（都是 [PayloadEntry]），所以不需要第二条匹配路径：
     * 入索引之后 [PayloadMatcher] 与「运行前复核 sha256」一视同仁。
     */
    fun builtinIndex(builtin: BuiltinPayloads): PayloadIndex = PayloadIndex(
        entries = builtin.entries,
        rejections = builtin.rejections,
        duplicates = 0,
    )

    /**
     * **内置 + 导入合并**（页面启动时走这一条）。
     *
     * 顺序即优先级：**内置在前**。于是：
     *  - 若用户导入了与内置完全相同的文件（同 id 同 sha256），留下的那条是内置（source=builtin），
     *    页面上仍然显示「内置」——它本来就在 APK 里，不该因为一次多余的导入变成「导入」；
     *  - 同 id 不同内容（用户换了一份）两条都留，后者 id 追加 #2（与目录内规则一致）。
     */
    fun withBuiltin(builtin: BuiltinPayloads, imported: PayloadIndex): PayloadIndex =
        if (builtin.isEmpty) imported else merge(builtinIndex(builtin), imported)

    // ------------------------------------------------------------------ 工具

    /** 索引内部的稳定排序：厂商 → 机型 → 内核提示 → id（页面与单测都依赖这个顺序）。 */
    val ENTRY_ORDER: Comparator<PayloadEntry> =
        compareBy({ it.vendor }, { it.device }, { it.kernelHint }, { it.id })

    /** 条目身份：id 去掉 `#n` 序号 + sha256。 */
    fun entryKey(entry: PayloadEntry): String =
        entry.id.substringBefore('#') + ":" + entry.sha256

    /** sha256（小写十六进制）。 */
    fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val builder = StringBuilder(digest.size * 2)
        digest.forEach { builder.append(String.format(Locale.US, "%02x", it.toInt() and 0xFF)) }
        return builder.toString()
    }

    /** 只取调用形态（[inspectElf] 的薄封装，文档里引用它）。 */
    fun kindOf(bytes: ByteArray): PayloadKind = inspectElf(bytes)?.kind ?: PayloadKind.Unknown

    /**
     * 读 ELF 头，判调用形态与 ABI；不是 ELF 返回 null。
     *
     * 判据（与 `TempRootPack.checkElf` 同一套，这里额外读 `e_type`）：
     *  - `0x7F 'E' 'L' 'F'`；
     *  - `EI_CLASS == 2`（ELFCLASS64）、`EI_DATA == 1`（小端）；
     *  - `e_machine`（偏移 18，LE16）：`0xB7`=AArch64、`0x28`=ARM、`0x3E`=x86-64、`0x03`=x86；
     *  - `e_type`（偏移 16，LE16）：`3`=ET_DYN（共享对象 → LD_PRELOAD）、`2`=ET_EXEC（可执行）。
     */
    fun inspectElf(bytes: ByteArray): PayloadElfInfo? {
        if (bytes.size < 20) return null
        if (bytes[0] != 0x7F.toByte() || bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return null
        }
        if (bytes[4] != 2.toByte() || bytes[5] != 1.toByte()) return null
        val type = readLe16(bytes, 16)
        val machine = readLe16(bytes, 18)
        val kind = when (type) {
            3 -> PayloadKind.PreloadSharedObject
            2 -> PayloadKind.Executable
            else -> return null
        }
        val abi = when (machine) {
            0xB7 -> "arm64-v8a"
            0x28 -> "armeabi-v7a"
            0x3E -> "x86_64"
            0x03 -> "x86"
            else -> "unknown"
        }
        return PayloadElfInfo(kind = kind, abi = abi, machine = machine, type = type)
    }

    /** 默认调用模板：共享对象走 `LD_PRELOAD`，可执行文件直接跑（见 [PayloadKind]）。 */
    fun defaultCommandFor(kind: PayloadKind): String = when (kind) {
        PayloadKind.Executable -> PayloadLaunch.DEFAULT_EXEC_COMMAND
        else -> PayloadLaunch.DEFAULT_PRELOAD_COMMAND
    }

    private fun readLe16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}

/** 一份待扫描的文件（名字 + 内容）。 */
class PayloadFile(
    val name: String,
    val bytes: ByteArray,
) {
    /** 体积（日志 / 索引用）。 */
    val size: Long get() = bytes.size.toLong()
}

/**
 * 一个待扫描的目录。
 *
 * @param kind 来源类型（载荷库目录 / 导入包）
 * @param label 展示名（`载荷库目录` / `导入包 · vivo-2026.11`）
 * @param files 目录里的文件
 * @param manifest 清单里对单个文件的覆盖（`cve` / `abi` / `command`），可为空
 */
data class PayloadDir(
    val kind: PayloadSourceKind,
    val label: String,
    val files: List<PayloadFile>,
    val manifest: Map<String, PayloadManifestEntry> = emptyMap(),
)

/** `payloads.json` 里对一条载荷的覆盖字段（全部可缺省）。 */
data class PayloadManifestEntry(
    val cve: String = "",
    val abi: String = "",
    val command: String = "",
)

/** ELF 头解析结果。 */
data class PayloadElfInfo(
    /** 调用形态。 */
    val kind: PayloadKind,
    /** 由 `e_machine` 推出的 ABI。 */
    val abi: String,
    /** `e_machine` 原值。 */
    val machine: Int,
    /** `e_type` 原值（2 = ET_EXEC，3 = ET_DYN）。 */
    val type: Int,
)

/** 索引时被判为「不是可用载荷」的原因。 */
enum class PayloadIndexIssue(val label: String) {
    NotElf("不是 ELF 文件"),
    TooLarge("超过体积上限"),

    /** 内置清单条目缺字段 / 字段非法（size、sha256 …）。 */
    ManifestInvalid("内置清单条目非法"),

    /** 内置清单条目的 vendor / device / hint / tag 与文件名不一致。 */
    ManifestMismatch("内置清单与文件名不一致"),
}

/** 一条被拒绝的载荷（页面「为什么没列出来」那一栏）。 */
data class PayloadRejection(
    val fileName: String,
    val sourceLabel: String,
    val issue: Any,
    val detail: String = "",
) {
    /** 统一的可读说明（[issue] 可能是 [PayloadNameIssue] 或 [PayloadIndexIssue]）。 */
    val display: String
        get() {
            val reason = when (val value = issue) {
                is PayloadNameIssue -> value.label
                is PayloadIndexIssue -> value.label
                else -> value.toString()
            }
            return fileName + "：“" + reason + "”" + if (detail.isBlank()) "" else "（" + detail + "）"
        }
}

/** 载荷索引。 */
data class PayloadIndex(
    val entries: List<PayloadEntry>,
    val rejections: List<PayloadRejection> = emptyList(),
    /** 被去重掉的条数（同 id 同 sha256）。 */
    val duplicates: Int = 0,
) {

    /** 是否一条都没有。 */
    val isEmpty: Boolean get() = entries.isEmpty()

    /** 条数。 */
    val size: Int get() = entries.size

    /** 内置（APK assets）的条数 —— 页面「内置 N 个」。 */
    val builtinCount: Int get() = entries.count { it.source.kind == PayloadSourceKind.Builtin }

    /** 用户导入（载荷库目录 + 载荷包）的条数 —— 页面「导入 M 个」。 */
    val importedCount: Int get() = entries.size - builtinCount

    /** 内置载荷。 */
    fun builtinEntries(): List<PayloadEntry> =
        entries.filter { it.source.kind == PayloadSourceKind.Builtin }

    /** 用户导入的载荷。 */
    fun importedEntries(): List<PayloadEntry> =
        entries.filter { it.source.kind != PayloadSourceKind.Builtin }

    /** 按 id 找（含 `#n` 后缀的完整 id）。 */
    fun find(id: String): PayloadEntry? = entries.firstOrNull { it.id == id }

    /** 全部机型代号（匹配失败时给「期望」用）。 */
    fun devices(): List<String> = entries.map { it.device }.distinct()

    /** 全部内核提示（匹配失败时给「期望」用）。 */
    fun kernelHints(): List<String> = entries.map { it.kernelHint }.distinct()

    /** 全部 ABI（ABI 不符时给「期望」用）。 */
    fun abis(): List<String> = entries.map { it.abi }.distinct()

    /** 某个来源的条目（页面按包分组展示用）。 */
    fun bySource(label: String): List<PayloadEntry> = entries.filter { it.source.label == label }
}
