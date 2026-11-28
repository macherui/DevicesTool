package com.mahcrui.devicestool.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.mahcrui.devicestool.romquery.RomLoginError
import com.mahcrui.devicestool.romquery.RomLoginUiState
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.basic.Scaffold

/**
 * 登录失败弹窗的**真实渲染**断言：弹窗文本里不能出现 `%1$s` / `%s` / `%d`。
 *
 * 走完整的 [RomLoginDialog] → AppDialog → 官方弹窗链路，语义树里的每一段文字都会被检查，
 * 而不是只测一个纯函数——这样「调用点忘了传参」也会被抓到。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RomLoginDialogPlaceholderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val serverText = "登录失败，请检查您的用户名或密码是否正确"

    /** 任何 printf 占位符（%1$s / %s / %d / %1$d）。 */
    private val placeholder = Regex("""%(\d+\$)?[sd]""")

    private fun loginState(
        error: RomLoginError?,
        detail: String = "",
    ) = RomLoginUiState(
        showDialog = true,
        account = "13800138000",
        password = "hunter2hunter2",
        error = error,
        errorDetail = detail,
    )

    private fun showDialog(state: RomLoginUiState) {
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    RomLoginDialog(
                        login = state,
                        onDismiss = {},
                        onAccountChange = {},
                        onPasswordChange = {},
                        onGlobalChange = {},
                        onSavePasswordChange = {},
                        onSubmit = {},
                        onSelectTwoFactor = {},
                        onTicketChange = {},
                        onSubmitTicket = {},
                        onBackToCredentials = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
    }

    private fun allTexts(): List<String> =
        composeRule.onAllNodes(SemanticsMatcher("any node") { true }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()
            }

    @Test
    fun serverRejectedShowsServerTextAndNoPlaceholder() {
        showDialog(loginState(RomLoginError.ServerRejected, serverText))

        val texts = allTexts()
        assertTrue("弹窗没有渲染出任何文本", texts.isNotEmpty())
        assertTrue(
            "应当显示服务端原话，实际语义树：$texts",
            texts.any { it.contains(serverText) },
        )
        assertTrue(
            "主文案应当带「Server said:」前缀，实际语义树：$texts",
            texts.any { it.contains("Server said") },
        )
        assertFalse(
            "弹窗文本里不允许出现占位符原文，实际语义树：$texts",
            texts.any { placeholder.containsMatchIn(it) },
        )
        // 明确断言「%1$s」这个具体串一次都没出现
        assertTrue(
            composeRule.onAllNodesWithText("%1\$s", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun serverRejectedWithoutDetailShowsPlainCopy() {
        showDialog(loginState(RomLoginError.ServerRejected, ""))

        val texts = allTexts()
        assertFalse(
            "没有服务端原话时不允许出现占位符，实际语义树：$texts",
            texts.any { placeholder.containsMatchIn(it) },
        )
        assertTrue(
            "应当显示不带占位符的兜底文案，实际语义树：$texts",
            texts.any { it.contains("without giving a reason") || it.contains("没有返回原因") },
        )
    }

    @Test
    fun wrongPasswordShowsServerDetailAsSecondaryLine() {
        showDialog(loginState(RomLoginError.WrongPassword, serverText))

        val texts = allTexts()
        assertFalse(
            "弹窗文本里不允许出现占位符原文，实际语义树：$texts",
            texts.any { placeholder.containsMatchIn(it) },
        )
        // 主文案（分类）+ 服务端原话（详情行）都在
        assertTrue(texts.any { it.contains("Sign-in failed") || it.contains("登录失败") })
        assertTrue(texts.any { it.contains("Server said: $serverText") })
    }

    @Test
    fun captchaStateAlsoStaysPlaceholderFree() {
        showDialog(loginState(RomLoginError.CaptchaRequired, serverText))
        val texts = allTexts()
        assertFalse(texts.any { placeholder.containsMatchIn(it) })
        assertTrue(texts.any { it.contains("captcha", ignoreCase = true) })
    }
}
