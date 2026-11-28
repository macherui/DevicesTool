package com.machrui.devicestool.ui.util

import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.machrui.devicestool.ui.component.LocalHasCustomBackground
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「局部不画不透明底」这条新路径的验证。
 *
 * 手法：在一整块**纯绿**底色上放被测组件，然后数截图里的绿色像素 ——
 *  - 组件把不透明底让开（[LocalHasCustomBackground] = true）→ 绿色透出来，绿色像素 > 0；
 *  - 组件照旧画主题底色（false）→ 一个绿色像素都不该有。
 *
 * 用绿色当信号色是因为主题里没有绿色：阈值不会误判。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class CustomBackgroundLocalTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val marker = Color(0xFF00FF00)

    private fun markerUnderlay(customBackground: Boolean, content: @Composable () -> Unit) {
        composeRule.setContent {
            DevicesToolTheme {
                Box(Modifier.fillMaxSize().background(marker)) {
                    if (customBackground) {
                        CompositionLocalProvider(LocalHasCustomBackground provides true) { content() }
                    } else {
                        content()
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 截图里「纯绿」（信号色）像素的数量，抽样每 4 像素一次。 */
    private fun markerPixels(): Int {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        var count = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                if (AndroidColor.green(pixel) > 200 &&
                    AndroidColor.red(pixel) < 60 &&
                    AndroidColor.blue(pixel) < 60
                ) {
                    count++
                }
                x += 4
            }
            y += 4
        }
        return count
    }

    @Test
    fun localDefaultsToNoCustomBackground() {
        var seen = true
        composeRule.setContent {
            seen = LocalHasCustomBackground.current
        }
        composeRule.waitForIdle()
        assertFalse("默认必须是「没有自定义背景」，否则所有页面都会被改成透明底", seen)
    }

    @Test
    fun featureWindowIsTransparentWithACustomBackground() {
        markerUnderlay(customBackground = true) {
            FeatureWindow(onDismiss = {}, predictiveBackEnabled = false, backEnabled = false) {}
        }
        assertTrue("有自定义背景时功能页覆盖层必须让背景图透上来", markerPixels() > 0)
    }

    @Test
    fun featureWindowKeepsTheThemeBackgroundWithoutOne() {
        markerUnderlay(customBackground = false) {
            FeatureWindow(onDismiss = {}, predictiveBackEnabled = false, backEnabled = false) {}
        }
        assertEquals("没有自定义背景时覆盖层仍铺主题底色（与改动前一致）", 0, markerPixels())
    }

    @Test
    fun pageScaffoldIsTransparentWithACustomBackground() {
        markerUnderlay(customBackground = true) {
            PageScaffold(title = "Test", isBlurEnabled = false) {}
        }
        assertTrue("有自定义背景时页面根容器必须是透明底，图片才透得上来", markerPixels() > 0)
    }

    @Test
    fun pageScaffoldKeepsTheThemeBackgroundWithoutOne() {
        markerUnderlay(customBackground = false) {
            PageScaffold(title = "Test", isBlurEnabled = false) {}
        }
        assertEquals("没有自定义背景时页面根容器仍是 miuix 默认 surface", 0, markerPixels())
    }
}
