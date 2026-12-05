package com.machrui.devicestool.flash

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * 终端「整段文本 → 脚本文件 → `sh <文件>`」的纯 JVM 用例。
 *
 * 覆盖需求里的四类：
 *  1. **多行脚本整体执行**（只写一个文件、只起一个进程，文本逐字进脚本）；
 *  2. **含 `$(...)` 与 `for` 循环的命令不被破坏**（命令行里一个字符都没有）；
 *  3. **`su -c "cat /proc/mv"` 这类带引号的命令**（不二次包裹）；
 *  4. **PATH 注入**（root 与非 root 两种模式都带 toybox 目录）。
 *
 * 另外钉住：跑完（成功 / 失败 / 抛异常）脚本文件必删、历史脚本会被清、脚本写不进去时不起进程。
 */
class TerminalScriptTest {

    private fun tempDir(): File =
        Files.createTempDirectory("terminal-script").toFile().also { it.deleteOnExit() }

    /** 用户真机粘贴的那一段（含带引号的 su、管道、循环、命令替换）。 */
    private val paste = listOf(
        "su -c \"cat /proc/mv\"",
        "su -c \"ls /proc | grep -i mv\"",
        "for f in /proc/mv*; do echo \"\$f=\$(cat \"\$f\" 2>/dev/null | head -c 64)\"; done",
        "echo \"done: \$(date +%s)\"",
    ).joinToString("\n")

    /** 从 argv 里取出脚本路径（root：`sh '<路径>'`；非 root：argv[1]）。 */
    private fun scriptPathOf(argv: List<String>): String =
        if (argv.size == 3) argv[2].substringAfter("sh '").removeSuffix("'") else argv[1]

    // ———— 1. 多行脚本整体执行 ————

    @Test
    fun multiLinePasteIsWrittenAsOneScriptAndRunAsOneProcess() {
        val dir = tempDir()
        val store = FileTerminalScriptStore(dir, clock = { 1_700_000_000_000L })
        var calls = 0
        var argv: List<String>? = null
        var bodyAtExec: String? = null
        val session = TerminalShellSession(
            store = store,
            exec = { command, _ ->
                calls++
                argv = command
                bodyAtExec = File(scriptPathOf(command)).readText()
                0
            },
            inheritedPath = { null },
        )

        val code = runBlocking { session.run(paste, elevated = true) { } }

        assertEquals(0, code)
        assertEquals("整段文本只能起一个进程", 1, calls)
        val expected = File(dir, "1700000000000.sh")
        assertEquals(listOf("su", "-c", "sh '" + expected.path + "'"), argv)
        // 执行那一刻脚本内容 = 注释 + PATH 行 + **整段原文**（换行一个不少）
        val lines = bodyAtExec!!.lines()
        assertEquals(paste.lines(), lines.subList(2, lines.size - 1))
        assertTrue(bodyAtExec!!.endsWith(paste + "\n"))
        // 跑完脚本不留在设备上
        assertEquals(emptyList<File>(), dir.listFiles()?.toList().orEmpty())
    }

    @Test
    fun multiLineInputIsNeverSplitByFirstWord() {
        assertTrue(TerminalScript.isSingleLine("adb devices"))
        assertFalse(TerminalScript.isSingleLine("adb devices\nls /proc"))
    }

    // ———— 2. $(...)、反引号、循环、管道、重定向原样到达 shell ————

    @Test
    fun commandSubstitutionAndLoopsReachTheShellVerbatim() {
        val text = "for f in /proc/*; do echo \"\$f=\$(cat \$f | head -c 8)\"; done && " +
            "echo `id -u` || echo fail > /dev/null; " +
            "if true; then while read l; do echo \$l; done < /etc/hosts; fi"
        val body = TerminalScript.body(text, null)
        assertTrue("脚本必须以原文结尾", body.endsWith(text + "\n"))
        assertEquals(text, body.lines().drop(2).joinToString("\n").removeSuffix("\n"))

        // 命令行里只有脚本路径：没有 for、没有 $(、没有反引号、没有用户文本
        val argv = TerminalScript.argv("/data/user/0/x/files/terminal/1.sh", elevated = true)
        assertEquals(listOf("su", "-c", "sh '/data/user/0/x/files/terminal/1.sh'"), argv)
        assertTrue(argv.none { it.contains("for ") || it.contains("\$(") || it.contains("`") || it.contains(";") })
    }

    // ———— 3. 带引号的 su 命令不二次包裹 ————

    @Test
    fun quotedSuCommandIsNotWrappedTwice() {
        val text = "su -c \"cat /proc/mv\""
        val body = TerminalScript.body(text, null)
        assertEquals(1, body.lines().count { it == text })
        assertTrue(body.endsWith(text + "\n"))

        val rootArgv = TerminalScript.argv("/x/1.sh", elevated = true)
        assertEquals(listOf("su", "-c", "sh '/x/1.sh'"), rootArgv)
        assertTrue(rootArgv.none { it.contains("cat /proc/mv") })
        assertEquals(listOf("sh", "/x/1.sh"), TerminalScript.argv("/x/1.sh", elevated = false))
    }

    @Test
    fun scriptPathWithSpacesAndQuotesStaysOneArgument() {
        assertEquals(
            listOf("su", "-c", "sh '/data/user/0/a b/it'\\''s/1.sh'"),
            TerminalScript.argv("/data/user/0/a b/it's/1.sh", elevated = true),
        )
    }

    // ———— 4. PATH 注入 ————

    @Test
    fun pathIsInjectedForRootAndNonRoot() {
        val systemDirs = listOf("/system/bin", "/system/xbin", "/vendor/bin", "/product/bin")
        for (elevated in listOf(true, false)) {
            val dir = tempDir()
            var bodyAtExec: String? = null
            val session = TerminalShellSession(
                store = FileTerminalScriptStore(dir, clock = { 42L }),
                exec = { command, _ ->
                    assertEquals(elevated, command.first() == "su")
                    bodyAtExec = File(scriptPathOf(command)).readText()
                    0
                },
                inheritedPath = { "/apex/com.android.runtime/bin:/system/bin" },
            )
            runBlocking { session.run("head -c 16 /proc/mv", elevated) { } }

            val pathLine = bodyAtExec!!.lines()[1]
            assertTrue("PATH 行必须在脚本开头：" + pathLine, pathLine.startsWith("export PATH="))
            systemDirs.forEach { assertTrue("缺目录 " + it + "：" + pathLine, pathLine.contains(it)) }
            // 继承来的目录保留在后面，且与系统目录不重复
            assertEquals(
                "/system/bin:/system/xbin:/vendor/bin:/product/bin:/apex/com.android.runtime/bin",
                pathLine.removePrefix("export PATH="),
            )
        }
    }

    @Test
    fun pathLineWithoutInheritedPathIsSystemOnly() {
        val expected = "export PATH=/system/bin:/system/xbin:/vendor/bin:/product/bin"
        assertEquals(expected, TerminalScript.pathLine(null))
        assertEquals(expected, TerminalScript.pathLine(""))
        assertEquals(expected, TerminalScript.pathLine(" : : "))
    }

    // ———— 清理与归一化 ————

    @Test
    fun scriptIsRemovedAfterSuccessFailureAndCrash() {
        for (exit in listOf(0, 1, 124)) {
            val dir = tempDir()
            val session = TerminalShellSession(
                store = FileTerminalScriptStore(dir, clock = { 7L }),
                exec = { _, _ -> exit },
            )
            assertEquals(exit, runBlocking { session.run("id", elevated = false) { } })
            assertEquals("exit=" + exit + " 之后脚本必须删掉", emptyList<File>(), dir.listFiles()?.toList().orEmpty())
        }

        val dir = tempDir()
        val crashing = TerminalShellSession(
            store = FileTerminalScriptStore(dir, clock = { 8L }),
            exec = { _, _ -> throw IllegalStateException("boom") },
        )
        val thrown = runCatching { runBlocking { crashing.run("id", elevated = true) { } } }
        assertTrue(thrown.isFailure)
        assertEquals(emptyList<File>(), dir.listFiles()?.toList().orEmpty())
    }

    @Test
    fun crlfAndStrayBomAreNormalizedButNothingElseChanges() {
        val text = "a=\$(id -u)\r\nb=`uname -r`\r\uFEFFc='it'\\''s'"
        val expected = "a=\$(id -u)\nb=`uname -r`\nc='it'\\''s'"
        assertEquals(expected, TerminalScript.normalize(text))
        assertTrue(TerminalScript.body(text, null).endsWith(expected + "\n"))
    }

    @Test
    fun storeKeepsNamesUniqueAndPrunesStaleScripts() {
        val dir = tempDir()
        val now = 2 * FileTerminalScriptStore.DEFAULT_MAX_AGE_MS + 1_000L
        val store = FileTerminalScriptStore(dir, clock = { now })
        val first = store.write("echo 1")
        val second = store.write("echo 2")
        val third = store.write("echo 3")
        assertEquals(now.toString() + ".sh", first.name)
        assertEquals(now.toString() + "-1.sh", second.name)
        assertEquals(now.toString() + "-2.sh", third.name)
        assertEquals("echo 2", second.readText())

        // 超过保留期的历史脚本（进程被杀留下的）会被清掉
        first.setLastModified(now - 2 * FileTerminalScriptStore.DEFAULT_MAX_AGE_MS)
        assertEquals(1, store.prune())
        assertFalse(first.exists())
        assertTrue(second.exists())
        assertTrue(third.exists())
    }

    @Test
    fun writeFailureIsReportedAndNoProcessIsStarted() {
        var started = false
        val session = TerminalShellSession(
            store = object : TerminalScriptStore {
                override fun write(body: String): File = throw IOException("disk full")
            },
            exec = { _, _ ->
                started = true
                0
            },
        )
        val lines = mutableListOf<String>()
        val code = runBlocking { session.run("id", elevated = true) { lines += it } }
        assertEquals(127, code)
        assertFalse("脚本没写进去就不能起进程", started)
        assertEquals(listOf("无法写入脚本文件：disk full"), lines)
    }
}
