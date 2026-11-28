package com.mahcrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 「功能」页：工具组里的「开发者选项」入口（从设置页搬过来）+ 截图。
 *
 * 截图产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class FeaturesDeveloperEntryScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun setFeaturesScreen(onOpenDeveloperOptions: () -> Unit = {}) {
        composeRule.setContent {
            DevicesToolTheme {
                FeaturesScreen(onOpenDeveloperOptions = onOpenDeveloperOptions)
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

    /** 「工具」组里多了开发者选项一行，点下去要真的打开那一页（回调被调用）。 */
    @Test
    fun developerOptionsEntryOpensThePage() {
        var opened = 0
        setFeaturesScreen(onOpenDeveloperOptions = { opened++ })

        composeRule.onNodeWithText("Developer options").assertExists()
        composeRule.onNodeWithText("Developer options").performClick()
        composeRule.waitForIdle()
        assertTrue("点「开发者选项」没有触发打开回调", opened == 1)

        // 工具组原有入口都还在（开发者选项是新增的一行，不是替换）
        composeRule.onNodeWithText("Terminal").assertExists()
        composeRule.onNodeWithText("ROM query").assertExists()
    }

    /** 截图：功能页（刷写 3 行 + 工具 3 行，最后一行是开发者选项）。 */
    @Test
    fun featuresScreenshot() {
        setFeaturesScreen()
        capture("16-features-developer-options")
    }
}
