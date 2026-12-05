package com.machrui.devicestool.flash

import java.io.File
import java.io.IOException

/**
 * 终端脚本：把用户输入的**整段文本**原样写成一个脚本文件，再用 `sh <文件>` 执行。
 *
 * ## 为什么不再把命令直接塞进 `su -c "…"`
 *
 * 真机上复现过三个问题，全部出在这一层：
 *
 *  1. **多行粘贴被拆散**：输入行是单行文本框（`TextFieldLineLimits.SingleLine`），Compose 会把
 *     换行符改写成空格，于是 `for …; do …; done` 被压成一行，交给 shell 时已经是
 *     「unmatched 'for'」这种语法错误。现在整段文本只写进**一个**脚本文件、只起**一个**进程。
 *  2. **引号被二次包裹**：root 模式下原来是把整行交给 `su -c <line>`，由 su 起的那层
 *     `/system/bin/sh` 会先把内层的引号 / `$(...)` / 变量解析一遍。现在命令行里**只有**
 *     `sh '<脚本路径>'`，用户文本一个字符都不进命令行，`su -c "cat /proc/mv"` 这种带引号的
 *     命令原样留在脚本里。
 *  3. **toybox 找不到**：`su` 会重置环境，PATH 里没有 `/system/bin` 时 `head` / `grep` / `awk`
 *     一律报「inaccessible or not found」。脚本第一行固定 `export PATH=…`，root 与非 root 都一样。
 *
 * 全部是纯 JVM 逻辑（没有 Android 依赖），单测直接跑。
 */
object TerminalScript {

    /** 脚本目录名：`filesDir/terminal`。 */
    const val DIR_NAME: String = "terminal"

    /**
     * 必须出现在 PATH 里的系统目录（toybox / busybox 在这里）。
     *
     * 顺序固定：先系统目录，再把继承来的 PATH 里**不重复**的目录追加在后面。
     */
    val SYSTEM_PATH: List<String> = listOf(
        "/system/bin",
        "/system/xbin",
        "/vendor/bin",
        "/product/bin",
    )

    /** 脚本文件名：`<时间戳>.sh`；同一毫秒内第二次写入时带 `-1`、`-2`… 后缀。 */
    fun fileName(timestampMs: Long, suffix: Int = 0): String =
        if (suffix <= 0) timestampMs.toString() + ".sh" else timestampMs.toString() + "-" + suffix + ".sh"

    /**
     * 脚本里的 PATH 那一行。
     *
     * @param inheritedPath 继承来的 PATH（应用进程的 `System.getenv("PATH")`）；null / 空都可以
     */
    fun pathLine(inheritedPath: String?): String {
        val dirs = ArrayList<String>(SYSTEM_PATH)
        inheritedPath?.split(':')?.forEach { raw ->
            val dir = raw.trim()
            if (dir.isNotEmpty() && dir !in dirs) dirs += dir
        }
        return "export PATH=" + dirs.joinToString(":")
    }

    /**
     * 归一化：CRLF / 单独的 CR 统一成 LF，去掉零宽不换行空格（U+FEFF）。
     *
     * 不改其它任何字符：引号、`$`、反引号、`;`、`&&`、管道、重定向一律原样。
     */
    fun normalize(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').replace("\uFEFF", "")

    /** 脚本正文 = 注释 + PATH 行 + **原文**（不拆行、不加引号、不做任何转义）。 */
    fun body(text: String, inheritedPath: String? = null): String {
        val script = normalize(text)
        return buildString {
            append("# DevicesTool 终端脚本（整段原样执行）\n")
            append(pathLine(inheritedPath)).append('\n')
            append(script)
            if (!script.endsWith("\n")) append('\n')
        }
    }

    /**
     * 执行用的 argv。
     *
     *  - root：`[su, -c, "sh '<脚本路径>'"]` —— `su -c` 只收一行字符串，所以路径按 POSIX 单引号包起来；
     *    用户的命令文本**不在**这一行里，不存在二次包裹。
     *  - 非 root：`[sh, <脚本路径>]`。
     */
    fun argv(scriptPath: String, elevated: Boolean): List<String> =
        if (elevated) {
            listOf("su", "-c", "sh " + singleQuoted(scriptPath))
        } else {
            listOf("sh", scriptPath)
        }

    /** POSIX 单引号包裹（路径里可能有空格 / 引号）。 */
    fun singleQuoted(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** 是不是单行输入（多行一律按脚本整体执行，不按首行分派给 adb / fastboot）。 */
    fun isSingleLine(text: String): Boolean = !text.contains('\n')
}

/** 脚本落盘（抽成接口：生产写 filesDir，单测写临时目录）。 */
interface TerminalScriptStore {

    /** 写入一份脚本并返回落盘的文件；失败抛 [IOException]。 */
    fun write(body: String): File
}

/**
 * 写 `filesDir/terminal/<时间戳>.sh` 的实现。
 *
 * 每次写入前先清掉超过 [maxAgeMs] 的历史脚本（进程被杀时来不及删的那些），不会越积越多。
 */
class FileTerminalScriptStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) : TerminalScriptStore {

    override fun write(body: String): File {
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("无法创建脚本目录：" + dir.absolutePath)
        }
        prune()
        val timestamp = clock()
        var file = File(dir, TerminalScript.fileName(timestamp))
        var suffix = 1
        while (file.exists()) {
            file = File(dir, TerminalScript.fileName(timestamp, suffix))
            suffix++
        }
        file.writeText(body, Charsets.UTF_8)
        return file
    }

    /** 删掉放得太久的脚本；返回删了几个。 */
    fun prune(): Int {
        val files = dir.listFiles() ?: return 0
        val now = clock()
        var removed = 0
        files.forEach { file ->
            if (file.isFile && file.name.endsWith(".sh") && now - file.lastModified() > maxAgeMs) {
                if (file.delete()) removed++
            }
        }
        return removed
    }

    companion object {
        /** 历史脚本保留多久（默认一天）。 */
        const val DEFAULT_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L
    }
}

/**
 * 一次 shell 执行：写脚本 → 起一个进程跑完 → 删脚本。
 *
 * @param store 脚本落盘处
 * @param exec 真正起进程的实现（生产 = [TerminalRunner] 的 exec；单测注入记录器）
 * @param inheritedPath 继承来的 PATH（生产 = 应用进程的 PATH）
 */
class TerminalShellSession(
    private val store: TerminalScriptStore,
    private val exec: suspend (List<String>, suspend (String) -> Unit) -> Int,
    private val inheritedPath: () -> String? = { System.getenv("PATH") },
) {

    /**
     * 整段文本作为一个脚本执行。
     *
     * @return 进程退出码；脚本写不进去时返回 127（与「命令找不到」同一约定）
     */
    suspend fun run(text: String, elevated: Boolean, emit: suspend (String) -> Unit): Int {
        val script = try {
            store.write(TerminalScript.body(text, inheritedPath()))
        } catch (t: Throwable) {
            emit("无法写入脚本文件：" + (t.message ?: t.javaClass.simpleName))
            return 127
        }
        return try {
            exec(TerminalScript.argv(script.path, elevated), emit)
        } finally {
            runCatching { script.delete() }
        }
    }
}
