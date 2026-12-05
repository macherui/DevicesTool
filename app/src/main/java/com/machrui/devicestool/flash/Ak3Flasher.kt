package com.machrui.devicestool.flash

import android.content.Context
import android.net.Uri
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.util.ShellQuote
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** AppLog 的 tag：flash 链路的日志都挂这个，日志页里一眼能筛出来。 */
private const val TAG = "flash"

/** AK3 流程的失败原因（UI 侧据此给明确提示，而不是一句「刷写失败」）。 */
enum class Ak3Failure {
    /** 选中的文件不是 zip / 已损坏。 */
    NotZip,

    /** zip 里存在越界路径（.. / 绝对路径 / 盘符），已拒绝解压。 */
    ZipSlip,

    /** 解压后缺少必需文件（anykernel.sh，或 Image / Image.gz / zImage）。 */
    MissingFile,

    /** 解压过程 I/O 失败。 */
    ExtractFailed,

    /** anykernel.sh 声明的 DEVICE 与本机 getprop ro.product.device 不匹配。 */
    DeviceMismatch,

    /** 设备上既没有 busybox，也没有 Magisk / KernelSU 提供的 busybox。 */
    NoBusybox,

    /** 脚本以非 0 退出。 */
    ScriptFailed,

    /** 超过 180s 未结束，已强杀。 */
    Timeout,
}

/** 带明确原因的 AK3 异常。 */
class Ak3Exception(val failure: Ak3Failure, message: String) : Exception(message)

/** 解压并校验通过的 AK3 工作目录。 */
data class Ak3Layout(
    /** anykernel.sh 的绝对路径。 */
    val script: File,
    /** 内核镜像（Image / Image.gz / zImage …）的绝对路径。 */
    val kernelImage: File,
    /** 解压目录（= anykernel.sh 所在目录）。 */
    val workDir: File,
)

/**
 * 纯 Java I/O 的 AK3 压缩包处理：解压（带 zip slip 防护）、必需文件校验、脚本 DEVICE 解析。
 *
 * 这里刻意不放任何 Android API —— 全部是 File / ZipFile / 字符串处理，
 * 因此可以在 JVM 单元测试里直接跑（见 Ak3ArchiveTest）。
 */
object Ak3Archive {

    const val SCRIPT_NAME: String = "anykernel.sh"

    /** 认作「内核镜像」的文件名（AnyKernel3 各分支出包时用的名字）。 */
    val KERNEL_IMAGE_NAMES: List<String> = listOf(
        "Image",
        "Image.gz",
        "Image.gz-dtb",
        "Image.lz4",
        "Image.gz.lz4",
        "zImage",
        "zImage-dtb",
    )

    /** 解压总量上限，防 zip 炸弹（正常 AK3 包 < 100 MB）。 */
    private const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    /**
     * 归一化 zip 条目名；返回 null 表示这个条目必须拒绝（zip slip）。
     *
     * 拒绝：空名、绝对路径（/ 开头）、盘符（C:）、任何一级是 ..。
     * 允许并归一化：反斜杠分隔（Windows 打的包）、./ 前缀、重复斜杠。
     */
    fun sanitizeEntryName(raw: String): String? {
        if (raw.isEmpty()) return null
        val normalized = raw.replace('\\', '/')
        if (normalized.startsWith("/")) return null
        if (normalized.length >= 2 && normalized[1] == ':') return null
        val parts = normalized.split('/')
        if (parts.any { it == ".." }) return null
        val cleaned = parts.filter { it.isNotEmpty() && it != "." }
        if (cleaned.isEmpty()) return null
        return cleaned.joinToString("/")
    }

    /**
     * 把 zipFile 解压到 destDir。
     *
     * 每个条目都过 [sanitizeEntryName]，并且再校验一次 canonical 路径确实落在 destDir 内
     * （双重保险，防 a/../../b 这类绕法）。
     *
     * @throws Ak3Exception NotZip / ZipSlip / ExtractFailed
     */
    fun extract(zipFile: File, destDir: File) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw Ak3Exception(Ak3Failure.ExtractFailed, "无法创建解压目录：" + destDir.absolutePath)
        }
        val root = destDir.canonicalFile
        val rootPrefix = root.path + File.separator
        var total = 0L
        try {
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val safe = sanitizeEntryName(entry.name)
                        ?: throw Ak3Exception(Ak3Failure.ZipSlip, "压缩包内含越界路径，已拒绝解压：" + entry.name)
                    val target = File(root, safe)
                    if (target.canonicalPath != root.path && !target.canonicalPath.startsWith(rootPrefix)) {
                        throw Ak3Exception(Ak3Failure.ZipSlip, "压缩包内含越界路径，已拒绝解压：" + entry.name)
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    target.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    total += target.length()
                    if (total > MAX_TOTAL_BYTES) {
                        throw Ak3Exception(Ak3Failure.ExtractFailed, "压缩包解压后超过 512 MB，已中止")
                    }
                }
            }
        } catch (e: Ak3Exception) {
            throw e
        } catch (t: Throwable) {
            throw Ak3Exception(Ak3Failure.ExtractFailed, "解压失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    /** 找 anykernel.sh：先看根目录，再递归找（少数包把它塞在子目录里）。 */
    fun findScript(dir: File): File? {
        val direct = File(dir, SCRIPT_NAME)
        if (direct.isFile) return direct
        return dir.walkTopDown().firstOrNull { it.isFile && it.name.equals(SCRIPT_NAME, ignoreCase = true) }
    }

    /** 找内核镜像（与 anykernel.sh 同目录优先）。 */
    fun findKernelImage(dir: File): File? {
        for (name in KERNEL_IMAGE_NAMES) {
            val candidate = File(dir, name)
            if (candidate.isFile && candidate.length() > 0) return candidate
        }
        return null
    }

    /**
     * 校验解压结果：必须有 anykernel.sh，且同目录（或根目录）有 Image / Image.gz / zImage 之一。
     *
     * @throws Ak3Exception MissingFile
     */
    fun validate(dir: File): Ak3Layout {
        val script = findScript(dir)
            ?: throw Ak3Exception(Ak3Failure.MissingFile, "压缩包里没有 " + SCRIPT_NAME + "，不是 AnyKernel3 刷机包")
        val kernel = findKernelImage(script.parentFile ?: dir) ?: findKernelImage(dir)
            ?: throw Ak3Exception(
                Ak3Failure.MissingFile,
                "压缩包里没有内核镜像（需要 " + KERNEL_IMAGE_NAMES.joinToString(" / ") + " 之一）",
            )
        return Ak3Layout(script = script, kernelImage = kernel, workDir = script.parentFile ?: dir)
    }

    /**
     * 解析 anykernel.sh 里声明的设备代号（DEVICE=xxx，支持一行多个 / 多行 / 引号）。
     *
     * 注释掉的行（以 # 开头）不算。返回空列表表示脚本没声明设备（不做校验）。
     */
    fun parseDeclaredDevices(scriptText: String): List<String> {
        val out = LinkedHashSet<String>()
        for (rawLine in scriptText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val match = Regex("^DEVICE\\s*=\\s*(.+)$").find(line) ?: continue
            val value = match.groupValues[1]
                .substringBefore('#')
                .trim()
                .trim('"', '\'')
            value.split(',', ' ', '\t').forEach { token ->
                val cleaned = token.trim().trim('"', '\'')
                if (cleaned.isNotEmpty()) out.add(cleaned)
            }
        }
        return out.toList()
    }
}

/**
 * AK3（AnyKernel3）刷入器：解压 → 校验 → 设备校验 → root 执行 anykernel.sh。
 *
 * AK3 不是「把镜像 dd 进分区」，而是一个在目标机上跑的打包脚本：
 * 它自己解压 ramdisk、替换内核、重新打包并写回 BLOCK 指向的分区。所以必须
 * 以 root 在目标机上执行脚本，并且需要 busybox（Magisk / KernelSU 都自带）。
 */
class Ak3Flasher(private val context: Context) {

    /** 脚本最长执行时间。 */
    private val timeoutMs = 180_000L

    /** 缓存目录：cacheDir/ak3/&lt;timestamp&gt;/ */
    fun newWorkDir(): File {
        val root = File(context.cacheDir, "ak3")
        val dir = File(root, System.currentTimeMillis().toString())
        dir.mkdirs()
        return dir
    }

    /**
     * 完整流程（阻塞，必须在 IO 线程调用）。
     *
     * @param uri 用户选择的 AK3 zip（content Uri）。
     * @param partition 目标分区（内核页固定 boot；分区页为用户选中的名字）。
     * @param kernelName 传给脚本的 KERNEL_NAME，默认用 zip 文件名。
     * @param onLine 脚本 / 流程输出的逐行回调（UI 侧直接写进日志面板）。
     * @return 退出码。
     */
    fun flash(
        uri: Uri,
        partition: String,
        kernelName: String? = null,
        onLine: (String) -> Unit,
    ): Int {
        val workDir = newWorkDir()
        AppLog.info(TAG, "AK3 刷写开始 partition=" + partition + " kernelName=" + kernelName + " uri=" + uri)
        try {
            onLine("[AK3] 临时目录：" + workDir.absolutePath)

            // 1. content Uri → 缓存文件（ZipFile 只吃 File）
            val zip = File(workDir, "ak3.zip")
            copyUri(uri, zip) ?: throw Ak3Exception(Ak3Failure.NotZip, "无法读取所选文件")
            onLine("[AK3] 压缩包 " + zip.length() + " 字节")

            // 2. 解压到 workDir/extracted，带 zip slip 防护
            val extractDir = File(workDir, "extracted")
            Ak3Archive.extract(zip, extractDir)
            onLine("[AK3] 已解压到 " + extractDir.absolutePath)

            // 3. 必需文件校验
            val layout = Ak3Archive.validate(extractDir)
            onLine("[AK3] 内核镜像：" + layout.kernelImage.name + "（" + layout.kernelImage.length() + " 字节）")
            AppLog.debug(
                TAG,
                "AK3 校验通过 script=" + layout.script.name + " image=" + layout.kernelImage.name +
                    " workDir=" + layout.workDir.absolutePath,
            )

            // 4. 设备校验：脚本声明了 DEVICE 就必须与本机一致
            val scriptText = runCatching { layout.script.readText() }.getOrDefault("")
            val declared = Ak3Archive.parseDeclaredDevices(scriptText)
            val actualDevice = readProp("ro.product.device")
            if (declared.isNotEmpty()) {
                onLine("[AK3] 脚本声明设备：" + declared.joinToString(", "))
                onLine("[AK3] 本机设备代号：" + actualDevice.ifEmpty { "(读取失败)" })
                val matched = declared.any { it.equals(actualDevice, ignoreCase = true) }
                if (!matched) {
                    AppLog.error(TAG, "AK3 设备不匹配 declared=" + declared + " actual=" + actualDevice)
                    throw Ak3Exception(
                        Ak3Failure.DeviceMismatch,
                        "这个内核包是给 " + declared.joinToString(" / ") + " 的，本机是 " +
                            actualDevice.ifEmpty { "未知设备" } + "，已拒绝执行",
                    )
                }
            }

            // 5. busybox 依赖：没有就明确失败，不要静默 ScriptFailed
            val busybox = findBusybox()
            if (busybox == null) {
                AppLog.error(TAG, "AK3 找不到 busybox（需要 Magisk / KernelSU 自带的环境）")
                throw Ak3Exception(
                    Ak3Failure.NoBusybox,
                    "需要 busybox 或 Magisk 环境：设备上找不到 busybox（Magisk / KernelSU 会自带）",
                )
            }
            onLine("[AK3] busybox：" + busybox)

            // 6. 以 root 执行：cd 到解压目录，导出 BLOCK / KERNEL_NAME，逐行回传
            val name = kernelName?.takeIf { it.isNotBlank() }
                ?: zip.nameWithoutExtension.ifBlank { "kernel" }
            val block = "/dev/block/by-name/" + partition
            val busyboxDir = File(busybox).parent.orEmpty()
            val command = buildString {
                append("cd ").append(ShellQuote.shellQuote(layout.workDir.absolutePath)).append(" && ")
                if (busyboxDir.isNotEmpty()) {
                    append("export PATH=").append(ShellQuote.shellQuote(busyboxDir)).append(":\$PATH && ")
                }
                append("export BLOCK=").append(ShellQuote.shellQuote(block)).append(" && ")
                append("export KERNEL_NAME=").append(ShellQuote.shellQuote(name)).append(" && ")
                append(ShellQuote.shellQuote(busybox)).append(" sh ").append(Ak3Archive.SCRIPT_NAME).append(" 2>&1")
            }
            onLine("[AK3] 执行：BLOCK=" + block + " KERNEL_NAME=" + name + " sh " + Ak3Archive.SCRIPT_NAME)

            AppLog.debug(TAG, "AK3 执行命令：" + command)
            val exit = runStreaming(command, onLine)
            if (exit != 0) {
                AppLog.error(TAG, "AK3 脚本失败 exit=" + exit)
                throw Ak3Exception(Ak3Failure.ScriptFailed, "anykernel.sh 退出码 " + exit + "（详见日志）")
            }
            onLine("[AK3] 完成，退出码 0")
            AppLog.info(TAG, "AK3 刷写完成 partition=" + partition + " exit=0")
            return exit
        } finally {
            // 7. 清理临时目录（含 zip 与解压产物）
            runCatching { workDir.deleteRecursively() }
        }
    }

    /** 逐行执行 root 命令；超过 timeoutMs 强杀并抛 Timeout。 */
    private fun runStreaming(command: String, onLine: (String) -> Unit): Int {
        AppLog.info(TAG, "su 执行开始（逐行回传）：" + command)
        val process = try {
            ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            AppLog.error(TAG, "无法启动 root shell err=" + (t.message ?: ""))
            throw Ak3Exception(Ak3Failure.ScriptFailed, "无法启动 root shell：" + (t.message ?: ""))
        }
        val reader = process.inputStream.bufferedReader()
        val state = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread {
            try {
                reader.use { buffered ->
                    while (true) {
                        val line = buffered.readLine() ?: break
                        onLine(line)
                    }
                }
            } catch (_: IOException) {
                // 进程被强杀时读侧会抛 IOException，属于预期
            } finally {
                state.set(true)
            }
        }
        worker.isDaemon = true
        worker.start()

        val deadline = System.currentTimeMillis() + timeoutMs
        while (!state.get()) {
            if (System.currentTimeMillis() > deadline) {
                process.destroyForcibly()
                runCatching { worker.join(2_000) }
                AppLog.error(TAG, "su 执行超时（" + (timeoutMs / 1000) + "s），已强制结束")
                throw Ak3Exception(Ak3Failure.Timeout, "脚本执行超过 " + (timeoutMs / 1000) + " 秒，已强制结束")
            }
            Thread.sleep(100)
        }
        runCatching { worker.join(3_000) }
        val exit = try {
            process.waitFor()
        } catch (t: Throwable) {
            AppLog.error(TAG, "su 退出码读取失败 err=" + (t.message ?: ""))
            1
        }
        AppLog.info(TAG, "su 执行结束 exit=" + exit)
        return exit
    }

    /** 找 busybox：先看常见固定路径，再退回 command -v（都走 root shell）。 */
    private fun findBusybox(): String? {
        val fixed = listOf(
            "/data/adb/magisk/busybox",
            "/data/adb/ksu/bin/busybox",
            "/data/adb/ap/bin/busybox",
            "/system/xbin/busybox",
            "/system/bin/busybox",
            "/vendor/bin/busybox",
        )
        for (path in fixed) {
            if (shellTest("-x " + ShellQuote.shellQuote(path))) return path
        }
        val viaPath = runSuQuiet("command -v busybox").trim()
        if (viaPath.isNotEmpty() && viaPath.startsWith("/")) return viaPath
        return null
    }

    /** 读系统属性；失败返回空串。 */
    private fun readProp(key: String): String {
        val direct = runCatching {
            val p = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            text
        }.getOrDefault("")
        if (direct.isNotEmpty()) return direct
        return runSuQuiet("getprop " + key).trim()
    }

    private fun shellTest(expression: String): Boolean =
        runSuQuiet("test " + expression + " && echo yes || echo no").trim() == "yes"

    private fun runSuQuiet(command: String): String = runCatching {
        AppLog.debug(TAG, "su 静默执行：" + command)
        val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text
    }.getOrElse { error ->
        AppLog.warn(TAG, "su 静默执行失败：" + command + " err=" + (error.message ?: ""))
        ""
    }

    private fun copyUri(uri: Uri, dest: File): File? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
            dest
        }
    }.getOrNull()
}

