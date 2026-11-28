package com.mahcrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 终端页保留的**唯一复制方式**：长按选词 / 拖选 / 系统复制菜单（SelectionContainer）。
 *
 * 上一轮那两个「复制全部 / 复制最近一次命令输出」按钮已经删掉（用户明确要求只留选中复制），
 * 所以这里反过来钉住「按钮真的没了」，同时确认选中复制所依赖的逐行文本节点还在：
 *
 *  1. 输出区仍是 SelectionContainer + 每行一个 BasicText（跨行拖选的前提）；
 *  2. 页面上不再有任何复制按钮 / 复制工具条；
 *  3. 截图产物：只剩输出区与输入行的终端页。
 *
 * 长按选中本身没有放进 JVM 用例：Compose 的文本选择会挂系统放大镜（android.widget.Magnifier），
 * Robolectric 的阴影实现里 Surface 为空，一推进动画帧就在 Magnifier.dismiss 里 NPE（环境限制）。
 * 真机上是注入长按 + 截图核对的。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TerminalSelectionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private val seed = listOf(
        TerminalLine("Devices Tool 终端已就绪。", TerminalLine.Kind.Hint),
        TerminalLine("$ ls /dev/block/by-name", TerminalLine.Kind.Command),
        TerminalLine("boot", TerminalLine.Kind.Output),
        TerminalLine("dtbo", TerminalLine.Kind.Output),
        TerminalLine("$ id", TerminalLine.Kind.Command),
        TerminalLine("uid=0(root) gid=0(root)", TerminalLine.Kind.Output),
    )

    private fun setContent(lines: List<TerminalLine> = seed) {
        composeRule.setContent {
            DevicesToolTheme {
                CompositionLocalProvider(LocalTerminalSeedLines provides lines) {
                    TerminalScreen(onBack = {})
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 复制工具条与两个按钮都不该再存在（删除后回归这一条就够了）。 */
    @Test
    fun noCopyButtonsOnThePage() {
        setContent()
        composeRule.onNodeWithTag("terminal-copy-bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal-copy-all").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal-copy-last").assertDoesNotExist()
        composeRule.onNodeWithText("Copy all").assertDoesNotExist()
        composeRule.onNodeWithText("Copy last command output").assertDoesNotExist()
    }

    /**
     * 选中复制的前提：输出区每一行都是独立的文本节点（SelectionContainer 要能跨行拖选）。
     */
    @Test
    fun everyOutputLineIsItsOwnTextNode() {
        setContent()
        composeRule.onNodeWithTag("terminal-output").assertExists()
        composeRule.onNodeWithText("boot").assertExists()
        composeRule.onNodeWithText("dtbo").assertExists()
        composeRule.onNodeWithText("uid=0(root) gid=0(root)").assertExists()
        // 欢迎语也在输出区里（同样可以被长按选中）
        composeRule.onNodeWithText("Devices Tool 终端已就绪。").assertExists()
    }

    /** 截图：删掉复制按钮之后的终端页（只剩顶栏 / 输出区 / 常用命令 / 输入行 / 清空）。 */
    @Test
    fun terminalWithoutCopyButtonsScreenshot() {
        setContent()
        capture("40-terminal-selection")
    }
}
