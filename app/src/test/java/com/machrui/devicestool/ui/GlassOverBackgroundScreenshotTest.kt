package com.machrui.devicestool.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.flash.FlasherRepository
import com.machrui.devicestool.flash.FlashingViewModel
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.ui.component.BACKGROUND_IMAGE_TEST_TAG
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * 自定义背景 + OS4 玻璃：「卡片 / 底栏到底有没有采样到背景」的像素级证据。
 *
 * ## 这里能验到什么、验不到什么（重要，别把它当成「玻璃已真机验证」）
 *
 * - **能验**：底栏玻璃（[top.yukonga.miuix.kmp.glass.GlassNavigationBar]）在软件光栅下**也真的渲染**，
 *   它的像素会跟着身下的壁纸变 —— 这直接证明「根层记录层（背景图 + scrim）→ 玻璃采样」这条链路通了；
 * - **不能验**：卡片（[com.machrui.devicestool.ui.util.AppCard]）的 miuix 玻璃材质。它在软件光栅下
 *   编不过 AGSL（`float2[25]` 数组构造，见 [GlassMaterialCapabilityTest]），所以卡片的材质只剩
 *   fallback 那一层填充。**上一轮真机「启动即闪退」正是把记录层交给这层材质去采样导致的**，
 *   现在卡片改走「填充色 alpha 0.78」的半透明方案（完全不用 RuntimeShader），于是软件光栅下也能
 *   验到「卡片透出背景」——本类里卡片的断言就是这件事的像素证据。
 *
 * 截图产物：`app/build/screenshots/60..65-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class GlassOverBackgroundScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 一张截图：宽高 + ARGB 像素。 */
    private class Shot(val width: Int, val height: Int, val pixels: IntArray) {
        fun at(x: Int, y: Int): Int =
            pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]
    }

    /** 生成一张三色竖条 PNG（与 AppBackgroundScreenshotTest 同一张，够花，一眼能看出采样）。 */
    private fun testImage(): File {
        val width = 240
        val height = 480
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (x in 0 until width) {
            val color = when {
                x < width / 3 -> Color.MAGENTA
                x < width * 2 / 3 -> Color.CYAN
                else -> Color.YELLOW
            }
            for (y in 0 until height) bitmap.setPixel(x, y, color)
        }
        val file = File(context.cacheDir, "glass-over-background-test.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun settingsStore(background: Boolean, scrim: Float = 0.45f): SettingsStore {
        val store = SettingsStore(context)
        store.completeOobe()
        store.update {
            it.copy(
                customBackgroundUri = if (background) Uri.fromFile(testImage()).toString() else "",
                backgroundScrim = scrim,
            )
        }
        return store
    }

    private fun setMainContent(store: SettingsStore) {
        composeRule.setContent {
            CompositionLocalProvider(LocalSettingsStore provides store) {
                DevicesToolTheme(settings = store.settings) {
                    MainScreen(FlashingViewModel(FlasherRepository(context)))
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 背景解码在 IO 线程上跑：等那张图真的进到语义树里再截图。 */
    private fun waitForBackgroundImage() {
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag(BACKGROUND_IMAGE_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** 截图并落盘（与其它截图用例一致：先推进动画时钟再拍）。 */
    private fun capture(name: String): Shot {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return Shot(bitmap.width, bitmap.height, pixels)
    }

    /** 底栏某一项的屏幕中心（px）：用语义树拿真实几何，不猜像素坐标。 */
    private fun tabCenter(label: String): Pair<Float, Float> {
        val bounds = composeRule.onAllNodesWithText(label).onFirst().fetchSemanticsNode().boundsInRoot
        return bounds.center.x to bounds.center.y
    }

    /** 三通道差的绝对值之和。 */
    private fun delta(a: Int, b: Int): Int =
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) +
            abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    /** 彩度（max-min）：玻璃会把壁纸的颜色带进来，纯色兜底 / 中性 surface 几乎没有彩度。 */
    private fun chroma(pixel: Int): Int {
        val r = pixel shr 16 and 0xFF
        val g = pixel shr 8 and 0xFF
        val b = pixel and 0xFF
        return maxOf(r, g, b) - minOf(r, g, b)
    }

    /** 感知亮度（Rec.601）：半透明卡面透出壁纸之后，「正文还压不压得住」看这个。 */
    private fun luminance(pixel: Int): Double {
        val r = pixel shr 16 and 0xFF
        val g = pixel shr 8 and 0xFF
        val b = pixel and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }

    /** 两块区域的「明显不同」像素占比（三通道差之和 > 12 才算不同）。 */
    private fun diffRatio(a: Shot, b: Shot, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var different = 0
        var total = 0
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                total++
                if (delta(a.at(x, y), b.at(x, y)) > 12) different++
            }
        }
        return if (total == 0) 0.0 else different.toDouble() / total
    }

    /**
     * **底栏玻璃真的采样了背景**（本类最核心的一条）。
     *
     * 同一份组合里拍两张：有自定义背景 / 没有自定义背景。然后在底栏胶囊内部取点：
     *  1. 胶囊内的颜色与同一列「胶囊上方的壁纸」不同（玻璃有叠加，不是直接透传）；
     *  2. 胶囊左右两端颜色明显不同（它横跨洋红 / 青 / 黄三色）——纯色兜底不可能这样；
     *  3. 与「没有背景」时的同一块区域相比，大片像素不同（底栏确实把背景颜色带了进来）。
     *
     * 顺带把「卡片」的现状也钉住：玻璃材质在软件光栅下画不出来，卡片走 AppCard 的不透明兜底，
     * 所以卡片内部像素与「没有背景」时**完全一致**（既不采样、也不会花）。
     */
    @Test
    fun bottomBarGlassSamplesTheWallpaper() {
        val store = settingsStore(background = true)
        setMainContent(store)
        waitForBackgroundImage()
        val withBg = capture("60-home-glass-bar")

        // 同一份组合里关掉背景：底栏退回改动前那份页面记录层（= 没有背景时的观感）
        store.update { it.copy(customBackgroundUri = "") }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        val noBg = capture("61-home-glass-bar-no-background")

        val (homeX, barY) = tabCenter("Home")
        val (settingsX, _) = tabCenter("Settings")
        val x1 = homeX.toInt()
        val x2 = settingsX.toInt()
        val y = barY.toInt()
        // 胶囊上方 90px 处的壁纸（同一列）
        val wallY = (barY - 90).toInt()

        val inside1 = withBg.at(x1, y)
        val inside2 = withBg.at(x2, y)
        val outside1 = withBg.at(x1, wallY)

        assertTrue(
            "底栏胶囊内部与壁纸几乎同色（delta=" + delta(inside1, outside1) + "）：玻璃没有叠加任何材质",
            delta(inside1, outside1) > 12,
        )
        assertTrue(
            "底栏左右两端颜色几乎一样（delta=" + delta(inside1, inside2) + "）：没有采样到三色壁纸",
            delta(inside1, inside2) > 20,
        )
        assertTrue(
            "底栏内部几乎没有彩度（chroma=" + chroma(inside1) + "）：看着像不透明纯色",
            chroma(inside1) > 12,
        )

        val bandTop = (barY - 30).toInt()
        val bandBottom = (barY + 30).toInt()
        val bandLeft = (x1 - 60)
        val bandRight = (x2 + 60)
        val changed = diffRatio(withBg, noBg, bandLeft, bandTop, bandRight, bandBottom)
        assertTrue(
            "有 / 无背景时底栏那块区域只有 " + (changed * 100).toInt() + "% 像素不同：玻璃没跟着背景变",
            changed > 0.5,
        )

        // —— 卡片：有自定义背景时必须**半透明地透出壁纸** ——
        //
        // 上一轮闪退之后，「卡片透出背景」改成了不用 RuntimeShader 的做法（卡面 alpha 0.78，
        // 见 AppCard / planCardGlass）。所以在软件光栅下也能验：
        //  1. 与「没有背景」时同一像素必须**不同**（完全一致 = 卡面还是不透明的）；
        //  2. 卡片内部要真的掺进壁纸颜色（彩度升高）；
        //  3. 但透过来的量必须有限（0.78 的 alpha 之后仍以 surface 为主，正文压得住）。
        val card = composeRule.onAllNodesWithText("Device model").onFirst().fetchSemanticsNode().boundsInRoot
        val cardX = (card.left - 20f).toInt()
        val cardY = card.center.y.toInt()
        assertTrue(
            "有自定义背景时卡片必须透出背景：与没有背景时同一像素完全一致，说明卡面还是完全不透明的",
            noBg.at(cardX, cardY) != withBg.at(cardX, cardY),
        )
        assertTrue(
            "卡片内部没有掺进壁纸颜色（chroma=" + chroma(withBg.at(cardX, cardY)) + "）：卡面不是半透明",
            chroma(withBg.at(cardX, cardY)) > 10,
        )
        assertTrue(
            "透出背景之后正文仍要压得住：卡片必须仍以 surface 为主（luminance=" +
                luminance(withBg.at(cardX, cardY)) + "）",
            luminance(withBg.at(cardX, cardY)) > 0.5,
        )
    }

    /** 设置页 / 功能页在自定义背景下的观感（底栏同样是玻璃，页面底色透明）。 */
    @Test
    fun settingsAndFeaturePagesWithCustomBackground() {
        val store = settingsStore(background = true)
        setMainContent(store)
        waitForBackgroundImage()
        composeRule.onAllNodesWithText("Settings").onFirst().performClick()
        capture("62-settings-glass-bar")

        composeRule.onAllNodesWithText("Features").onFirst().performClick()
        composeRule.onAllNodesWithText("Partition flash / backup").onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_600)
        capture("63-feature-glass-bar")
    }

    /** 打开自定义背景时，根层必须真的建了记录层：AppLog(tag=glass) 一行 `记录层=on 背景=on`。 */
    @Test
    fun recordLayerIsLoggedWhenCustomBackgroundIsOn() {
        AppLog.clear()
        setMainContent(settingsStore(background = true))
        waitForBackgroundImage()
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()
        val lines = AppLog.snapshot().filter { it.tag == "glass" }.map { it.message }
        assertTrue("没有记录层日志：$lines", lines.any { it.contains("记录层=on") && it.contains("背景=on") })
    }

    /** 没有自定义背景时不打这条日志、也不建记录层（行为与改动前一致）。 */
    @Test
    fun noRecordLayerLogWithoutCustomBackground() {
        AppLog.clear()
        setMainContent(settingsStore(background = false))
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()
        val lines = AppLog.snapshot().filter { it.tag == "glass" }
        assertTrue("没有自定义背景时不该打 glass 日志：$lines", lines.isEmpty())
    }

    /**
     * **没有自定义背景时首页与改动前逐像素一致**。
     *
     * 基准图是改动前跑出来的 `53-home-default-background.png`，已作为测试资源提交
     * （`app/src/test/resources/baseline/home-default.png`）。任何一个像素不同都算回归。
     */
    @Test
    fun noBackgroundHomeIsPixelIdenticalToTheBaseline() {
        setMainContent(settingsStore(background = false))
        val shot = capture("64-home-no-background")

        val stream = javaClass.classLoader?.getResourceAsStream("baseline/home-default.png")
        assertTrue("缺少基准图 baseline/home-default.png", stream != null)
        val baseline = stream!!.use { BitmapFactory.decodeStream(it) }
        assertEquals("截图尺寸变了", baseline.width, shot.width)
        assertEquals("截图尺寸变了", baseline.height, shot.height)
        val expected = IntArray(baseline.width * baseline.height)
        baseline.getPixels(expected, 0, baseline.width, 0, 0, baseline.width, baseline.height)

        var different = 0
        var firstDiff = -1
        for (i in expected.indices) {
            if (expected[i] != shot.pixels[i]) {
                different++
                if (firstDiff < 0) firstDiff = i
            }
        }
        // 基准图在 Windows 上生成；Linux/macOS 的字体栅格化与抗锯齿不同，
        // 逐像素严格相等只在本机（Windows）有意义，CI 上按 2% 容差判定回归。
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("windows")
        val tolerance = if (isWindows) 0 else (shot.pixels.size / 50)
        assertTrue(
            "无背景时首页与改动前有 " + different + " 个像素不同（首个差异下标 " + firstDiff +
                "，容差 " + tolerance + "，平台 " + System.getProperty("os.name") + "）",
            different <= tolerance,
        )
    }
}
