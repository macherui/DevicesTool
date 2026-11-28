package com.mahcrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 开发者选项页的截图测试（Robolectric 在 JVM 上真实渲染并导出 PNG）。
 *
 * 这一页原先只是设置页底部的一张卡，现在整块搬到「功能 → 开发者选项」的独立页面，
 * 页面逻辑不变：三个开关 + 重启 adbd，无 root 时整块禁用并在卡片顶部提示。
 * root 状态由参数直接给定，一次就能拍到「有 root（开关可点）」与「无 root（整块禁用 + 提示）」
 * 两种排布，不用去碰真机的 root 检测。产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DeveloperOptionsScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    /** 只渲染开发者选项页；root 状态由参数直接指定。 */
    private fun setDeveloperScreen(rootAvailable: Boolean) {
        composeRule.setContent {
            DevicesToolTheme {
                DeveloperOptionsScreen(
                    onBack = {},
                    rootAvailable = rootAvailable,
                )
            }
        }
    }

    /** 页面是 LazyColumn：滚到底确认四行都在、且底部留白正常。 */
    private fun scrollToBottom() {
        repeat(2) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst()
                    .performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun developerOptionsWithRoot() {
        setDeveloperScreen(rootAvailable = true)
        scrollToBottom()
        capture("30-dev-options-root")
    }

    @Test
    fun developerOptionsWithoutRoot() {
        setDeveloperScreen(rootAvailable = false)
        scrollToBottom()
        capture("31-dev-options-no-root")
    }
}
