package com.machrui.devicestool.ui.screen

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.R
import com.machrui.devicestool.romquery.RomLoginError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 登录失败文案：**不能**漏出 `%1$s` 这类占位符原文。
 *
 * 用真实资源（en / zh 两套）跑 [loginErrorText]：
 *  - 服务端拒绝且带原话 → 主文案是「服务端返回：<原话>」；
 *  - 服务端拒绝但没给原话 → 退回不带占位符的固定文案；
 *  - 其余分类同样不能残留占位符；
 *  - 全量占位符资源逐个格式化，参数类型不匹配（%1$d 传 String 之类）会在这里炸出来。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomLoginErrorTextTest {

    private val resources: Resources =
        ApplicationProvider.getApplicationContext<Context>().resources

    private val serverText = "登录失败，请检查您的用户名或密码是否正确"

    /** 任何残留的 printf 占位符。 */
    private val leftover = Regex("""%(\d+\$)?[sd]""")

    @Test
    fun serverRejectedShowsRealServerText() {
        val text = loginErrorText(resources, RomLoginError.ServerRejected, serverText)
        assertTrue("应当显示服务端原话，实际：$text", text.contains(serverText))
        assertTrue("应当保留「服务端返回：」前缀，实际：$text", text.contains("Server said"))
        assertFalse("不允许残留占位符：$text", leftover.containsMatchIn(text))
    }

    @Test
    fun serverRejectedWithoutDetailUsesPlainCopy() {
        val text = loginErrorText(resources, RomLoginError.ServerRejected, "")
        assertEquals(resources.getString(R.string.rom_login_error_server_generic), text)
        assertFalse("兜底文案里不允许有占位符：$text", leftover.containsMatchIn(text))
    }

    @Test
    fun serverRejectedKeepsPercentSignsInServerText() {
        // 服务端原话里带 % 也不能被二次格式化（模板才格式化，参数永远原样插入）。
        val raw = "code 70016 desc 100% 失败 %s"
        val text = loginErrorText(resources, RomLoginError.ServerRejected, raw)
        assertTrue("服务端原话应原样保留，实际：$text", text.contains(raw))
    }

    @Test
    fun everyCategoryProducesTextWithoutPlaceholder() {
        RomLoginError.entries.forEach { error ->
            val text = loginErrorText(resources, error, serverText)
            assertFalse("$error 的文案残留占位符：$text", leftover.containsMatchIn(text))
            assertTrue("$error 的文案为空", text.isNotBlank())
        }
    }

    @Test
    fun serverTemplateItselfDoesHavePlaceholder() {
        // 这条钉住 bug 的成因：资源确实带 %1$s，所以调用点必须传参数。
        val template = resources.getString(R.string.rom_login_error_server)
        assertTrue("模板应当带 %1\$s：$template", template.contains("%1\$s"))
        val detail = resources.getString(R.string.rom_login_error_server_detail)
        assertTrue("模板应当带 %1\$s：$detail", detail.contains("%1\$s"))
    }

    @Test
    fun everyFormatPlaceholderResourceFormatsCleanly() {
        val rString = Class.forName("com.machrui.devicestool.R\$string")
        val specifier = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?([a-zA-Z])""")
        var checked = 0
        rString.declaredFields.forEach { field ->
            val id = field.getInt(null)
            val template = resources.getString(id)
            val matches = specifier.findAll(template).toList()
            if (matches.isEmpty()) return@forEach
            // %% 是转义的百分号，不算参数位。
            val real = matches.filter { !template.substring(0, it.range.first + 1).endsWith("%%") }
            if (real.isEmpty()) return@forEach
            val arg: Any = if (real.any { it.value.last() == 'd' || it.value.last() == 'x' }) 42 else "ARG"
            val formatted = resources.getString(id, arg)
            assertFalse(
                "字段 ${field.name} 格式化后仍残留占位符：$formatted",
                Regex("""%(\d+\$)?[sd]""").containsMatchIn(formatted),
            )
            checked++
        }
        assertTrue("没有扫到任何带占位符的资源，扫描逻辑可能失效", checked > 0)
    }

    @Test
    fun chipAndHistoryPlaceholdersFormatWithArguments() {
        assertTrue(resources.getString(R.string.rom_history_results, 42).contains("42"))
        assertTrue(resources.getString(R.string.rom_history_build, "OS3.0.2.0").contains("OS3.0.2.0"))
        assertTrue(resources.getString(R.string.rom_device_table, "内置 1").contains("内置 1"))
        assertTrue(resources.getString(R.string.rom_fill_done, "Xiaomi 14").contains("Xiaomi 14"))
        assertTrue(resources.getString(R.string.update_percent, 88).startsWith("88"))
        assertTrue(resources.getString(R.string.terminal_quick_fill, "ls").contains("ls"))
        assertTrue(resources.getString(R.string.info_partitions_count, 12).contains("12"))
        assertTrue(resources.getString(R.string.status_version, "2.1").contains("2.1"))
    }
}
