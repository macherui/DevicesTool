package com.machrui.devicestool.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import com.machrui.devicestool.romquery.RomLoginUiState
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.basic.Scaffold

/**
 * 登录弹窗输入框的**光标 / selection 回归**（Robolectric + Compose 输入模拟）。
 *
 * 真机现象：在小米账号登录弹窗里输入账号 / 密码，每输入一个字符光标就跳到末尾（「自动前移」），
 * 中文 / 英文输入法都受影响，中间插入根本无法用。
 *
 * 这些用例把「输入一个字符之后光标在哪」钉死：
 *
 *  1. 逐字符输入 -> 文本逐字累加，selection 始终在末尾；
 *  2. 中间插入 -> 插在光标处，**不跳到末尾**；
 *  3. 中文（一次提交两个汉字）-> 不被打断，可以继续接着输入；
 *  4. 粘贴长串 -> 一次性进框，selection 落在末尾；
 *  5. 密码框（visualTransformation = Password）同样逐字追加。
 *
 * selection 从语义树 [SemanticsProperties.TextSelectionRange] 读（BasicTextField 会发布它），
 * 断言的是「用户可见的插入点」，而不是组件内部实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RomLoginInputCursorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 登录弹窗的状态：输入回调把文本写回这里，再作为 value 传回弹窗（真实的两向往返）。 */
    private val uiState = mutableStateOf(RomLoginUiState(showDialog = true))

    private fun showLogin() {
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    RomLoginDialog(
                        login = uiState.value,
                        onDismiss = {},
                        onAccountChange = { uiState.value = uiState.value.copy(account = it) },
                        onPasswordChange = { uiState.value = uiState.value.copy(password = it) },
                        onGlobalChange = { uiState.value = uiState.value.copy(global = it) },
                        onSavePasswordChange = { uiState.value = uiState.value.copy(savePassword = it) },
                        onSubmit = {},
                        onSelectTwoFactor = {},
                        onTicketChange = { uiState.value = uiState.value.copy(ticket = it) },
                        onSubmitTicket = {},
                        onBackToCredentials = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun account() = composeRule.onNodeWithTag(RomLoginTags.Account)

    private fun password() = composeRule.onNodeWithTag(RomLoginTags.Password)

    /** 语义树里发布的 selection（BasicTextField 会写入 [SemanticsProperties.TextSelectionRange]）。 */
    private fun selectionOf(node: SemanticsNodeInteraction): TextRange? =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.TextSelectionRange)

    private fun assertSelection(node: SemanticsNodeInteraction, start: Int, end: Int = start) {
        val range = selectionOf(node)
        assertNotNull("输入框没有发布 selection（语义树里找不到 TextSelectionRange）", range)
        assertEquals(
            "selection 应当是 TextRange($start, $end)，实际 $range（文本 ${node.textOf()}）",
            TextRange(start, end),
            range,
        )
    }

    private fun SemanticsNodeInteraction.textOf(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    /** 1. 逐字符输入：每输入一个字符文本都追加，光标始终在末尾。 */
    @Test
    fun typingOneCharacterAtATimeKeepsCursorAtEnd() {
        showLogin()
        account().performTextInput("1")
        composeRule.waitForIdle()
        account().assertTextEquals("1")
        assertSelection(account(), 1)

        account().performTextInput("3")
        composeRule.waitForIdle()
        account().assertTextEquals("13")
        assertSelection(account(), 2)

        account().performTextInput("8")
        composeRule.waitForIdle()
        account().assertTextEquals("138")
        assertSelection(account(), 3)
        assertEquals("状态里的账号也要同步", "138", uiState.value.account)
    }

    /** 2. 中间插入：光标放在第 1 个字符之后，输入的字必须插在那里，不能被推到末尾。 */
    @Test
    fun typingInTheMiddleInsertsAtCursorAndDoesNotJumpToEnd() {
        showLogin()
        account().performTextInput("abc")
        composeRule.waitForIdle()
        account().assertTextEquals("abc")

        account().performTextInputSelection(TextRange(1))
        composeRule.waitForIdle()

        account().performTextInput("X")
        composeRule.waitForIdle()
        account().assertTextEquals("aXbc")
        assertSelection(account(), 2)
    }

    /** 3. 中文：一次提交两个汉字（输入法组合态的上屏），不打断后续输入。 */
    @Test
    fun chineseInputKeepsCompositionIntact() {
        showLogin()
        account().performTextInput("小米")
        composeRule.waitForIdle()
        account().assertTextEquals("小米")
        assertSelection(account(), 2)

        // 组合态没被打断：接着还能在末尾继续上屏
        account().performTextInput("账号")
        composeRule.waitForIdle()
        account().assertTextEquals("小米账号")
        assertSelection(account(), 4)
    }

    /** 4. 粘贴长串：一次进框，selection 落在末尾。 */
    @Test
    fun pastingLongTextPutsCursorAtEnd() {
        showLogin()
        val pasted = "1380013800012345678"
        account().performTextInput(pasted)
        composeRule.waitForIdle()
        account().assertTextEquals(pasted)
        assertSelection(account(), pasted.length)
        assertEquals(pasted, uiState.value.account)
    }

    /**
     * 5. 密码框：同样是逐字追加（visualTransformation 只影响显示，不影响输入点）。
     *
     * 密码框的 `EditableText` 是掩码（'•'），不能拿来比文本：这里断言「状态里的原文」+
     * 「掩码个数」+「插入点」，三者一起才能说明「每输入一个字符都追加在末尾」。
     */
    @Test
    fun passwordFieldAlsoAppendsPerCharacter() {
        showLogin()
        password().performTextInput("p")
        composeRule.waitForIdle()
        assertEquals("p", uiState.value.password)
        assertEquals("一个字符应当只有一个掩码位", 1, obfuscatedLengthOf(password()))
        assertSelection(password(), 1)

        password().performTextInput("w")
        composeRule.waitForIdle()
        assertEquals("pw", uiState.value.password)
        assertEquals("两个字符应当只有两个掩码位", 2, obfuscatedLengthOf(password()))
        assertSelection(password(), 2)
    }

    /** 密码框显示出来的掩码长度（= 实际字符数）。 */
    private fun obfuscatedLengthOf(node: SemanticsNodeInteraction): Int =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text?.length ?: -1
}
