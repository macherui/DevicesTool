package com.machrui.devicestool.temproot

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * **外部链路包**（`.dtpack` / `.zip`）的格式定义、结构校验与解包。
 *
 * 为什么要外部导入：三族预编译二进制（pyb110 约 2.3 MB、prague 约 2.6 MB、xring 约 2.5 MB）
 * 全内置会让 APK 涨到 25 MB+，而且 pyb110 的 `exp` 是 GPL-2.0-only（与本项目 GPL-3.0 不兼容），
 * 所以三族一律走「导入」，APK 里不再内置任何链路二进制。
 *
 * 包内结构（**扁平**，不允许子目录）：
 *
 * ```
 * pack.json    必需  {"family":"prague","devices":["prague","yili"],
 *                     "kernelSuffix":"-abogki536749445-4k","pageSize":4096,"abi":"arm64",
 *                     "entry":"shell","label":"JANUS-KSU · KernelSU","builtAt":"..."}
 * exploit      必需  ELF64 / AArch64 可执行文件
 * ksu.ko       可选  内核模块（缺省时页面提示「需自备 ksud / .ko」）
 * ksud         可选  ksud 二进制
 * profile.json 可选  RealCred 链路（pyb110）的运行时配置；该族声明要它，缺了运行前复核直接拒绝
 * SHA256SUMS   可选  存在则逐条校验（`<sha256>  <文件名>`，与 sha256sum 一致）
 * ```
 *
 * 安全边界（**只存储与校验，绝不执行**）：
 *  - 拒绝 `..` / 绝对路径 / 子目录 / 符号链接（路径穿越防护）；
 *  - 单条 ≤ [TempRootPackFormat.MAX_ENTRY_BYTES]、合计 ≤ [TempRootPackFormat.MAX_TOTAL_BYTES]；
 *  - 压缩包本身 ≤ [TempRootPackFormat.MAX_ARCHIVE_BYTES]，条目数 ≤ [TempRootPackFormat.MAX_ENTRIES]；
 *  - 解包时按实际写出字节再卡一次上限（防 zip bomb）；
 *  - 解到 `filesDir/temproot/packs/<family>/` 之后：目录 `chmod 700`、可执行文件 `chmod 755`。
 *
 * 本文件**不依赖 Android**（zip 读取用 `java.util.zip`），导入流程的 Android 胶水在
 * [TempRootPackImporter] 里。
 */
object TempRootPackFormat {

    /** 清单文件名。 */
    const val MANIFEST: String = "pack.json"

    /** 入口二进制名。 */
    const val EXPLOIT: String = "exploit"

    /** 内核模块名（可缺省）。 */
    const val MODULE: String = "ksu.ko"

    /** ksud 名（可缺省）。 */
    const val KSUD: String = "ksud"

    /** 校验和文件名（可缺省，存在则校验）。 */
    const val SUMS: String = "SHA256SUMS"

    /** RealCred 链路的运行时配置（可缺省；pyb110 声明要它）。 */
    const val PROFILE: String = "profile.json"

    /** 推荐扩展名。 */
    const val EXTENSION: String = "dtpack"

    /** 允许的扩展名（选文件时的后缀提示用）。 */
    val extensions: List<String> = listOf("dtpack", "zip")

    /** 压缩包体积上限：64 MB。 */
    const val MAX_ARCHIVE_BYTES: Long = 64L * 1024L * 1024L

    /** 单条解压后上限：48 MB（exploit 本身约 2.2 MB，留足余量）。 */
    const val MAX_ENTRY_BYTES: Long = 48L * 1024L * 1024L

    /** 解压后总字节上限：64 MB。 */
    const val MAX_TOTAL_BYTES: Long = 64L * 1024L * 1024L

    /** 条目数上限（格式只有 5 个文件，留点余量）。 */
    const val MAX_ENTRIES: Int = 16

    /** 包内允许的文件名（白名单，其余一律拒绝）。 */
    val allowed: Set<String> = setOf(MANIFEST, EXPLOIT, MODULE, KSUD, SUMS, PROFILE)

    /** 需要可执行位（755）的文件。 */
    val executables: Set<String> = setOf(EXPLOIT, KSUD)

    /** 解包目录的权限（700）。 */
    const val DIR_MODE: String = "0700"

    /** 可执行文件权限（755）。 */
    const val EXEC_MODE: String = "0755"

    /** 普通文件权限（600）。 */
    const val FILE_MODE: String = "0600"
}

/** 校验 / 解包失败的具体原因（页面按它选文案，不拼字符串）。 */
enum class TempRootPackIssue(
    /** 一句话说明（日志与详情用；页面另有本地化文案）。 */
    val text: String,
) {
    /** 不是 zip / 压缩包损坏。 */
    NotAnArchive("不是有效的 zip 压缩包"),

    /** 缺 pack.json。 */
    ManifestMissing("包内缺少 pack.json"),

    /** pack.json 不是合法 JSON 对象。 */
    ManifestUnreadable("pack.json 不是合法的 JSON 对象"),

    /** pack.json 必填字段缺失或取值非法。 */
    ManifestInvalid("pack.json 必填字段缺失或取值非法"),

    /** family 不在已知机型族里。 */
    UnknownFamily("pack.json 的 family 不在已知机型族内"),

    /** kernelSuffix 非法。 */
    KernelSuffixInvalid("pack.json 的 kernelSuffix 非法（应为 -abogki… 这类 uname -r 后缀）"),

    /** 页大小不是链路要求的 4 KiB。 */
    PageSizeUnsupported("pack.json 的 pageSize 不是 4096"),

    /** ABI 不是 arm64。 */
    AbiUnsupported("pack.json 的 abi 不是 arm64"),

    /** 入口域不是 shell。 */
    EntryDomainUnsupported("pack.json 的 entry 不是 shell"),

    /** 缺 exploit。 */
    ExploitMissing("包内缺少 exploit"),

    /** 缺该链路声明需要的附加文件（如 RealCred 的 profile.json）。 */
    ExtraMissing("包内缺少链路需要的附加文件"),

    /** exploit 不是 ELF。 */
    ExploitNotElf("exploit 不是 ELF 文件"),

    /** exploit 不是 ELF64。 */
    ExploitNotElf64("exploit 不是 64 位 ELF"),

    /** exploit 不是 AArch64。 */
    ExploitNotAarch64("exploit 不是 AArch64 架构"),

    /** 包含格式之外的文件。 */
    UnexpectedFile("包内包含格式之外的文件"),

    /** 路径穿越（.. / 绝对路径 / 反斜杠）。 */
    PathTraversal("包内包含非法路径（.. / 绝对路径）"),

    /** 符号链接。 */
    SymlinkRejected("包内包含符号链接"),

    /** 压缩包或解压后超过体积上限。 */
    TooLarge("超过体积上限"),

    /** 单条超过体积上限。 */
    EntryTooLarge("单个文件超过体积上限"),

    /** 条目数超限。 */
    TooManyEntries("文件数超过上限"),

    /** 重名条目。 */
    DuplicateEntry("包内存在重名条目"),

    /** SHA256SUMS 与实际内容不符。 */
    ChecksumMismatch("SHA256SUMS 校验不通过"),

    /** SHA256SUMS 引用了包内不存在的文件。 */
    ChecksumMissingFile("SHA256SUMS 引用了包内不存在的文件"),

    /** 读写失败。 */
    IoError("读包失败"),
}

/**
 * pack.json 的解析结果（字段缺失容忍：只有 family / kernelSuffix 是必需的，
 * 其余缺省时回落到该族注册表的默认值）。
 */
data class TempRootPackSpec(
    val family: TempRootFamily,
    /** 支持的机型代号（缺省 = 该族注册表里的全部机型）。 */
    val devices: List<String>,
    /** uname -r 后缀（必须以 - 开头）。 */
    val kernelSuffix: String,
    val pageSize: Int,
    val abi: String,
    val entry: TempRootEntryDomain,
    val label: String,
    val builtAt: String? = null,
    /** KSU 变体（kernelsu / sukisu / ksunext / 7kimisu / nova），仅展示用。 */
    val ksudVariant: String? = null,
) {
    /** 该族 entry（注册表里查）。 */
    val profile: TempRootEntry? get() = TempRootProfiles.byFamily(family)
}

/** 包内文件的实际体积与哈希（清单里要记的 size / sha256）。 */
data class TempRootPackInfo(
    /** 压缩包本身体积。 */
    val archiveBytes: Long,
    /** 解压后总字节数。 */
    val contentBytes: Long,
    /** exploit 解压后字节数。 */
    val exploitBytes: Long,
    /** exploit 的 sha256（小写十六进制）。 */
    val exploitSha256: String,
    val hasModule: Boolean,
    val hasKsud: Boolean,
    val hasSums: Boolean,
)

/** 结构校验结果。 */
sealed interface TempRootPackInspection {

    /** 通过：可以解包导入。 */
    data class Ok(val spec: TempRootPackSpec, val info: TempRootPackInfo) : TempRootPackInspection

    /** 拒绝：[issue] 是分类，[detail] 是具体到文件名 / 字段的补充说明。 */
    data class Rejected(val issue: TempRootPackIssue, val detail: String = "") : TempRootPackInspection
}

/** 解包结果。 */
sealed interface TempRootPackExtraction {

    /** 成功：[dir] 是 packs/<family>/。 */
    data class Ok(
        val dir: File,
        val files: List<File>,
        val contentBytes: Long,
        val exploitSha256: String,
        val hasModule: Boolean,
        val hasKsud: Boolean,
    ) : TempRootPackExtraction

    /** 失败。 */
    data class Rejected(val issue: TempRootPackIssue, val detail: String = "") : TempRootPackExtraction
}

/** ELF 头判定结果。 */
enum class TempRootElf {
    /** ELF64 / little-endian / AArch64（可以直接执行）。 */
    Aarch64,

    /** ELF，但不是 AArch64。 */
    OtherMachine,

    /** ELF，但不是 64 位。 */
    NotElf64,

    /** 根本不是 ELF。 */
    NotElf,
}

/** pack.json 解析结果。 */
sealed interface TempRootSpecParse {

    /** 通过。 */
    data class Ok(val spec: TempRootPackSpec) : TempRootSpecParse

    /** 失败：[issue] 是分类，[detail] 是具体字段 / 取值。 */
    data class Failed(val issue: TempRootPackIssue, val detail: String = "") : TempRootSpecParse
}

/** 链路包的校验与解包（纯 JVM，可单测）。 */
object TempRootPack {

    /** ELF 头读取长度（前 64 字节够判 class / endian / machine）。 */
    private const val ELF_HEADER_BYTES: Int = 64

    // ------------------------------------------------------------------ 校验

    /**
     * 校验一个压缩包的结构。
     *
     * 顺序固定（单测里逐条验证）：体积 → 能不能打开 → 条目名 / 重名 / 体积 → 符号链接 →
     * 必需文件 → pack.json → ELF 头 → SHA256SUMS。
     */
    fun inspect(archive: File): TempRootPackInspection {
        if (!archive.isFile) {
            return TempRootPackInspection.Rejected(TempRootPackIssue.IoError, "文件不存在：" + archive.name)
        }
        if (archive.length() > TempRootPackFormat.MAX_ARCHIVE_BYTES) {
            return TempRootPackInspection.Rejected(
                TempRootPackIssue.TooLarge,
                "压缩包 " + archive.length() + " 字节 > " + TempRootPackFormat.MAX_ARCHIVE_BYTES,
            )
        }

        val zip = try {
            ZipFile(archive)
        } catch (t: Throwable) {
            return TempRootPackInspection.Rejected(
                TempRootPackIssue.NotAnArchive,
                t.message ?: t.javaClass.simpleName,
            )
        }

        zip.use { file ->
            val entries = LinkedHashMap<String, ZipEntry>()
            var total = 0L

            val list = file.entries().toList()
            if (list.size > TempRootPackFormat.MAX_ENTRIES) {
                return TempRootPackInspection.Rejected(
                    TempRootPackIssue.TooManyEntries,
                    list.size.toString(),
                )
            }

            for (entry in list) {
                val name = entry.name
                if (entry.isDirectory) {
                    return TempRootPackInspection.Rejected(
                        TempRootPackIssue.UnexpectedFile,
                        name + "（不允许子目录）",
                    )
                }
                if (name !in TempRootPackFormat.allowed) {
                    val traversal = name.contains("..") || name.startsWith("/") ||
                        name.startsWith("\\") || name.contains('\\') || name.contains(':')
                    return TempRootPackInspection.Rejected(
                        if (traversal) TempRootPackIssue.PathTraversal else TempRootPackIssue.UnexpectedFile,
                        name,
                    )
                }
                if (entries.containsKey(name)) {
                    return TempRootPackInspection.Rejected(TempRootPackIssue.DuplicateEntry, name)
                }
                if (entry.size < 0) {
                    return TempRootPackInspection.Rejected(TempRootPackIssue.IoError, name + "（条目大小未知）")
                }
                if (entry.size > TempRootPackFormat.MAX_ENTRY_BYTES) {
                    return TempRootPackInspection.Rejected(
                        TempRootPackIssue.EntryTooLarge,
                        name + " " + entry.size + " 字节",
                    )
                }
                total += entry.size
                if (total > TempRootPackFormat.MAX_TOTAL_BYTES) {
                    return TempRootPackInspection.Rejected(
                        TempRootPackIssue.TooLarge,
                        "解压后 " + total + " 字节",
                    )
                }
                entries[name] = entry
            }

            // 符号链接：java.util.zip 不暴露 unix mode，自己读中央目录里的 external attrs
            val links = symlinkNames(archive)
            if (links.isNotEmpty()) {
                return TempRootPackInspection.Rejected(
                    TempRootPackIssue.SymlinkRejected,
                    links.first(),
                )
            }

            val manifestEntry = entries[TempRootPackFormat.MANIFEST]
                ?: return TempRootPackInspection.Rejected(TempRootPackIssue.ManifestMissing)
            val exploitEntry = entries[TempRootPackFormat.EXPLOIT]
                ?: return TempRootPackInspection.Rejected(TempRootPackIssue.ExploitMissing)

            val manifestText = try {
                file.getInputStream(manifestEntry).use { it.readBytes().decodeToString() }
            } catch (t: Throwable) {
                return TempRootPackInspection.Rejected(
                    TempRootPackIssue.IoError,
                    t.message ?: t.javaClass.simpleName,
                )
            }

            val spec = when (val parsed = parseSpec(manifestText)) {
                is TempRootSpecParse.Ok -> parsed.spec
                is TempRootSpecParse.Failed -> return TempRootPackInspection.Rejected(parsed.issue, parsed.detail)
            }

            val header = try {
                file.getInputStream(exploitEntry).use { input ->
                    val buffer = ByteArray(ELF_HEADER_BYTES)
                    var read = 0
                    while (read < buffer.size) {
                        val count = input.read(buffer, read, buffer.size - read)
                        if (count <= 0) break
                        read += count
                    }
                    buffer.copyOf(read)
                }
            } catch (t: Throwable) {
                return TempRootPackInspection.Rejected(
                    TempRootPackIssue.IoError,
                    t.message ?: t.javaClass.simpleName,
                )
            }
            when (checkElf(header)) {
                TempRootElf.Aarch64 -> Unit
                TempRootElf.NotElf -> return TempRootPackInspection.Rejected(TempRootPackIssue.ExploitNotElf)
                TempRootElf.NotElf64 -> return TempRootPackInspection.Rejected(TempRootPackIssue.ExploitNotElf64)
                TempRootElf.OtherMachine ->
                    return TempRootPackInspection.Rejected(TempRootPackIssue.ExploitNotAarch64)
            }

            // SHA256SUMS（可选）：存在就逐条校验
            val sumsEntry = entries[TempRootPackFormat.SUMS]
            if (sumsEntry != null) {
                val sumsText = try {
                    file.getInputStream(sumsEntry).use { it.readBytes().decodeToString() }
                } catch (t: Throwable) {
                    return TempRootPackInspection.Rejected(
                        TempRootPackIssue.IoError,
                        t.message ?: t.javaClass.simpleName,
                    )
                }
                val sums = parseSums(sumsText)
                for (name in sums.keys) {
                    if (name !in entries) {
                        return TempRootPackInspection.Rejected(TempRootPackIssue.ChecksumMissingFile, name)
                    }
                }
                for ((name, expected) in sums) {
                    val actual = try {
                        sha256(file.getInputStream(entries.getValue(name)))
                    } catch (t: Throwable) {
                        return TempRootPackInspection.Rejected(
                            TempRootPackIssue.IoError,
                            t.message ?: t.javaClass.simpleName,
                        )
                    }
                    if (!actual.equals(expected, ignoreCase = true)) {
                        return TempRootPackInspection.Rejected(
                            TempRootPackIssue.ChecksumMismatch,
                            name + " expected=" + expected.take(12) + " actual=" + actual.take(12),
                        )
                    }
                }
            }

            val exploitSha = try {
                sha256(file.getInputStream(exploitEntry))
            } catch (t: Throwable) {
                return TempRootPackInspection.Rejected(
                    TempRootPackIssue.IoError,
                    t.message ?: t.javaClass.simpleName,
                )
            }

            return TempRootPackInspection.Ok(
                spec = spec,
                info = TempRootPackInfo(
                    archiveBytes = archive.length(),
                    contentBytes = total,
                    exploitBytes = exploitEntry.size,
                    exploitSha256 = exploitSha,
                    hasModule = entries.containsKey(TempRootPackFormat.MODULE),
                    hasKsud = entries.containsKey(TempRootPackFormat.KSUD),
                    hasSums = sumsEntry != null,
                ),
            )
        }
    }

    /**
     * 解析 pack.json。
     *
     * **字段缺失容忍**：family 与 kernelSuffix 必需；devices 缺省 = 该族注册表里的全部机型，
     * pageSize 缺省 4096，abi 缺省 arm64，entry 缺省 shell，label 缺省该族展示名。
     * 未知字段忽略（上游脚本以后加字段不会把包判死）。
     */
    fun parseSpec(json: String): TempRootSpecParse {
        val fields = TempRootJson.parseObject(json)
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.ManifestUnreadable)

        val familyId = fields["family"]?.stringOrNull()?.trim()
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.ManifestInvalid, "family 缺失")
        val family = TempRootFamily.fromId(familyId)
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.UnknownFamily, familyId)

        val suffixRaw = fields["kernelSuffix"]?.stringOrNull()?.trim()
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.ManifestInvalid, "kernelSuffix 缺失")
        val suffixRule = TempRootKernelRule.fromPackSuffix(suffixRaw)
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.KernelSuffixInvalid, suffixRaw)

        val registered = TempRootProfiles.byFamily(family)
        val devices = fields["devices"]?.stringListOrNull()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: registered?.codenames.orEmpty()

        val pageSize = fields["pageSize"]?.intOrNull() ?: TempRootProfiles.REQUIRED_PAGE_SIZE
        if (pageSize != TempRootProfiles.REQUIRED_PAGE_SIZE) {
            return TempRootSpecParse.Failed(TempRootPackIssue.PageSizeUnsupported, pageSize.toString())
        }

        val abi = fields["abi"]?.stringOrNull()?.trim()?.ifEmpty { null } ?: TempRootProfiles.REQUIRED_ABI
        if (!abi.equals("arm64", ignoreCase = true) && !TempRootAbi.Arm64.accepts(abi)) {
            return TempRootSpecParse.Failed(TempRootPackIssue.AbiUnsupported, abi)
        }

        val domainRaw = fields["entry"]?.stringOrNull()?.trim()?.ifEmpty { null } ?: "shell"
        val domain = TempRootEntryDomain.fromId(domainRaw)
            ?: return TempRootSpecParse.Failed(TempRootPackIssue.EntryDomainUnsupported, domainRaw)

        val label = fields["label"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: registered?.label
            ?: family.label

        return TempRootSpecParse.Ok(
            TempRootPackSpec(
                family = family,
                devices = devices,
                kernelSuffix = suffixRule.suffix,
                pageSize = pageSize,
                abi = abi,
                entry = domain,
                label = label,
                builtAt = fields["builtAt"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                ksudVariant = fields["ksudVariant"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    // ------------------------------------------------------------------ 解包

    /**
     * 解包到 [destDir]（packs/<family>/）。
     *
     * 只解 [TempRootPackFormat.allowed] 里的文件；写之前先清空目标目录（避免上一次的残留文件混进来），
     * 写的过程中按实际字节再卡一次上限；最后目录 chmod 700、可执行文件 chmod 755。
     */
    fun extract(
        archive: File,
        spec: TempRootPackSpec,
        destDir: File,
        chmodDir: (File) -> Unit = {},
        chmodFile: (File) -> Unit = {},
    ): TempRootPackExtraction {
        val zip = try {
            ZipFile(archive)
        } catch (t: Throwable) {
            return TempRootPackExtraction.Rejected(
                TempRootPackIssue.NotAnArchive,
                t.message ?: t.javaClass.simpleName,
            )
        }
        zip.use { file ->
            destDir.listFiles()?.forEach { stale -> if (stale.isFile) stale.delete() }
            if (!destDir.isDirectory && !destDir.mkdirs() && !destDir.isDirectory) {
                return TempRootPackExtraction.Rejected(TempRootPackIssue.IoError, "无法创建目录 " + destDir.name)
            }
            chmodDir(destDir)

            val written = mutableListOf<File>()
            var total = 0L
            var exploitSha = ""

            val names = listOf(
                TempRootPackFormat.MANIFEST,
                TempRootPackFormat.EXPLOIT,
                TempRootPackFormat.MODULE,
                TempRootPackFormat.KSUD,
                TempRootPackFormat.PROFILE,
                TempRootPackFormat.SUMS,
            )
            for (name in names) {
                val entry = file.getEntry(name) ?: continue
                val target = File(destDir, name)
                val digest = MessageDigest.getInstance("SHA-256")
                var bytes = 0L
                try {
                    file.getInputStream(entry).use { input ->
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                bytes += read
                                total += read
                                if (total > TempRootPackFormat.MAX_TOTAL_BYTES ||
                                    bytes > TempRootPackFormat.MAX_ENTRY_BYTES
                                ) {
                                    return TempRootPackExtraction.Rejected(
                                        TempRootPackIssue.TooLarge,
                                        name,
                                    )
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    return TempRootPackExtraction.Rejected(
                        TempRootPackIssue.IoError,
                        t.message ?: t.javaClass.simpleName,
                    )
                }
                if (name == TempRootPackFormat.EXPLOIT) {
                    exploitSha = digest.digest().toHex()
                }
                if (name in TempRootPackFormat.executables) chmodFile(target)
                written += target
            }

            if (written.none { it.name == TempRootPackFormat.EXPLOIT }) {
                return TempRootPackExtraction.Rejected(TempRootPackIssue.ExploitMissing)
            }

            return TempRootPackExtraction.Ok(
                dir = destDir,
                files = written,
                contentBytes = total,
                exploitSha256 = exploitSha,
                hasModule = file.getEntry(TempRootPackFormat.MODULE) != null,
                hasKsud = file.getEntry(TempRootPackFormat.KSUD) != null,
            )
        }
    }

    // ------------------------------------------------------------------ 工具

    /** 读文件 sha256（小写十六进制）。 */
    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    /** 读流 sha256（小写十六进制）。 */
    fun sha256(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHex()
    }

    /** 解析 SHA256SUMS（sha256 + 文件名，允许星号前缀与 # 注释）。 */
    fun parseSums(text: String): Map<String, String> {
        val sums = LinkedHashMap<String, String>()
        val separator = Regex("[ \\t]+")
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(separator, limit = 2)
            if (parts.size != 2) return@forEach
            val hash = parts[0].trim().lowercase()
            if (hash.length != 64 || !hash.all { it in "0123456789abcdef" }) return@forEach
            val name = parts[1].trim().removePrefix("*").trim()
            if (name.isEmpty()) return@forEach
            sums[name] = hash
        }
        return sums
    }

    /** ELF 头判定（前 [ELF_HEADER_BYTES] 字节即可）。 */
    fun checkElf(header: ByteArray): TempRootElf {
        if (header.size < 20) return TempRootElf.NotElf
        if (header[0] != 0x7F.toByte() || header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
        ) {
            return TempRootElf.NotElf
        }
        if (header[4] != 2.toByte()) return TempRootElf.NotElf64
        if (header[5] != 1.toByte()) return TempRootElf.NotElf64
        val machine = (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
        return if (machine == 0xB7) TempRootElf.Aarch64 else TempRootElf.OtherMachine
    }

    /** 文件名是否合规（扁平、无穿越）。 */
    fun isSafeName(name: String): Boolean {
        if (name.isEmpty() || name.length > 64) return false
        if (name.contains("..") || name.startsWith("/") || name.contains('\\') || name.contains(':')) {
            return false
        }
        return name.all { ch ->
            (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') ||
                ch == '.' || ch == '-' || ch == '_'
        }
    }

    /** 删除已导入包的目录内容（清单条目由 [TempRootPacks.remove] 负责）。 */
    fun deleteInstalled(packRoot: File, family: String): Boolean {
        val dir = File(packRoot, family)
        dir.listFiles()?.forEach { file -> runCatching { file.delete() } }
        return runCatching { !dir.exists() || dir.delete() }.getOrDefault(false)
    }

    /** 中央目录里的符号链接条目名（读不到就返回空集，不阻断导入）。 */
    fun symlinkNames(archive: File): Set<String> = runCatching {
        val entries = readCentralDirectory(archive) ?: return@runCatching emptySet<String>()
        entries.filter { (it.mode and 0xF000) == 0xA000 }.map { it.name }.toSet()
    }.getOrDefault(emptySet())

    /** 中央目录条目：文件名 + unix 模式。 */
    private class CentralEntry(val name: String, val mode: Int)

    /** 读 zip 中央目录（EOCD → 条目表）；任何异常返回 null。 */
    private fun readCentralDirectory(archive: File): List<CentralEntry>? = runCatching {
        RandomAccessFile(archive, "r").use { raf ->
            val length = raf.length()
            if (length < 22L) return@use null
            val tailSize = minOf(length, 256L * 1024L).toInt()
            val tail = ByteArray(tailSize)
            raf.seek(length - tailSize)
            raf.readFully(tail)

            val eocd = findEndOfCentralDirectory(tail) ?: return@use null
            val cdSize = readU32(tail, eocd + 12)
            val cdOffset = readU32(tail, eocd + 16)
            if (cdSize <= 0L || cdOffset < 0L || cdOffset + cdSize > length) return@use null

            val buffer = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(buffer)

            val result = mutableListOf<CentralEntry>()
            var cursor = 0
            while (cursor + 46 <= buffer.size && readU32(buffer, cursor) == 0x02014b50L) {
                val nameLength = readU16(buffer, cursor + 28)
                val extraLength = readU16(buffer, cursor + 30)
                val commentLength = readU16(buffer, cursor + 32)
                val external = readU32(buffer, cursor + 38)
                val nameStart = cursor + 46
                if (nameLength <= 0 || nameStart + nameLength > buffer.size) break
                val name = String(buffer, nameStart, nameLength, Charsets.UTF_8)
                val mode = ((external ushr 16) and 0xFFFF).toInt()
                result += CentralEntry(name, mode)
                cursor = nameStart + nameLength + extraLength + commentLength
            }
            result
        }
    }.getOrNull()

    /** 从尾部字节里找 EOCD（签名 0x06054b50）。 */
    private fun findEndOfCentralDirectory(buffer: ByteArray): Int? {
        var index = buffer.size - 22
        while (index >= 0) {
            if (readU32(buffer, index) == 0x06054b50L) return index
            index--
        }
        return null
    }

    private fun readU16(buffer: ByteArray, offset: Int): Int {
        if (offset + 2 > buffer.size) return -1
        return (buffer[offset].toInt() and 0xFF) or ((buffer[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32(buffer: ByteArray, offset: Int): Long {
        if (offset + 4 > buffer.size) return -1
        return (buffer[offset].toLong() and 0xFF) or
            ((buffer[offset + 1].toLong() and 0xFF) shl 8) or
            ((buffer[offset + 2].toLong() and 0xFF) shl 16) or
            ((buffer[offset + 3].toLong() and 0xFF) shl 24)
    }
}

/** 字节 → 小写十六进制（顶层扩展：包内多处用，单测也能直接断言）。 */
fun ByteArray.toHex(): String {
    val chars = CharArray(this.size * 2)
    val digits = "0123456789abcdef"
    for (index in this.indices) {
        val value = this[index].toInt() and 0xFF
        chars[index * 2] = digits[value ushr 4]
        chars[index * 2 + 1] = digits[value and 0x0F]
    }
    return String(chars)
}
