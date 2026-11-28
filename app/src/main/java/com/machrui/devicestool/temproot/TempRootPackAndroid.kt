package com.machrui.devicestool.temproot

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * 「导入链路包」的 Android 胶水：SAF 选文件 → 落到缓存 → [TempRootPack.inspect] 校验 →
 * [TempRootPack.extract] 解到 `filesDir/temproot/packs/<family>/` → 收紧权限 → 写清单。
 *
 * **不执行任何东西**：整个流程只有读文件、校验、写文件、chmod。真正执行要等用户在页面上
 * 点「开始」并二次确认（[TempRootRunner.execute]）。
 *
 * 纯逻辑（zip 结构、pack.json、ELF 头、SHA256SUMS、路径穿越）都在 [TempRootPack] 里，
 * 能直接在纯 JVM 单测里跑；本文件只负责 ContentResolver / 缓存目录 / 权限这几件事。
 */
class TempRootPackImporter(
    private val context: Context,
    private val packs: TempRootPacks,
    /** `filesDir/temproot/packs`。 */
    private val packRoot: File,
    /** 墙钟（单测可注入固定值）。 */
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** 导入一个 `content://` 链路包。 */
    fun import(uri: Uri): TempRootImportResult {
        val temp = File(context.cacheDir, TEMP_NAME)
        return try {
            val copyIssue = copyToCache(uri, temp)
            if (copyIssue != null) {
                TempRootImportResult.Rejected(copyIssue, "读取所选文件失败或超过体积上限")
            } else {
                install(temp, sourceName = uri.lastPathSegment?.substringAfterLast('/'))
            }
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }

    /**
     * 已落地的临时文件 → 安装（校验 → 解包 → 清单）。
     *
     * 单独抽出来是为了让「校验 + 安装」这条链路可以在纯 JVM 里跑（不需要 Uri / ContentResolver）。
     */
    fun install(archive: File, sourceName: String? = null): TempRootImportResult {
        val inspection = TempRootPack.inspect(archive)
        val ok = when (inspection) {
            is TempRootPackInspection.Rejected ->
                return TempRootImportResult.Rejected(inspection.issue, inspection.detail)

            is TempRootPackInspection.Ok -> inspection
        }
        val spec = ok.spec
        val destDir = File(packRoot, spec.family.id)
        val extraction = TempRootPack.extract(
            archive = archive,
            spec = spec,
            destDir = destDir,
            chmodDir = { dir -> TempRootPackChmod.restrictDir(dir) },
            chmodFile = { file -> TempRootPackChmod.executable(file) },
        )
        val extracted = when (extraction) {
            is TempRootPackExtraction.Rejected ->
                return TempRootImportResult.Rejected(extraction.issue, extraction.detail)

            is TempRootPackExtraction.Ok -> extraction
        }

        val manifest = TempRootPackManifest(
            family = spec.family.id,
            label = spec.label,
            sizeBytes = extracted.contentBytes,
            archiveBytes = ok.info.archiveBytes,
            importedAt = clock(),
            sha256 = extracted.exploitSha256.ifBlank { ok.info.exploitSha256 },
            devices = spec.devices,
            kernelSuffix = spec.kernelSuffix,
            pageSize = spec.pageSize,
            abi = spec.abi,
            entry = spec.entry.label,
            builtAt = spec.builtAt,
            ksudVariant = spec.ksudVariant,
            hasModule = extracted.hasModule,
            hasKsud = extracted.hasKsud,
            sourceName = sourceName,
        )
        packs.put(manifest)
        return TempRootImportResult.Ok(manifest)
    }

    /** 删除一个已导入包（目录 + 清单条目）。 */
    fun delete(family: String): Boolean {
        val removedDir = TempRootPack.deleteInstalled(packRoot, family)
        val removedEntry = packs.remove(family)
        return removedDir || removedEntry
    }

    /** 复制到缓存，边拷边卡体积上限；失败返回具体 issue。 */
    private fun copyToCache(uri: Uri, target: File): TempRootPackIssue? {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return TempRootPackIssue.IoError
        var total = 0L
        input.use { source ->
            target.outputStream().use { sink ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > TempRootPackFormat.MAX_ARCHIVE_BYTES) {
                        return TempRootPackIssue.TooLarge
                    }
                    sink.write(buffer, 0, read)
                }
            }
        }
        return null
    }

    private companion object {
        /** 缓存里的临时文件名（每次导入前覆盖）。 */
        const val TEMP_NAME: String = "temproot-import.tmp"
    }
}

/** 导入结果。 */
sealed interface TempRootImportResult {

    /** 成功：清单已经写进 [TempRootPacks]。 */
    data class Ok(val manifest: TempRootPackManifest) : TempRootImportResult

    /** 失败：[issue] 是分类，[detail] 是具体文件名 / 字段 / 校验值。 */
    data class Rejected(val issue: TempRootPackIssue, val detail: String = "") : TempRootImportResult
}
