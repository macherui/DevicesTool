package com.machrui.devicestool.ui.component

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.machrui.devicestool.romquery.RomLoginUiState
import com.machrui.devicestool.ui.screen.RomLoginDialog
import com.machrui.devicestool.ui.screen.RomLoginTags
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.File

/**
 * 自实现的文本选择工具条：**注入是否生效** + **只渲染当前可用的动作**。
 *
 * 长按选中本身没有放进 JVM 用例：Compose 的文本选择会挂系统放大镜
 *（android.widget.Magnifier），Robolectric 的阴影实现里 Surface 为空，一推进帧就 NPE
 *（已知环境限制，见 TerminalSelectionUiTest 的说明）。所以这里直接从
 * [androidx.compose.ui.platform.TextToolbar] 的**公开契约**驱动：
 *
 *  - [LocalTextToolbar] 里注入的必须是我们这个实现（Compose 的选区管理器就是从这里取工具条）；
 *  - showMenu 之后按回调的**非空与否**渲染按钮，status 变 Shown；
 *  - hide 之后按钮消失、status 变 Hidden；
 *  - 点按钮真的回调（复制 / 粘贴 / 剪切 / 全选的接线正确）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MiuixTextToolbarTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private val toolbar = MiuixTextToolbar()

    /** 选区矩形：随便一个窗口坐标，只为驱动定位。 */
    private val rect = Rect(120f, 640f, 640f, 700f)

    /** 1. 根部注入：内容子树里读到的 LocalTextToolbar 必须是我们这个实例。 */
    @Test
    fun providerInjectsMiuixTextToolbarIntoTheCompositionLocal() {
        var seen: TextToolbar? = null
        composeRule.setContent {
            DevicesToolTheme {
                MiuixTextToolbarProvider(toolbar = toolbar) {
                    // 探针：BasicTextField / SelectionContainer 内部就是这么取工具条的
                    seen = LocalTextToolbar.current
                    assertSame("LocalMiuixTextToolbar 也要能取到同一个实例", toolbar, LocalMiuixTextToolbar.current)
                }
            }
        }
        composeRule.waitForIdle()
        assertSame("LocalTextToolbar 必须被替换成 miuix 实现", toolbar, seen)
    }

    private fun setContentWithProvider(block: @androidx.compose.runtime.Composable () -> Unit = {}) {
        composeRule.setContent {
            DevicesToolTheme {
                MiuixTextToolbarProvider(toolbar = toolbar) { block() }
            }
        }
        composeRule.waitForIdle()
    }

    private fun text(id: Int): String =
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getString(id)

    /** 2. 只渲染「此刻可用」的动作：没有剪贴板内容 -> 不出现「粘贴」。 */
    @Test
    fun showMenuRendersOnlyTheActionsWithCallbacks() {
        setContentWithProvider()
        var copied = 0
        toolbar.showMenu(
            rect = rect,
            onCopyRequested = { copied++ },
            onPasteRequested = null,
            onCutRequested = {},
            onSelectAllRequested = {},
        )
        composeRule.waitForIdle()

        assertEquals(TextToolbarStatus.Shown, toolbar.status)
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_copy)).assertExists()
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_cut)).assertExists()
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_select_all)).assertExists()
        // 剪贴板为空：Compose 不给 onPasteRequested，工具条也就不该有「粘贴」
        composeRule.onAllNodesWithText(text(com.machrui.devicestool.R.string.text_toolbar_paste))
            .assertCountEquals(0)

        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_copy)).performClick()
        composeRule.waitForIdle()
        assertEquals("复制按钮必须回调 onCopyRequested", 1, copied)
    }

    /** 3. 有剪贴板内容时才出现「粘贴」，点它回调 onPasteRequested。 */
    @Test
    fun pasteAppearsOnlyWhenClipboardHasContent() {
        setContentWithProvider()
        var pasted = 0
        toolbar.showMenu(
            rect = rect,
            onCopyRequested = {},
            onPasteRequested = { pasted++ },
            onCutRequested = null,
            onSelectAllRequested = {},
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_paste)).assertExists()
        composeRule.onAllNodesWithText(text(com.machrui.devicestool.R.string.text_toolbar_cut))
            .assertCountEquals(0)

        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_paste)).performClick()
        composeRule.waitForIdle()
        assertEquals("粘贴按钮必须回调 onPasteRequested", 1, pasted)
    }

    /** 4. hide 之后工具条整个消失，status 回到 Hidden（选区管理器靠它决定手柄是否显示）。 */
    @Test
    fun hideRemovesTheToolbar() {
        setContentWithProvider()
        toolbar.showMenu(rect, onCopyRequested = {}, onPasteRequested = null, onCutRequested = {}, onSelectAllRequested = {})
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(MIUIX_TEXT_TOOLBAR_TAG).assertExists()

        toolbar.hide()
        composeRule.waitForIdle()

        assertEquals(TextToolbarStatus.Hidden, toolbar.status)
        composeRule.onNodeWithTag(MIUIX_TEXT_TOOLBAR_TAG).assertDoesNotExist()
        composeRule.onAllNodesWithText(text(com.machrui.devicestool.R.string.text_toolbar_copy))
            .assertCountEquals(0)
    }

    /** 登录弹窗 + 根部注入的工具条（截图与定位用例共用）。 */
    private fun showLoginWithToolbar() {
        val state = mutableStateOf(
            RomLoginUiState(
                showDialog = true,
                account = "13800138000",
                password = "hunter2hunter2",
            ),
        )
        composeRule.setContent {
            DevicesToolTheme {
                MiuixTextToolbarProvider(toolbar = toolbar) {
                    Scaffold {
                        RomLoginDialog(
                            login = state.value,
                            onDismiss = {},
                            onAccountChange = { state.value = state.value.copy(account = it) },
                            onPasswordChange = { state.value = state.value.copy(password = it) },
                            onGlobalChange = { state.value = state.value.copy(global = it) },
                            onSavePasswordChange = { state.value = state.value.copy(savePassword = it) },
                            onSubmit = {},
                            onSelectTwoFactor = {},
                            onTicketChange = { state.value = state.value.copy(ticket = it) },
                            onSubmitTicket = {},
                            onBackToCredentials = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 5. 工具条真的画在输入框上面：位置来自 showMenu 收到的选区矩形（截图核对观感）。 */
    @Test
    fun toolbarIsPositionedAboveTheSelectionAndMatchesMiuixStyle() {
        showLoginWithToolbar()

        // 用账号输入框的真实位置当选区矩形：工具条应当出现在它正上方
        val field = composeRule.onNodeWithTag(RomLoginTags.Account).fetchSemanticsNode().boundsInWindow
        assertTrue("账号输入框应当有非零尺寸", field.width > 0f && field.height > 0f)

        toolbar.showMenu(
            rect = field,
            onCopyRequested = {},
            onPasteRequested = {},
            onCutRequested = {},
            onSelectAllRequested = {},
        )
        composeRule.waitForIdle()

        val bar = composeRule.onNodeWithTag(MIUIX_TEXT_TOOLBAR_TAG).fetchSemanticsNode().boundsInWindow
        assertTrue(
            "工具条必须出现在选区上方（bar.bottom=" + bar.bottom + " field.top=" + field.top + "）",
            bar.bottom <= field.top,
        )
        assertTrue(
            "工具条应当在水平方向大致居中于选区（bar.center.x=" + bar.center.x +
                " field.center.x=" + field.center.x + "）",
            kotlin.math.abs(bar.center.x - field.center.x) < field.width / 2f,
        )

        capture("40-login-with-text-toolbar")
    }

    /** 6. 中文界面：同一个工具条（剪切 / 复制 / 粘贴 / 全选）——中文文案与截图一起核对。 */
    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
    fun zhLoginDialogShowsMiuixToolbar() {
        showLoginWithToolbar()
        val field = composeRule.onNodeWithTag(RomLoginTags.Account).fetchSemanticsNode().boundsInWindow
        toolbar.showMenu(
            rect = field,
            onCopyRequested = {},
            onPasteRequested = {},
            onCutRequested = {},
            onSelectAllRequested = {},
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_cut)).assertExists()
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_copy)).assertExists()
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_paste)).assertExists()
        composeRule.onNodeWithText(text(com.machrui.devicestool.R.string.text_toolbar_select_all)).assertExists()
        capture("42-login-with-text-toolbar-zh")
    }
}
