package com.machrui.devicestool.temproot.payload

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import java.io.File

/**
 * 载荷库的 Android 胶水：**扫目录 + 导入载荷包**（逻辑都在纯 JVM 层，这里只碰
 * ContentResolver / filesDir）。
 *
 * 目录布局：
 *
 * ```
 * filesDir/temproot/
 *  ├── payloads/                        ← 载荷库目录（也放 payloads.json）
 *  │   ├── libksu_xxx.so
 *  │   ├── payloads.json
 *  │   └── vivo-2026-11/                ← 一个导入包（[PayloadSourceKind.ImportedPack]）
 *  │       ├── payloads.json
 *  │       └── libksu_vivo_neon10pp_6657_a.so
 *  └── packs/                           ← 链路包（TempRootPack，另一套格式，别混）
 * ```
 *
 * **内置载荷（v2.10）**：APK 里随包发布 118 个 KSuRoot 的 `libksu_*.so`（Apache-2.0，
 * 清单 `assets/temproot/payloads.json`，逐条带 sha256）。它们与导入包走**同一条**索引 / 匹配 /
 * 执行路径，区别只有两处：
 *  - 建索引时读清单（不读 15.7 MB 字节，启动不为体积付出代价）；
 *  - 取字节时走 [AssetManager]（`assets/temproot/payloads/<file>`）。
 *
 * 除内置之外，这个类只会读用户在文件管理器里放进来的东西、或用户显式导入的 `.dtpack`。
 */
class PayloadLibraryStore(
    context: Context,
    /** 载荷库根目录（生产 = `filesDir/temproot/payloads`；单测可注入临时目录）。 */
    private val root: File = File(context.filesDir, TempRootAssetsDir + "/" + PayloadLibrary.LIBRARY_DIR),
    /** APK assets（内置载荷清单与字节；单测可注入假的）。 */
    private val assets: AssetManager = context.assets,
) {

    companion object {
        /** `filesDir` 下临时 Root 的总目录名（与 `TempRootAssets.ROOT_DIR` 一致）。 */
        private const val TempRootAssetsDir: String = "temproot"

        /** 导入时先落到的应用缓存文件名。 */
        private const val TEMP_NAME: String = "payload-import.dtpack"

        /** 单个文件读取上限（超过就不读进内存，直接判「超过体积上限」）。 */
        private const val MAX_READ_BYTES: Long = PayloadLibrary.MAX_ENTRY_BYTES

        /** 执行前的暂存目录：`filesDir/temproot/payloads/run/<id>`（跑完就删）。 */
        fun stageDir(context: Context, entryId: String): File {
            val safe = entryId.replace('/', '-').replace("..", "-")
            return File(File(File(context.filesDir, "temproot"), PayloadLibrary.LIBRARY_DIR), "run").let {
                File(it, safe)
            }
        }
    }

    /** 载荷库根目录。 */
    fun libraryRoot(): File = root

    /**
     * **启动时的完整索引**：内置载荷（assets）+ 载荷库目录 + 每个导入包目录。
     *
     * 顺序即优先级：**内置在前**，其后是载荷库目录（用户手动放的文件优先于导入包里的同名副本）。
     * 去重规则见 [PayloadLibrary.withBuiltin]。
     */
    fun scan(): PayloadIndex = PayloadLibrary.withBuiltin(builtin(), scanImported())

    /**
     * 读内置清单（`assets/temproot/payloads.json`）。
     *
     * 读不到 / 解析失败一律返回空表：内置载荷是**加分项**，不该因为它把整页变成不可用
     * （此时页面照旧显示用户导入的载荷，只是「内置 0 个」）。
     */
    fun builtin(): BuiltinPayloads {
        val text = runCatching {
            assets.open(TempRootAssetsDir + "/" + PayloadBuiltin.ASSET_DIR + "/" + PayloadBuiltin.MANIFEST)
                .use { it.readBytes() }
                .toString(Charsets.UTF_8)
        }.getOrNull() ?: return PayloadBuiltin.empty()
        return PayloadBuiltin.parse(text)
    }

    /**
     * 扫描用户导入的载荷：载荷库目录 + 每个导入包目录。
     *
     * 顺序即优先级：**载荷库目录在前**（用户手动放的文件优先于导入包里的同名副本）。
     */
    fun scanImported(): PayloadIndex {
        if (!root.isDirectory) return PayloadLibrary.empty()
        val dirs = mutableListOf<PayloadDir>()
        val tooLarge = mutableListOf<PayloadRejection>()

        dirs += PayloadDir(
            kind = PayloadSourceKind.LibraryDir,
            label = PayloadSourceKind.LibraryDir.label,
            files = readFiles(root, tooLarge),
            manifest = PayloadManifest.parse(readManifestText(root)),
        )
        root.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            ?.forEach { sub ->
                dirs += PayloadDir(
                    kind = PayloadSourceKind.ImportedPack,
                    label = PayloadSourceKind.ImportedPack.label + " · " + sub.name,
                    files = readFiles(sub, tooLarge),
                    manifest = PayloadManifest.parse(readManifestText(sub)),
                )
            }

        val index = PayloadLibrary.index(dirs)
        return if (tooLarge.isEmpty()) index else index.copy(rejections = index.rejections + tooLarge)
    }

    /**
     * 导入一个载荷包。
     *
     * 只做「读 → 校验 → 解包 → 写清单」，**不执行任何东西**。
     */
    fun import(context: Context, uri: Uri): PayloadPackImportResult {
        val temp = File(context.cacheDir, TEMP_NAME)
        return try {
            val copied = copyToCache(context, uri, temp)
            if (copied != null) {
                PayloadPackImportResult.Rejected(copied, "读取所选文件失败或超过体积上限")
            } else {
                install(temp)
            }
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }

    /** 已落地的临时文件 → 校验 → 解包到 `payloads/<packId>/`。 */
    fun install(archive: File): PayloadPackImportResult {
        val inspection = PayloadPack.inspect(archive)
        val spec = when (inspection) {
            is PayloadPackInspection.Rejected ->
                return PayloadPackImportResult.Rejected(inspection.issue, inspection.detail)

            is PayloadPackInspection.Ok -> inspection.spec
        }
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
            return PayloadPackImportResult.Rejected(PayloadPackIssue.IoError, "无法创建载荷库目录")
        }
        val destDir = File(root, spec.packId)
        return when (val extracted = PayloadPack.extract(archive, spec, destDir)) {
            is PayloadPackExtract.Failed ->
                PayloadPackImportResult.Rejected(extracted.issue, extracted.detail)

            is PayloadPackExtract.Ok -> PayloadPackImportResult.Ok(
                packId = spec.packId,
                label = spec.label,
                fileCount = extracted.files.size,
                totalBytes = extracted.totalBytes,
                archiveBytes = spec.archiveBytes,
            )
        }
    }

    /** 删掉一个导入包目录（载荷库目录本身不删）。 */
    fun delete(packId: String): Boolean {
        if (packId.isBlank() || packId.contains('/') || packId.contains("..")) return false
        val dir = File(root, packId)
        if (!dir.isDirectory) return false
        return dir.deleteRecursively()
    }

    /**
     * 读一条载荷的字节（执行前复核 sha256 用）。
     *
     * 来源可能是载荷库目录，也可能是导入包目录：按 [PayloadEntry.source] 反推目录。
     */
    fun read(entry: PayloadEntry): ByteArray? {
        // 内置载荷：字节在 APK 里，走 AssetManager（路径与打包位置一致）
        if (entry.source.kind == PayloadSourceKind.Builtin) {
            return runCatching {
                assets.open(TempRootAssetsDir + "/" + PayloadBuiltin.ASSET_DIR + "/" + entry.source.fileName)
                    .use { it.readBytes() }
            }.getOrNull()
        }
        val dir = when (entry.source.kind) {
            PayloadSourceKind.Builtin -> return null
            PayloadSourceKind.LibraryDir -> root
            PayloadSourceKind.ImportedPack -> {
                val packId = entry.source.label.substringAfterLast(" · ")
                File(root, packId)
            }
        }
        val file = File(dir, entry.source.fileName)
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    /** 已导入的包目录名（页面「已导入的载荷包」那一栏）。 */
    fun packIds(): List<String> =
        root.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty()

    private fun readFiles(dir: File, tooLarge: MutableList<PayloadRejection>): List<PayloadFile> {
        val files = mutableListOf<PayloadFile>()
        dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.name == PayloadLibrary.MANIFEST) return@forEach
            if (file.length() > MAX_READ_BYTES) {
                tooLarge += PayloadRejection(
                    fileName = file.name,
                    sourceLabel = dir.name,
                    issue = PayloadIndexIssue.TooLarge,
                    detail = PayloadEntry.formatSize(file.length()),
                )
                return@forEach
            }
            // 读不动（权限 / 被删）就当没有：索引层会记录「不是 ELF」或直接不列
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
            files += PayloadFile(file.name, bytes)
        }
        return files
    }

    private fun readManifestText(dir: File): String {
        val manifest = File(dir, PayloadLibrary.MANIFEST)
        if (!manifest.isFile) return ""
        return runCatching { manifest.readText() }.getOrDefault("")
    }

    /** SAF → 缓存；返回 null 表示成功，否则是拒绝原因。 */
    private fun copyToCache(context: Context, uri: Uri, target: File): PayloadPackIssue? {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return PayloadPackIssue.IoError
        return input.use { source ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read.toLong()
                    if (total > PayloadPackFormat.MAX_ARCHIVE_BYTES) {
                        return@use PayloadPackIssue.TooLarge
                    }
                    output.write(buffer, 0, read)
                }
                null
            }
        }
    }
}

/** 导入结果。 */
sealed interface PayloadPackImportResult {

    /** 成功：[packId] 是解包目录名。 */
    data class Ok(
        val packId: String,
        val label: String,
        val fileCount: Int,
        val totalBytes: Long,
        val archiveBytes: Long = 0L,
    ) : PayloadPackImportResult

    /** 拒绝。 */
    data class Rejected(val issue: PayloadPackIssue, val detail: String = "") : PayloadPackImportResult
}
