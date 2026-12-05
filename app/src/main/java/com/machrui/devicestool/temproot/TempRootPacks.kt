package com.machrui.devicestool.temproot

import java.io.File

/**
 * 已导入链路包的清单与运行前复核（纯 JVM，可单测）。
 *
 * 清单存在 SharedPreferences（生产实现 [TempRootPrefsPackStore]），**只记元数据**：
 * family / label / size / importedAt / sha256 + 复核需要的内核后缀与机型清单；
 * 真正的文件在 `filesDir/temproot/packs/<family>/`。
 *
 * 为什么清单里必须留 sha256 与 kernelSuffix：
 *  - `sha256`：运行前复核「包里的 exploit 没被换过」（用户可能在文件管理器里替换过）；
 *  - `kernelSuffix`：运行前复核「这条链路仍然适配当前 uname -r」（升级系统后包就作废了）。
 * 任何一项对不上都拒绝运行，而不是「尽力试一下」。
 */

/** 已导入链路包的清单条目。 */
data class TempRootPackManifest(
    /** 机型族 id（`prague` / `xring` …）。 */
    val family: String,
    /** 展示名（来自 pack.json 的 label）。 */
    val label: String,
    /** 解压后总字节数。 */
    val sizeBytes: Long,
    /** 压缩包体积。 */
    val archiveBytes: Long,
    /** 导入时间（毫秒）。 */
    val importedAt: Long,
    /** exploit 的 sha256（小写十六进制），运行前复核用。 */
    val sha256: String,
    /** 支持的机型代号。 */
    val devices: List<String>,
    /** uname -r 后缀（`-abogki536749445-4k`）。 */
    val kernelSuffix: String,
    val pageSize: Int,
    val abi: String,
    val entry: String,
    val builtAt: String? = null,
    val ksudVariant: String? = null,
    /** 包内是否带 ksu.ko（缺省时页面提示「需自备 .ko」）。 */
    val hasModule: Boolean = false,
    /** 包内是否带 ksud（缺省时页面提示「需自备 ksud」）。 */
    val hasKsud: Boolean = false,
    /** 导入时的原始文件名。 */
    val sourceName: String? = null,
) {
    /** 对应的机型族（未知返回 null）。 */
    val familyEnum: TempRootFamily? get() = TempRootFamily.fromId(family)

    /** 展示名：label 为空时回落到族的展示名。 */
    val displayName: String get() = label.ifBlank { familyEnum?.label ?: family }

    /**
     * 是否缺少 ksud / .ko（页面提示「需自备」）。
     *
     * 只有注册表里声明要 module / ksud 的族才谈得上「缺」：RealCred（pyb110）两个都不需要，
     * 缺了也不能提示「需自备」。
     */
    val missingKsuFiles: Boolean
        get() {
            val entry = familyEnum?.let { TempRootProfiles.byFamily(it) }
            val needsKsuFiles = entry == null || entry.module != null || entry.ksud != null
            return needsKsuFiles && (!hasModule || !hasKsud)
        }
}

/** 清单存储抽象（生产 = SharedPreferences；单测 = [TempRootMemoryPackStore]）。 */
interface TempRootPackStore {

    /** 读一个键；不存在返回 null。 */
    fun read(key: String): String?

    /** 写一个键。 */
    fun write(key: String, value: String)

    /** 删一个键。 */
    fun remove(key: String)

    /** 以 [prefix] 开头的键。 */
    fun keys(prefix: String): List<String>
}

/** 单测 / 预览用的内存实现。 */
class TempRootMemoryPackStore(initial: Map<String, String> = emptyMap()) : TempRootPackStore {

    private val map = LinkedHashMap<String, String>(initial)

    /** 便于断言「真的写进去了」。 */
    val snapshot: Map<String, String> get() = map.toMap()

    override fun read(key: String): String? = map[key]

    override fun write(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }

    override fun keys(prefix: String): List<String> = map.keys.filter { it.startsWith(prefix) }
}

/** 链路来源：内置（APK assets）或已导入的链路包。 */
sealed interface TempRootChainSource {

    /** 内置包（只有 `pyb110-61821` 有）。 */
    data object Builtin : TempRootChainSource

    /** 已导入的链路包。 */
    data class Imported(val manifest: TempRootPackManifest) : TempRootChainSource

    /** 日志 / 页面用的短名。 */
    val label: String
        get() = when (this) {
            Builtin -> "builtin"
            is Imported -> manifest.family
        }

    /** 日志 / 页面用的完整说明。 */
    val display: String
        get() = when (this) {
            Builtin -> "内置包（APK assets）"
            is Imported -> "已导入包 " + manifest.family + "（" + manifest.displayName + "）"
        }
}

/** 当前设备能否跑起来：把「profile 命中」与「有没有包」合成一个结论。 */
sealed interface TempRootReadiness {

    /** 可以跑：[source] 是内置包或已导入包。 */
    data class Ready(val entry: TempRootEntry, val source: TempRootChainSource) : TempRootReadiness

    /** 命中机型族，但需要用「导入链路包」才能跑。 */
    data class NeedsPack(val entry: TempRootEntry) : TempRootReadiness

    /** 上游只有源码，本应用不提供链路。 */
    data class SourceOnly(val entry: TempRootEntry) : TempRootReadiness

    /** 是否可以直接点「开始」。 */
    val isReady: Boolean get() = this is Ready
}

/** 清单的读写（SharedPreferences 键 = `temproot.pack.<family>`）。 */
class TempRootPacks(private val store: TempRootPackStore) {

    companion object {

        /** 键前缀。 */
        const val PREFIX: String = "temproot.pack."

        /** family → 存储键。 */
        fun key(family: String): String = PREFIX + family

        /** 清单 → JSON（固定字段顺序，便于人眼核对）。 */
        fun encode(manifest: TempRootPackManifest): String {
            val fields = linkedMapOf<String, TempRootJson.Value>(
                "family" to TempRootJson.str(manifest.family),
                "label" to TempRootJson.str(manifest.label),
                "size" to TempRootJson.num(manifest.sizeBytes),
                "archiveBytes" to TempRootJson.num(manifest.archiveBytes),
                "importedAt" to TempRootJson.num(manifest.importedAt),
                "sha256" to TempRootJson.str(manifest.sha256),
                "devices" to TempRootJson.arr(manifest.devices.map { TempRootJson.str(it) }),
                "kernelSuffix" to TempRootJson.str(manifest.kernelSuffix),
                "pageSize" to TempRootJson.num(manifest.pageSize.toLong()),
                "abi" to TempRootJson.str(manifest.abi),
                "entry" to TempRootJson.str(manifest.entry),
                "hasModule" to TempRootJson.bool(manifest.hasModule),
                "hasKsud" to TempRootJson.bool(manifest.hasKsud),
            )
            manifest.builtAt?.takeIf { it.isNotBlank() }?.let { fields["builtAt"] = TempRootJson.str(it) }
            manifest.ksudVariant?.takeIf { it.isNotBlank() }
                ?.let { fields["ksudVariant"] = TempRootJson.str(it) }
            manifest.sourceName?.takeIf { it.isNotBlank() }
                ?.let { fields["sourceName"] = TempRootJson.str(it) }
            return TempRootJson.write(TempRootJson.obj(*fields.toList().toTypedArray()))
        }

        /** JSON → 清单（字段缺失容忍；family 缺失或非法返回 null）。 */
        fun decode(text: String): TempRootPackManifest? {
            val fields = TempRootJson.parseObject(text) ?: return null
            val family = fields["family"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return TempRootPackManifest(
                family = family,
                label = fields["label"]?.stringOrNull()?.trim().orEmpty(),
                sizeBytes = fields["size"]?.longOrNull() ?: 0L,
                archiveBytes = fields["archiveBytes"]?.longOrNull() ?: 0L,
                importedAt = fields["importedAt"]?.longOrNull() ?: 0L,
                sha256 = fields["sha256"]?.stringOrNull()?.trim().orEmpty(),
                devices = fields["devices"]?.stringListOrNull().orEmpty(),
                kernelSuffix = fields["kernelSuffix"]?.stringOrNull()?.trim().orEmpty(),
                pageSize = fields["pageSize"]?.intOrNull() ?: TempRootProfiles.REQUIRED_PAGE_SIZE,
                abi = fields["abi"]?.stringOrNull()?.trim().orEmpty()
                    .ifEmpty { TempRootProfiles.REQUIRED_ABI },
                entry = fields["entry"]?.stringOrNull()?.trim().orEmpty().ifEmpty { "shell" },
                builtAt = fields["builtAt"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                ksudVariant = fields["ksudVariant"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                hasModule = fields["hasModule"]?.booleanOrNull() ?: false,
                hasKsud = fields["hasKsud"]?.booleanOrNull() ?: false,
                sourceName = fields["sourceName"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        /**
         * 「profile 命中 + 有没有包」→ 能否直接跑。
         *
         * 内置族直接 Ready；外部族要在清单里找到同族的包；源码族永远 SourceOnly。
         */
        fun readiness(entry: TempRootEntry, packs: List<TempRootPackManifest>): TempRootReadiness =
            when {
                entry.isSourceOnly -> TempRootReadiness.SourceOnly(entry)
                entry.isBuiltin -> TempRootReadiness.Ready(entry, TempRootChainSource.Builtin)
                else -> {
                    val pack = packs.firstOrNull { it.family == entry.family.id }
                    if (pack != null) {
                        TempRootReadiness.Ready(entry, TempRootChainSource.Imported(pack))
                    } else {
                        TempRootReadiness.NeedsPack(entry)
                    }
                }
            }
    }

    /** 全部已导入包（按 family 去重；解析失败的条目会被跳过）。 */
    fun list(): List<TempRootPackManifest> =
        store.keys(PREFIX).sorted().mapNotNull { key -> store.read(key)?.let { decode(it) } }

    /** 按族取包。 */
    fun find(family: String): TempRootPackManifest? =
        store.read(key(family))?.let { decode(it) }

    /** 写入（同族覆盖：重新导入即替换）。 */
    fun put(manifest: TempRootPackManifest) {
        store.write(key(manifest.family), encode(manifest))
    }

    /** 删除清单条目；返回是否真的删掉了。 */
    fun remove(family: String): Boolean {
        if (store.read(key(family)) == null) return false
        store.remove(key(family))
        return true
    }

    /** 清理所有非法键（family 已不在注册表里的历史条目）。 */
    fun prune(): List<String> {
        val removed = mutableListOf<String>()
        store.keys(PREFIX).forEach { key ->
            val text = store.read(key) ?: return@forEach
            val manifest = decode(text)
            if (manifest == null || manifest.familyEnum == null) {
                store.remove(key)
                removed += key.removePrefix(PREFIX)
            }
        }
        return removed
    }

    /** 当前设备能否直接跑（读一遍清单）。 */
    fun readiness(entry: TempRootEntry): TempRootReadiness = readiness(entry, list())
}

/**
 * 运行前复核：包还在不在、内容有没有被换掉、内核还对不对得上。
 *
 * 这就是需求里的「第三次门禁」——**每次点开始都要重跑一遍**，不能只信导入时的那次校验。
 */
object TempRootPackVerify {

    /** 复核结果。 */
    sealed interface Outcome {

        /** 通过：[exploit] 是可以直接执行的入口。 */
        data class Ok(
            val dir: File,
            val exploit: File,
            val module: File?,
            val ksud: File?,
            /** 该链路声明要一并使用的附加文件（如 RealCred 的 profile.json）。 */
            val extras: List<File> = emptyList(),
        ) : Outcome

        /** 不通过：[issue] 是分类，[detail] 是具体到文件 / 字段的说明。 */
        data class Rejected(val issue: TempRootPackIssue, val detail: String = "") : Outcome
    }

    /**
     * 复核一个已导入包。
     *
     * @param entry 命中的 profile
     * @param manifest 清单里记录的包
     * @param packRoot `filesDir/temproot/packs`
     * @param kernelRelease 当前 `uname -r`
     * @param hasher 取文件 sha256（单测注入假实现，避免大文件）
     */
    fun verify(
        entry: TempRootEntry,
        manifest: TempRootPackManifest,
        packRoot: File,
        kernelRelease: String,
        hasher: (File) -> String = TempRootPack::sha256,
    ): Outcome {
        if (manifest.family != entry.family.id) {
            return Outcome.Rejected(
                TempRootPackIssue.ManifestInvalid,
                "family=" + manifest.family + " 与当前族 " + entry.family.id + " 不一致",
            )
        }
        val suffix = manifest.kernelSuffix.trim()
        if (suffix.isEmpty() || !kernelRelease.trim().endsWith(suffix)) {
            return Outcome.Rejected(
                TempRootPackIssue.KernelSuffixInvalid,
                "包的内核后缀 " + suffix + " 与当前 uname -r " + kernelRelease + " 不匹配",
            )
        }
        if (manifest.pageSize != entry.pageSize) {
            return Outcome.Rejected(TempRootPackIssue.PageSizeUnsupported, manifest.pageSize.toString())
        }
        val dir = File(packRoot, manifest.family)
        if (!dir.isDirectory) {
            return Outcome.Rejected(TempRootPackIssue.ManifestMissing, "目录不存在：" + dir.absolutePath)
        }
        val exploit = File(dir, entry.exploit ?: TempRootPackFormat.EXPLOIT)
        if (!exploit.isFile) {
            return Outcome.Rejected(TempRootPackIssue.ExploitMissing, exploit.name)
        }
        if (manifest.sha256.isNotBlank()) {
            val actual = hasher(exploit)
            if (!actual.equals(manifest.sha256, ignoreCase = true)) {
                return Outcome.Rejected(
                    TempRootPackIssue.ChecksumMismatch,
                    exploit.name + " expected=" + manifest.sha256.take(12) + " actual=" + actual.take(12),
                )
            }
        }
        val module = entry.module?.let { File(dir, it) }?.takeIf { it.isFile }
        val ksud = entry.ksud?.let { File(dir, it) }?.takeIf { it.isFile }
        // 这条链路声明要一并使用的附加文件（如 RealCred 的 profile.json）：缺一个就拒绝，
        // 否则要等到二进制跑起来才发现读不到配置。
        val extras = mutableListOf<File>()
        for (name in entry.extras) {
            val file = File(dir, name)
            if (!file.isFile) {
                return Outcome.Rejected(TempRootPackIssue.ExtraMissing, name)
            }
            extras += file
        }
        return Outcome.Ok(dir = dir, exploit = exploit, module = module, ksud = ksud, extras = extras)
    }
}
