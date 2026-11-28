package com.machrui.devicestool.ui.util

import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.machrui.devicestool.ui.component.LocalGlassBackdrop
import com.machrui.devicestool.ui.component.LocalHasCustomBackground
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [AppCard] 在「有 / 没有自定义背景」和「玻璃这一步抛异常」三种情况下的**像素证据**。
 *
 * 手法与 [com.machrui.devicestool.ui.util.CustomBackgroundLocalTest] 一致：
 * 整屏铺一块**纯绿**信号色当底，再看卡片中心的像素 ——
 *
 *  - 不透明兜底（改动前的行为 / 崩溃后自愈的行为）→ 一点绿都透不出来（绿-红 ≈ 0）；
 *  - 半透明（有自定义背景时的新做法）→ 绿色透上来（绿-红 明显 > 0）。
 *
 * 第三条用例正是需求里要的「模拟 glassPanel 抛异常 → 回退不透明」：
 * 用 [GlassPanelGuard.injectedFailure] 注入一个异常，卡片必须退回不透明而不是崩。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppCardGlassRenderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 信号色：主题里没有绿色，阈值不会误判。 */
    private val marker = Color(0xFF00FF00)

    @Before
    fun setUp() {
        GlassPanelGuard.resetForTests()
        GlassDiagnostics.resetForTests()
    }

    @After
    fun tearDown() {
        GlassPanelGuard.resetForTests()
        GlassDiagnostics.resetForTests()
    }

    /** 在整屏绿色上放一张卡片；customBackground 决定 [LocalHasCustomBackground]。 */
    private fun cardUnderMarker(customBackground: Boolean) {
        composeRule.setContent {
            DevicesToolTheme {
                Box(Modifier.fillMaxSize().background(marker)) {
                    CompositionLocalProvider(LocalHasCustomBackground provides customBackground) {
                        // 注意：这里**不** provide LocalGlassBackdrop（默认 null）——
                        // 顺带验证「记录层为 null 时安全」。
                        AppCard(modifier = Modifier.fillMaxSize()) {}
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 卡片中心像素 = 卡面填充实际呈现出来的样子。 */
    private fun cardPixel(): Int {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    }

    /** 绿色信号透出来的程度（绿通道 - 红通道）。 */
    private fun greenBleed(pixel: Int): Int =
        AndroidColor.green(pixel) - AndroidColor.red(pixel)

    @Test
    fun cardIsOpaqueWithoutACustomBackground() {
        cardUnderMarker(customBackground = false)
        val pixel = cardPixel()
        assertEquals("卡片必须完全不透明（与改动前逐像素一致）", 255, AndroidColor.alpha(pixel))
        assertTrue(
            "没有自定义背景时不该透出任何底色（绿-红=" + greenBleed(pixel) + "）",
            greenBleed(pixel) <= 2,
        )
    }

    @Test
    fun cardLetsTheCustomBackgroundThrough() {
        cardUnderMarker(customBackground = true)
        val pixel = cardPixel()
        assertEquals("半透明不能变成半张图（alpha 仍须是 255）", 255, AndroidColor.alpha(pixel))
        assertTrue(
            "有自定义背景时卡片必须半透明（绿-红=" + greenBleed(pixel) + "，应该明显大于 0）",
            greenBleed(pixel) > 20,
        )
    }

    /** 需求里点名的那条：glassPanel 抛异常时 AppCard 必须回退到不透明，而不是闪退。 */
    @Test
    fun aThrowingGlassPanelFallsBackToTheOpaqueCard() {
        GlassPanelGuard.injectedFailure =
            IllegalStateException("construction of array type 'float2[25]' is not supported")
        cardUnderMarker(customBackground = true)
        val pixel = cardPixel()
        assertTrue(
            "玻璃这一步抛异常后必须回退不透明（绿-红=" + greenBleed(pixel) + "）",
            greenBleed(pixel) <= 2,
        )
        val logged = com.machrui.devicestool.logging.AppLog.snapshot()
            .filter { it.tag == GlassDiagnostics.TAG }
        assertTrue("异常必须落进应用内日志（tag=glass）：" + logged.map { it.message }, logged.isNotEmpty())
    }

    /** 记录层为 null（没有背景 / API<33 / 画不了 shader）时不能 NPE。 */
    @Test
    fun nullGlassBackdropIsSafe() {
        var composed = 0
        composeRule.setContent {
            DevicesToolTheme {
                Box(Modifier.fillMaxSize().background(marker)) {
                    CompositionLocalProvider(
                        LocalHasCustomBackground provides true,
                        LocalGlassBackdrop provides null,
                    ) {
                        AppCard(modifier = Modifier.fillMaxSize()) { composed++ }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue("卡片必须画出来（记录层为 null 不是错误状态）", composed > 0)
        assertEquals(255, AndroidColor.alpha(cardPixel()))
    }
}
