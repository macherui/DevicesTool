package com.machrui.devicestool.flash

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 刷机脚本的 **Android 侧执行器**：SAF 目录授权、镜像扫描、脚本落盘、脚本执行。
 *
 * 纯逻辑（扫描规则 / 脚本内容 / 文件名）都在 [FlashScript] 里，这一层只负责「和系统打交道」：
 *
 *  - 目录授权走 `ActivityResultContracts.OpenDocumentTree`（[scan] / [writeScript] 收 tree uri）；
 *  - 扫描用 [DocumentFile] 列出文件名，再把**文件系统路径**从 document id 解析出来
 *    （`primary:Download/flash` → `/storage/emulated/0/Download/flash`）—— shell 里的 dd 只认路径；
 *  - 脚本写回用户选的目录（[DocumentsContract.createDocument]），失败回退到应用外部目录；
 *  - 执行两条路径：Devices Tool 生成的脚本（带 `# DevicesTool:line-mode`）逐行分派，
 *    `fastboot ...` 走 [TerminalRunner] 的内置 USB 客户端（C-to-C 场景不需要 fastboot 二进制）；
 *    用户自己的脚本整份交给 root shell（su -c "sh <file>"），输出逐行回传。
 */
class FlashScriptRunner(
    private val context: Context,
    private val rootAvailable: () -> Boolean = { false },
) {

    /** 读到的脚本上限：再大的「刷机脚本」也不该在这个页面里跑，避免 OOM。 */
    private companion object {
        const val MAX_SCRIPT_BYTES = 1L * 1024 * 1024
        const val SCRIPT_TIMEOUT_MS = 600_000L
    }

    private val resolver get() = context.contentResolver

    /** 选中文件的展示名（取不到时用 uri 尾段）。 */
    fun displayName(uri: Uri): String {
        val queried = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    /**
     * 读取用户选中的 .sh。
     *
     * 逐块读到 [MAX_SCRIPT_BYTES] 为止（不用 readNBytes：那是 API 33+ 的方法，
     * minSdk 24 的老机器上会 NoSuchMethodError）；超过上限返回 null。
     */
    fun readScript(uri: Uri): String? = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_SCRIPT_BYTES) return null
                out.write(buffer, 0, read)
            }
            String(out.toByteArray(), Charsets.UTF_8)
        }
    }.getOrNull()

    /** tree uri → 文件系统路径（解析不了返回 null）。 */
    fun treePath(treeUri: Uri): String? = runCatching {
        FlashScript.safDocumentIdToPath(DocumentsContract.getTreeDocumentId(treeUri))
    }.getOrNull()

    /** 目录的展示名。 */
    fun treeName(treeUri: Uri): String =
        runCatching { DocumentFile.fromTreeUri(context, treeUri)?.name }.getOrNull()
            ?: treeUri.lastPathSegment?.substringAfterLast('/').orEmpty()

    /**
     * 扫描目录里的 `*.img`，按 [table] 匹配分区并补上文件系统路径。
     *
     * @param skipMi 是否在扫描阶段就丢掉 mi_ 镜像（生成阶段也会按选项再过滤一次）
     */
    fun scan(treeUri: Uri, table: List<String>, skipMi: Boolean = false): ScanReport {
        val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
        val files = runCatching { root?.listFiles()?.filter { it.isFile } }.getOrNull() ?: emptyList()
        val names = files.mapNotNull { it.name }
        val report = FlashScript.scanReport(names, table, skipMi)
        if (report.entries.isEmpty()) return report
        // 文件名 → 真实路径（document id 里的相对路径比「tree 路径 + 名字」更可靠）
        val paths = HashMap<String, String?>(files.size)
        files.forEach { file ->
            val name = file.name ?: return@forEach
            paths[name] = runCatching {
                FlashScript.safDocumentIdToPath(DocumentsContract.getDocumentId(file.uri))
            }.getOrNull()
        }
        val fallback = treePath(treeUri)
        val entries = report.entries.map { entry ->
            val path = paths[entry.fileName]
                ?: fallback?.let { it.trimEnd('/') + "/" + entry.fileName }
                ?: entry.fileName
            entry.copy(path = path)
        }
        return report.copy(entries = entries)
    }

    /** 扫描一个普通目录（回退路径 / 测试用）。 */
    fun scanDirectory(dir: File, table: List<String>, skipMi: Boolean = false): ScanReport {
        val names = runCatching { dir.listFiles()?.filter { it.isFile }?.map { it.name } }.getOrNull()
            ?: emptyList()
        val report = FlashScript.scanReport(names, table, skipMi)
        return report.copy(entries = FlashScript.withBasePath(report.entries, dir.absolutePath))
    }

    /**
     * 把脚本写回用户选的目录（回退到应用外部目录）。
     *
     * @return 展示给用户的完整路径（文件系统路径，解析不了时是 content uri）
     */
    fun writeScript(treeUri: Uri?, fileName: String, content: String): String {
        if (treeUri != null) {
            // 同名文件已存在时**直接覆盖**：DocumentsContract.createDocument 遇到重名会自动改名
            // （flash_auto (1).sh），而界面显示的是固定名，用户会找不到真正写进去的那个文件。
            val existing = runCatching { DocumentFile.fromTreeUri(context, treeUri)?.findFile(fileName) }
                .getOrNull()
                ?.takeIf { it.isFile }
                ?.uri
            val target = existing ?: runCatching {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri),
                )
                DocumentsContract.createDocument(resolver, docUri, "text/x-shellscript", fileName)
            }.getOrNull()
            if (target != null) {
                runCatching {
                    resolver.openOutputStream(target, "wt")?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                }
                return treePath(treeUri)?.let { it.trimEnd('/') + "/" + fileName } ?: target.toString()
            }
        }
        // 回退：应用外部目录（不需要任何存储权限，卸载应用时一起清掉）
        val dir = context.getExternalFilesDir("flashscript") ?: File(context.filesDir, "flashscript")
        dir.mkdirs()
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }

    /**
     * 执行脚本，输出逐行通过 [emit] 回传。
     *
     * - Devices Tool 生成的脚本（带 line-mode 标记）：逐行分派给 [TerminalRunner]，
     *   `fastboot` 行因此走内置 USB 客户端（C-to-C 场景不依赖 fastboot 二进制）；某行非 0 退出即停。
     * - 其它脚本：写到缓存目录后整份交给 `su -c "sh <file>"`，输出逐行回传，600s 超时。
     *
     * @return 退出码（0 表示成功）
     */
    suspend fun run(script: String, name: String, emit: suspend (String) -> Unit): Int =
        if (FlashScript.isLineModeScript(script)) runLineMode(script, emit) else runWholeFile(script, name, emit)

    private suspend fun runLineMode(script: String, emit: suspend (String) -> Unit): Int {
        val runner = TerminalRunner(context.applicationContext) { rootAvailable() }
        var exit = 0
        var executed = 0
        for (raw in script.lineSequence()) {
            if (!FlashScript.isExecutableLine(raw)) continue
            val line = raw.trim()
            emit("$ " + line)
            exit = runner.run(line) { out -> emit(out) }
            executed++
            if (exit != 0) {
                emit("!! 这一行返回 " + exit + "，脚本已停止（后面的分区不会被写入）")
                return exit
            }
        }
        return if (executed == 0) 0 else exit
    }

    private suspend fun runWholeFile(
        script: String,
        name: String,
        emit: suspend (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "flashscript").apply { mkdirs() }
        val safeName = name.substringAfterLast('/').ifBlank { FlashScript.FILE_NAME }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, safeName)
        file.writeText(script, Charsets.UTF_8)
        val quoted = FlashScript.shellQuote(file.absolutePath)
        val command = if (rootAvailable()) listOf("su", "-c", "sh $quoted") else listOf("sh", "-c", "sh $quoted")
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            emit("无法执行：" + (t.message ?: t.javaClass.simpleName))
            return@withContext 127
        }
        try {
            val exit = withTimeoutOrNull(SCRIPT_TIMEOUT_MS) {
                process.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        emit(line)
                    }
                }
                process.waitFor()
            }
            if (exit == null) {
                emit("（超过 " + (SCRIPT_TIMEOUT_MS / 1000) + "s 未结束，已终止）")
                124
            } else {
                exit
            }
        } finally {
            runCatching { process.destroy() }
        }
    }
}
