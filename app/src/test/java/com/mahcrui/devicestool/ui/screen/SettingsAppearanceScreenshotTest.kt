package com.mahcrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.mahcrui.devicestool.data.SettingsStore
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 设置页「外观与界面」合并卡片：排版（行序 / 字号 / 行距）+ 截图。
 *
 * 三条硬指标：
 *  1. 只剩**一张**卡片：原来的 SmallTitle「Theme」「Interface」不再出现，换成「Appearance & interface」；
 *  2. **官方行与自绘行的标题逐像素同高**（字号统一到 miuix 偏好项的 headline1），
 *     尾随百分比走摘要档（body2），不再出现 17sp / 15sp / 13sp 混排；
 *  3. 背景图片行能在「未选择 / 已选择 + 清除」之间切换。
 *
 * 产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsAppearanceScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 设置页里的设置对象；改它就是改界面（与生产里 MainScreen 的用法一致）。 */
    private lateinit var store: SettingsStore

    private fun setSettingsScreen(monet: Boolean = false) {
        val settingsStore = SettingsStore(context).apply { completeOobe() }
        if (monet) settingsStore.update { it.copy(monetEnabled = true) }
        store = settingsStore
        // 直接读 store.settings（它是 mutableStateOf）：测试里 store.update 也会触发重组，
        // 不用再自己维护一份快照
        composeRule.setContent {
            DevicesToolTheme(settings = settingsStore.settings) {
                SettingsScreen(
                    settings = settingsStore.settings,
                    onChange = { transform -> settingsStore.update(transform) },
                    onOpenAbout = {},
                    onOpenLog = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    private fun scrollDown(times: Int = 1) {
        repeat(times) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst()
                    .performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    /** 某个文字的**叶子节点**高度（px）：同一档字号 + 同一档行高的标题必然同高。 */
    private fun textHeight(text: String): Int =
        composeRule.onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode().size.height

    private fun exists(text: String): Boolean =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** 卡片合并了：只剩「Appearance & interface」，旧的 Theme / Interface 两个小标题消失。 */
    @Test
    fun oneAppearanceCardReplacesThemeAndInterface() {
        setSettingsScreen()
        assertTrue("合并后的卡片标题不见了", exists("Appearance & interface"))
        assertTrue("旧的「Theme」分组标题还在", !exists("Theme"))
        assertTrue("旧的「Interface」分组标题还在", !exists("Interface"))

        // 合并后的行序（自上而下）在这一页里一个都不能少
        listOf(
            "System", // 明暗模式
            "OS4 glass interface",
            "Card glow frame",
            "Enable Monet colors",
            "Blur",
            "Seamless page animation",
            "Predictive back animation",
            "Predictive back max progress",
            "Interface scale",
            "Background image",
        ).forEach { label ->
            assertTrue("合并卡片少了这一行：$label", exists(label))
        }
    }

    /** 官方偏好项（SwitchPreference）与自绘行（百分比行 / 背景行）的标题必须同高。 */
    @Test
    fun rowTitlesUseTheSameFontSize() {
        setSettingsScreen()
        val official = listOf(
            "OS4 glass interface",
            "Card glow frame",
            "Enable Monet colors",
            "Blur",
            "Seamless page animation",
            "Predictive back animation",
        )
        val custom = listOf(
            "Predictive back max progress",
            "Interface scale",
            "Background image",
        )
        val heights = (official + custom).associateWith { textHeight(it) }
        println("[title-heights] $heights")
        assertEquals("行标题高度不一致（字号 / 行高没统一）：$heights", 1, heights.values.distinct().size)
    }

    /** 摘要同样统一到 body2：官方摘要与自绘摘要的单行高度必须一致。 */
    @Test
    fun summariesUseTheSameFontSize() {
        setSettingsScreen()
        val heights = listOf(
            "Blur the top and bottom bars", // 官方 SwitchPreference 摘要（单行）
            "Adjust the global display scale", // 自绘 SettingRow 摘要（单行）
            "Not selected", // 自绘背景行的摘要（单行）
        ).associateWith { textHeight(it) }
        println("[summary-heights] $heights")
        assertEquals("摘要高度不一致（字号没统一）：$heights", 1, heights.values.distinct().size)
    }

    /** 背景行：未选择 → 已选择（多出「清除」）→ 再清除回未选择。 */
    @Test
    fun backgroundRowSwitchesBetweenNotSelectedAndSelected() {
        setSettingsScreen()
        assertTrue("默认必须是「未选择」", exists("Not selected"))
        assertTrue("未选择时不该有「清除」", !exists("Clear"))

        store.update { it.copy(customBackgroundUri = "content://media/external/images/media/7") }
        composeRule.waitForIdle()
        assertTrue("选了图之后要显示「已选择」", exists("Selected"))
        assertTrue("已选择时要给出「清除」按钮", exists("Clear"))

        store.update { it.copy(customBackgroundUri = null) }
        composeRule.waitForIdle()
        assertTrue("清除后要回到「未选择」", exists("Not selected"))
        assertTrue("清除后「清除」按钮要消失", !exists("Clear"))
    }

    /** 截图 1：合并后的卡片顶部（明暗 → Monet → 模糊 → 一镜到底）。 */
    @Test
    fun settingsAppearanceTopScreenshot() {
        setSettingsScreen()
        capture("40-settings-appearance-top")
    }

    /** 截图 2：往下滚，看自绘行（百分比 / 缩放 / 背景图片）与官方行是否同一套排版。 */
    @Test
    fun settingsAppearanceCustomRowsScreenshot() {
        setSettingsScreen()
        scrollDown(2)
        capture("41-settings-appearance-custom-rows")
    }

    /** 截图 3：已选背景图的状态（「已选择」+「清除」）。 */
    @Test
    fun settingsBackgroundSelectedScreenshot() {
        setSettingsScreen()
        store.update { it.copy(customBackgroundUri = "content://media/external/images/media/7") }
        composeRule.waitForIdle()
        scrollDown(2)
        capture("42-settings-background-selected")
    }

    /** 截图 4：打开 Monet 后主色行 + 调色板行展开在卡片里（同一张卡内的自绘行）。 */
    @Test
    fun settingsMonetExpandedScreenshot() {
        setSettingsScreen(monet = true)
        scrollDown(1)
        capture("43-settings-monet-expanded")
    }
}
