package com.machrui.devicestool.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 占位符审计（纯 JVM，不需要 Robolectric）。
 *
 * 背景：登录失败弹窗里曾直接显示「服务端返回：%1$s」——[com.machrui.devicestool.R.string.rom_login_error_server]
 * 带 `%1$s`，调用点却用 `stringResource(id)` 只取模板、没把服务端原话传进去。
 *
 * 这个用例把同一类错误挡住：**凡是带格式占位符的字符串，任何调用点都不能不带参数地用**，
 * 而且至少要有一个调用点真的把参数传进来（否则说明它只在 when 里被当 id 传来传去、
 * 到调用处仍然可能忘了格式化）。新增带占位符的文案会自动进入这组用例。
 */
@RunWith(Parameterized::class)
class StringPlaceholderAuditTest(private val name: String) {

    companion object {

        /** Java 格式化占位符：%1$s / %s / %1$d / %.1f / %d%% 里的前两类。 */
        private val SPECIFIER = Regex("""%(?!%)(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z]""")

        /** 从 [projectRoot] 开始向上找模块根（含 src/main/res/values/strings.xml 的目录）。 */
        private fun moduleRoot(): File {
            // System.getProperty 的静态类型是 String?（Java 互操作），这里显式要求非空
            var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
            while (dir != null) {
                if (File(dir, "src/main/res/values/strings.xml").isFile) return dir
                dir = dir.parentFile
            }
            error("找不到模块根：从 user.dir=${System.getProperty("user.dir")} 向上没有 src/main/res/values/strings.xml")
        }

        private fun localeFiles(): List<File> = listOf(
            File(moduleRoot(), "src/main/res/values/strings.xml"),
            File(moduleRoot(), "src/main/res/values-zh-rCN/strings.xml"),
        )

        private fun kotlinSources(): List<File> =
            File(moduleRoot(), "src/main/java").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()

        /** strings.xml 里 name -> 原文（不做格式化）。 */
        private fun parseStrings(file: File): Map<String, String> {
            val text = file.readText(StandardCharsets.UTF_8)
            val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            return entry.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        }

        private fun placeholderNames(): List<String> {
            val names = localeFiles().flatMap { file ->
                parseStrings(file).filterValues { SPECIFIER.containsMatchIn(it) }.keys
            }
            return names.distinct().sorted()
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun parameters(): List<Array<Any>> = placeholderNames().map { arrayOf(it) }
    }

    /** 调用点形态：直接调用时紧跟在占位符名后面的字符决定它有没有传参数。 */
    private fun callSites(resourceName: String): List<Pair<File, String>> {
        val pattern = Regex("""R\.string\.${Regex.escape(resourceName)}\b""")
        return kotlinSources().flatMap { file ->
            val text = file.readText(StandardCharsets.UTF_8)
            pattern.findAll(text).map { match ->
                val after = text.substring(match.range.last + 1).trimStart()
                file to after.take(1)
            }
        }
    }

    @Test
    fun neverCalledWithoutArguments() {
        val offenders = callSites(name).filter { (_, next) -> next == ")" }
        assertTrue(
            "字符串 $name 带格式占位符，却有调用点没传参数（弹窗里会原样显示 %1\$s 这类模板）: " +
                offenders.joinToString { it.first.path },
            offenders.isEmpty(),
        )
    }

    @Test
    fun atLeastOneCallSitePassesArguments() {
        val sites = callSites(name)
        if (sites.isEmpty()) {
            // 资源存在但没有 Kotlin 引用（历史遗留文案）：没有调用点就无从格式化，跳过。
            return
        }
        val withArgs = sites.filter { (_, next) -> next == "," }
        assertTrue(
            "字符串 $name 带格式占位符，但没有任何调用点把参数传进来（只在 when / 列表里当 id 使用？）: " +
                sites.joinToString { it.first.path },
            withArgs.isNotEmpty(),
        )
    }

    @Test
    fun bothLocalesAgreeOnPlaceholders() {
        val english = parseStrings(localeFiles()[0]).filterKeys { it == name }.values.firstOrNull()
        val chinese = parseStrings(localeFiles()[1]).filterKeys { it == name }.values.firstOrNull()
        assertTrue("$name 在默认（英文）strings.xml 里缺失", english != null)
        assertTrue("$name 在 values-zh-rCN/strings.xml 里缺失", chinese != null)
        assertEquals(
            "$name 的中英文占位符不一致：en=$english zh=$chinese",
            SPECIFIER.findAll(english!!).map { it.value }.toList(),
            SPECIFIER.findAll(chinese!!).map { it.value }.toList(),
        )
    }
}
