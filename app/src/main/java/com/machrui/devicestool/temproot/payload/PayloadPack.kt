package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.TempRootJson
import com.machrui.devicestool.temproot.objectOrNull
import com.machrui.devicestool.temproot.stringOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * 载荷包（`.dtpack` / `.zip`）的格式校验与解包（**纯 JVM**，用 `java.util.zip`，
 * 单测见 `PayloadPackTest`）。
 *
 * ## 与既有 `.dtpack` 格式的关系
 *
 * 「复用现有格式，必要时扩展字段」：结构沿用 `TempRootPackFormat` 的
 * 「一个 `*.json` 清单 + 平铺文件 + 可选 `SHA256SUMS`」，只把清单 schema 与
 * 字段换成载荷专用的那一套：
 *
 * ```
 * my-payloads.dtpack
 *  ├── payloads.json                  ← 必需，schema = devicestool-payloads/1
 *  ├── libksu_google_pixel7_any_b0d4.so
 *  ├── libksu_vivo_neon10pp_6657_a.so
 *  └── SHA256SUMS                     ← 可选，存在则逐条校验
 * ```
 *
 * `payloads.json`：
 *
 * ```json
 * {
 *   "schema": "devicestool-payloads/1",
 *   "label": "月虹 KSu 载荷 · google",
 *   "builtAt": "2026-11-29T12:00:00Z",
 *   "payloads": [
 *     { "file": "libksu_google_pixel7_any_b0d4.so", "cve": "CVE-2026-98260", "abi": "arm64-v8a" }
 *   ]
 * }
 * ```
 *
 * **不做的事**：不解压到外部、不执行、不改权限位、不联网。整条链路只有
 * 读 zip → 校验 → 写文件（与 `TempRootPackImporter` 同一套安全口径：
 * 拒绝路径穿越 / 子目录 / 符号链接 / 超限）。
 */
object PayloadPackFormat {

    /** 清单文件名。 */
    const val MANIFEST: String = PayloadLibrary.MANIFEST

    /** schema 值。 */
    const val SCHEMA: String = PayloadLibrary.MANIFEST_SCHEMA

    /** 推荐扩展名。 */
    const val EXTENSION: String = "dtpack"

    /** 允许的扩展名（选文件时的后缀提示用）。 */
    val extensions: List<String> = listOf("dtpack", "zip")

    /** 压缩包体积上限：256 MB（参考实现的 118 个载荷合计 15.9 MB，留足余量）。 */
    const val MAX_ARCHIVE_BYTES: Long = 256L * 1024L * 1024L

    /** 单条解压后上限：48 MB。 */
    const val MAX_ENTRY_BYTES: Long = PayloadLibrary.MAX_ENTRY_BYTES

    /** 解压后总字节上限：512 MB。 */
    const val MAX_TOTAL_BYTES: Long = 512L * 1024L * 1024L

    /** 条目数上限：256（参考实现 120 个，留一倍余量）。 */
    const val MAX_ENTRIES: Int = 256
}

/** 校验失败原因。 */
enum class PayloadPackIssue(val label: String) {
    NotAnArchive("不是有效的 zip 压缩包"),
    ManifestMissing("缺少 payloads.json"),
    ManifestUnreadable("payloads.json 读不出来"),
    ManifestInvalid("payloads.json 字段非法"),
    UnknownSchema("payloads.json 的 schema 不受支持"),
    NoPayloads("清单里没有任何载荷"),
    TooLarge("压缩包超过体积上限"),
    EntryTooLarge("单条载荷超过体积上限"),
    TooManyEntries("条目数超过上限"),
    PathTraversal("条目名非法（.. / 绝对路径 / 子目录）"),
    SymlinkRejected("包含符号链接"),
    UnknownFile("包含清单之外的文件"),
    ListedFileMissing("清单里列出的文件不在包内"),
    NotElf("载荷不是 ELF 文件"),
    BadFileName("载荷文件名不符合 <vendor>_<device>_<hint>.so 规则"),
    ChecksumMismatch("SHA256SUMS 与实际内容不符"),
    IoError("读写失败"),
}

/** 清单里的一条。 */
data class PayloadPackItem(
    val file: String,
    val cve: String = "",
    val abi: String = "",
    val command: String = "",
)

/** 通过校验的包描述。 */
data class PayloadPackSpec(
    val label: String,
    /** 解包目录名（`filesDir/temproot/payloads/<packId>/`）。 */
    val packId: String,
    val items: List<PayloadPackItem>,
    val archiveBytes: Long,
    val totalBytes: Long,
    val builtAt: String? = null,
    private val checksums: Map<String, String> = emptyMap(),
) {

    /** 文件名 → 声明的 sha256（无声明返回 null）。 */
    fun checksumOf(file: String): String? = checksums[file]

    /** 清单里的文件名。 */
    val fileNames: List<String> get() = items.map { it.file }
}

/** [PayloadPack.inspect] 的结果。 */
sealed interface PayloadPackInspection {

    /** 通过。 */
    data class Ok(val spec: PayloadPackSpec) : PayloadPackInspection

    /** 拒绝。 */
    data class Rejected(val issue: PayloadPackIssue, val detail: String = "") : PayloadPackInspection
}

/** [PayloadPack.extract] 的结果。 */
sealed interface PayloadPackExtract {

    /** 解包完成：[files] 是落地的文件。 */
    data class Ok(val dir: File, val files: List<File>, val totalBytes: Long) : PayloadPackExtract

    /** 失败。 */
    data class Failed(val issue: PayloadPackIssue, val detail: String = "") : PayloadPackExtract
}

/** 载荷包校验 + 解包。 */
object PayloadPack {

    /**
     * 校验一个压缩包（只读，不落地）。
     *
     * @param archive 已落到本地的临时文件
     */
    fun inspect(archive: File): PayloadPackInspection {
        if (!archive.isFile) {
            return PayloadPackInspection.Rejected(PayloadPackIssue.IoError, "文件不存在")
        }
        if (archive.length() > PayloadPackFormat.MAX_ARCHIVE_BYTES) {
            return PayloadPackInspection.Rejected(
                PayloadPackIssue.TooLarge,
                PayloadEntry.formatSize(archive.length()),
            )
        }
        val zip = try {
            ZipFile(archive)
        } catch (t: Throwable) {
            return PayloadPackInspection.Rejected(PayloadPackIssue.NotAnArchive, t.javaClass.simpleName)
        }
        zip.use { file ->
            val entries = file.entries().toList()
            if (entries.size > PayloadPackFormat.MAX_ENTRIES) {
                return PayloadPackInspection.Rejected(
                    PayloadPackIssue.TooManyEntries,
                    entries.size.toString(),
                )
            }
            var total = 0L
            val byName = LinkedHashMap<String, java.util.zip.ZipEntry>()
            entries.forEach { entry ->
                val name = entry.name
                if (entry.isDirectory) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.PathTraversal, name)
                }
                if (name.contains('/') || name.contains('\\') || name.contains("..") ||
                    name.startsWith("/")
                ) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.PathTraversal, name)
                }
                if (entry.size > PayloadPackFormat.MAX_ENTRY_BYTES) {
                    return PayloadPackInspection.Rejected(
                        PayloadPackIssue.EntryTooLarge,
                        name + " · " + PayloadEntry.formatSize(entry.size),
                    )
                }
                total += entry.size.coerceAtLeast(0L)
                byName[name] = entry
            }
            if (total > PayloadPackFormat.MAX_TOTAL_BYTES) {
                return PayloadPackInspection.Rejected(
                    PayloadPackIssue.TooLarge,
                    PayloadEntry.formatSize(total),
                )
            }

            val manifestEntry = byName[PayloadPackFormat.MANIFEST]
                ?: return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestMissing)
            val manifestText = try {
                file.getInputStream(manifestEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (t: Throwable) {
                return PayloadPackInspection.Rejected(
                    PayloadPackIssue.ManifestUnreadable,
                    t.javaClass.simpleName,
                )
            }
            val root = TempRootJson.parseObject(manifestText)
                ?: return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestInvalid, "不是 JSON 对象")
            val schema = root["schema"]?.stringOrNull()?.trim().orEmpty()
            if (schema.isNotEmpty() && schema != PayloadPackFormat.SCHEMA) {
                return PayloadPackInspection.Rejected(PayloadPackIssue.UnknownSchema, schema)
            }
            val label = root["label"]?.stringOrNull()?.trim().orEmpty()
            val builtAt = root["builtAt"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            val array = (root["payloads"] as? TempRootJson.Value.Arr)?.items
                ?: return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestInvalid, "payloads 不是数组")
            if (array.isEmpty()) {
                return PayloadPackInspection.Rejected(PayloadPackIssue.NoPayloads)
            }

            val items = mutableListOf<PayloadPackItem>()
            val seen = HashSet<String>()
            array.forEach { value ->
                val fields = value.objectOrNull()
                    ?: return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestInvalid, "条目不是对象")
                val name = fields["file"]?.stringOrNull()?.trim().orEmpty()
                if (name.isEmpty()) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestInvalid, "file 为空")
                }
                if (!seen.add(name)) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.ManifestInvalid, "重复条目 " + name)
                }
                items += PayloadPackItem(
                    file = name,
                    cve = fields["cve"]?.stringOrNull()?.trim().orEmpty(),
                    abi = fields["abi"]?.stringOrNull()?.trim().orEmpty(),
                    command = fields["command"]?.stringOrNull()?.trim().orEmpty(),
                )
            }

            // 清单里列出的每个文件都要在包内，且文件名必须过解析器（否则索引时也会被拒）
            items.forEach { item ->
                if (!byName.containsKey(item.file)) {
                    return PayloadPackInspection.Rejected(
                        PayloadPackIssue.ListedFileMissing,
                        item.file,
                    )
                }
                if (PayloadName.parse(item.file) !is PayloadNameResult.Ok) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.BadFileName, item.file)
                }
            }
            // 包内除清单 / 校验和之外的文件必须都被清单声明（不许夹带）
            val allowed = seen + PayloadPackFormat.MANIFEST + SUMS
            byName.keys.forEach { name ->
                if (name !in allowed) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.UnknownFile, name)
                }
            }

            // 每条载荷都必须是 ELF（避免用户把 .txt 改成 .so 蒙混过关）
            items.forEach { item ->
                val entry = byName.getValue(item.file)
                val head = try {
                    file.getInputStream(entry).use { input ->
                        val buffer = ByteArray(64)
                        val read = input.read(buffer)
                        buffer.copyOf(read.coerceAtLeast(0))
                    }
                } catch (t: Throwable) {
                    return PayloadPackInspection.Rejected(
                        PayloadPackIssue.IoError,
                        item.file + " · " + t.javaClass.simpleName,
                    )
                }
                if (PayloadLibrary.inspectElf(head) == null) {
                    return PayloadPackInspection.Rejected(PayloadPackIssue.NotElf, item.file)
                }
            }

            val checksums = readChecksums(file, byName)
            return PayloadPackInspection.Ok(
                PayloadPackSpec(
                    label = label.ifEmpty { "载荷包" },
                    packId = packIdFor(label, archive.name),
                    items = items,
                    archiveBytes = archive.length(),
                    totalBytes = total,
                    builtAt = builtAt,
                    checksums = checksums,
                ),
            )
        }
    }

    /**
     * 解包到 `destDir`（已存在则先清空：重新导入 = 替换）。
     *
     * @param hasher 取文件 sha256（单测可注入假实现；生产用 [PayloadLibrary.sha256]）
     */
    fun extract(
        archive: File,
        spec: PayloadPackSpec,
        destDir: File,
        hasher: (ByteArray) -> String = { PayloadLibrary.sha256(it) },
    ): PayloadPackExtract {
        val zip = try {
            ZipFile(archive)
        } catch (t: Throwable) {
            return PayloadPackExtract.Failed(PayloadPackIssue.NotAnArchive, t.javaClass.simpleName)
        }
        return zip.use { file ->
            try {
                if (destDir.exists() && !destDir.deleteRecursively()) {
                    return PayloadPackExtract.Failed(PayloadPackIssue.IoError, "无法清空旧目录")
                }
                if (!destDir.mkdirs() && !destDir.isDirectory) {
                    return PayloadPackExtract.Failed(PayloadPackIssue.IoError, "无法创建目录")
                }
                val written = mutableListOf<File>()
                var total = 0L
                // 清单原样拷进去，索引时还要用它读 cve / abi / command
                val manifestEntry = file.getEntry(PayloadPackFormat.MANIFEST)
                if (manifestEntry != null) {
                    FileOutputStream(File(destDir, PayloadPackFormat.MANIFEST)).use { output ->
                        file.getInputStream(manifestEntry).use { it.copyTo(output) }
                    }
                }
                spec.items.forEach { item ->
                    val entry = file.getEntry(item.file)
                        ?: return PayloadPackExtract.Failed(
                            PayloadPackIssue.ListedFileMissing,
                            item.file,
                        )
                    val bytes = file.getInputStream(entry).use { it.readBytes() }
                    val expected = spec.checksumOf(item.file)
                    if (!expected.isNullOrBlank() && !expected.equals(hasher(bytes), ignoreCase = true)) {
                        return PayloadPackExtract.Failed(PayloadPackIssue.ChecksumMismatch, item.file)
                    }
                    val target = File(destDir, item.file)
                    target.writeBytes(bytes)
                    total += bytes.size.toLong()
                    written += target
                }
                PayloadPackExtract.Ok(destDir, written, total)
            } catch (t: Throwable) {
                PayloadPackExtract.Failed(PayloadPackIssue.IoError, t.javaClass.simpleName)
            }
        }
    }

    /** `SHA256SUMS` 的解析（`<hex>  <name>` 每行一条；缺省或非法时返回空表）。 */
    private fun readChecksums(
        zip: ZipFile,
        byName: Map<String, java.util.zip.ZipEntry>,
    ): Map<String, String> {
        val entry = byName[SUMS] ?: return emptyMap()
        val text = try {
            zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (t: Throwable) {
            return emptyMap()
        }
        val map = LinkedHashMap<String, String>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) return@forEach
            val digest = parts[0].trim()
            val name = parts[1].trim().removePrefix("*")
            if (digest.length == 64) map[name] = digest.lowercase()
        }
        return map
    }

    /** 目录名：label 归一化（非字母数字 → `-`），空则用压缩包名。 */
    fun packIdFor(label: String, archiveName: String): String {
        val fromLabel = slug(label)
        if (fromLabel.isNotEmpty()) return fromLabel
        val fromArchive = slug(archiveName.substringBeforeLast('.'))
        return fromArchive.ifEmpty { "payloads" }
    }

    private fun slug(value: String): String {
        val builder = StringBuilder()
        value.forEach { ch ->
            if (ch.isLetterOrDigit()) builder.append(ch.lowercaseChar()) else builder.append('-')
        }
        return builder.toString().trim('-').take(48)
    }

    private const val SUMS: String = "SHA256SUMS"
}

/** 「有没有一条载荷」的快捷判断（页面顶部禁用条件用）。 */
fun PayloadIndex.hasAny(): Boolean = entries.isNotEmpty()
