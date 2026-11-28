package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 正则「可移植性」守卫（纯 JVM）。
 *
 * 背景（真机崩溃，2026-11-22）：Android 的 `java.util.regex` 是 **ICU** 实现，字符类里写成
 * `[:=]` 会被当成 POSIX 字符类 `[:name:]` 的开头，编译时抛
 * `PatternSyntaxException: Incorrect Unicode property`。这个异常发生在 `<clinit>` 里，
 * 于是变成 `ExceptionInInitializerError` + 之后的 `NoClassDefFoundError` ——
 * 用户看到的就是「点登录应用直接自己关闭」。
 *
 * JVM（OpenJDK）把 `[:` 当普通字面量，所以**普通单测抓不到**这类写法；只能靠源码扫描钉死：
 * 我的登录代码里凡是 `Regex(...)` / `compileOrNull(...)` 的行，都不许出现
 * `[:`、`[=`、`[.` 这三种 POSIX 括号表达式开头。
 */
class RegexPortabilityTest {

    companion object {
        /** 从 user.dir 向上找模块根（含 src/main/res/values/strings.xml 的目录）。 */
        private fun moduleRoot(): File {
            // System.getProperty 的静态类型是 String?（Java 互操作），这里显式要求非空
            var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
            while (dir != null) {
                if (File(dir, "src/main/res/values/strings.xml").isFile) return dir
                dir = dir.parentFile
            }
            error("找不到模块根：从 user.dir=${System.getProperty("user.dir")} 向上没有 src/main/res/values/strings.xml")
        }

        /** 登录/诊断链路里所有会编译正则的源码文件。 */
        private fun sources(): List<File> = listOf(
            "romquery/RomPassport.kt",
            "romquery/RomLoginApi.kt",
            "romquery/RomQueryViewModel.kt",
            "ui/screen/RomQueryScreen.kt",
        ).map { File(moduleRoot(), "src/main/java/com/mahcrui/devicestool/" + it) }

        /** POSIX 括号表达式的三种开头：字符类 / 等价类 / 排序元素。 */
        private val POSIX_OPENERS = listOf("[:", "[=", "[.")

        private fun isComment(line: String): Boolean {
            val trimmed = line.trim()
            return trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
        }
    }

    @Test
    fun regexLiteralsAvoidPosixBracketSyntax() {
        val offenders = ArrayList<String>()
        var scanned = 0
        sources().forEach { file ->
            assertTrue("找不到源文件：${file.path}", file.isFile)
            file.readText(StandardCharsets.UTF_8).lineSequence().forEachIndexed { index, line ->
                if (isComment(line)) return@forEachIndexed
                if (!line.contains("Regex(") && !line.contains("compileOrNull(")) return@forEachIndexed
                scanned++
                POSIX_OPENERS.forEach { opener ->
                    if (line.contains(opener)) {
                        offenders += file.name + ":" + (index + 1) + " 含 " + opener + " → " + line.trim()
                    }
                }
            }
        }
        assertTrue("扫描到的正则行太少（$scanned），守卫可能失效", scanned >= 5)
        assertTrue(
            "Android 的 ICU 正则会把这三个序列当 POSIX 括号表达式，类初始化时抛异常（真机上就是" +
                "「应用直接关闭」）。请改成 (?:=|:) 这类写法：\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun everyOptionalPatternCompilesOnThisJvm() {
        // 编译不过的「可选正则」现在会被 compileOrNull 过滤成 null，而不是把类初始化带崩；
        // 这里再从行为侧确认几条启发式真的在工作（编不过就会退化成空结果）。
        assertTrue(
            RomPassport.extractServiceToken("{\"serviceToken\":\"V1:abcdefghijklmnop==\"}") != null,
        )
        assertTrue(
            RomPassport.extractIdentitySession("\"identity_session\":\"AbCdEf1234567890\"") != null,
        )
        assertTrue(
            RomPassport.extractRedirectTarget(
                "<meta http-equiv=\"refresh\" content=\"0;url=https://a.example/x\">",
            ) != null,
        )
        // 长 token 打码也依赖正则：编不过会原样返回，这里确认它确实生效
        assertTrue(RomPassport.redactLongTokens("token=" + "A".repeat(40)).contains("<redacted>"))
    }
}
