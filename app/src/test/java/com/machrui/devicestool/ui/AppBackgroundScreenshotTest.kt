package com.machrui.devicestool.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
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
import com.machrui.devicestool.ui.component.BACKGROUND_IMAGE_TEST_TAG
import com.machrui.devicestool.ui.theme.DevicesToolTheme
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
 * 自定义背景在**整棵主界面**上的效果（Robolectric 真实渲染 + 导出 PNG）。
 *
 * 三页都要能透出背景：主页（底栏页）、设置页（底栏页）、以及功能页覆盖层
 * （覆盖层原来是 background(colorScheme.background) 铺满整屏的**不透明**色块，
 * 现在有自定义背景时那份 background 被换成透明，所以图能从下面透上来）。
 *
 * 测试图是程序生成的洋红 / 青 / 黄三色竖条（不往仓库里塞二进制资源，测试结束也不留文件）。
 * 产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppBackgroundScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    private companion object {
        /** 三档遮挡强度的截图名：15% / 45%（默认）/ 90%。 */
        const val SCRIM_SHOT_LOW = "54-home-scrim-15"
        const val SCRIM_SHOT_MID = "55-home-scrim-45"
        const val SCRIM_SHOT_HIGH = "56-home-scrim-90"
    }

    /** 生成一张三色竖条 PNG（够花，压在 scrim 下面也一眼能认出来）。 */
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
        val file = File(context.cacheDir, "app-background-test.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun settingsStore(background: Boolean, scrim: Float? = null): SettingsStore {
        val store = SettingsStore(context)
        store.completeOobe()
        if (background) {
            store.update { it.copy(customBackgroundUri = Uri.fromFile(testImage()).toString()) }
        }
        if (scrim != null) store.update { it.copy(backgroundScrim = scrim) }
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

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    /** 点底栏标签（与 ScreenshotTest 同一套兼容写法：先按 Role.Tab，再退回按文本）。 */
    private fun openTab(label: String) {
        val clickedAsTab = runCatching {
            composeRule.onNode(
                SemanticsMatcher("Tab '$label'") { node ->
                    node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        node.config.getOrNull(SemanticsProperties.Text)
                            ?.any { it.contains(label) } == true
                },
            ).performClick()
        }.isSuccess
        if (!clickedAsTab) {
            composeRule.onAllNodesWithText(label).onFirst().performClick()
        }
        composeRule.waitForIdle()
    }

    /** 主页：状态卡 + 设备信息下面能透出背景图。 */
    @Test
    fun homeTabShowsTheCustomBackground() {
        setMainContent(settingsStore(background = true))
        waitForBackgroundImage()
        capture("50-home-custom-background")
    }

    /** 设置页：PageScaffold 的整页底色也透明了，卡片之间能看到背景。 */
    @Test
    fun settingsTabShowsTheCustomBackground() {
        setMainContent(settingsStore(background = true))
        waitForBackgroundImage()
        openTab("Settings")
        capture("51-settings-custom-background")
    }

    /** 功能页覆盖层：原来是一整块不透明 background，现在图能透上来。 */
    @Test
    fun featurePageShowsTheCustomBackground() {
        setMainContent(settingsStore(background = true))
        waitForBackgroundImage()
        openTab("Features")
        composeRule.onAllNodesWithText("Partition flash / backup").onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_600)
        waitForBackgroundImage()
        capture("52-feature-custom-background")
    }

    /** 没选背景时不该出现那张图（默认纯色背景，与改动前一致）。 */
    @Test
    fun noImageIsDrawnWithoutACustomBackground() {
        setMainContent(settingsStore(background = false))
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        assertTrue(
            "没有自定义背景时不该画背景图",
            composeRule.onAllNodesWithTag(BACKGROUND_IMAGE_TEST_TAG).fetchSemanticsNodes().isEmpty(),
        )
        capture("53-home-default-background")
    }

    /**
     * 同一张背景图、三档遮挡强度（15% / 45% / 90%）的主页。
     *
     * 三件事一起验：
     *  1. **三张图明显不同**（遮挡越强，图片越淡）；
     *  2. 图片的透出程度随强度**单调下降**（15% 最花、90% 最平）—— 这就是「可调」的直观证据；
     *  3. 每一档都还看得到深色文字像素（正文没被背景冲淡）。
     *
     * 三档是**在同一次组合里**切过去的（store.update → 重组），顺带验证「换 scrim 不用重启」。
     */
    @Test
    fun scrimStrengthChangesTheHomePageLive() {
        val store = settingsStore(background = true, scrim = 0.15f)
        setMainContent(store)
        waitForBackgroundImage()
        capture(SCRIM_SHOT_LOW)

        store.update { it.copy(backgroundScrim = 0.45f) }
        composeRule.waitForIdle()
        capture(SCRIM_SHOT_MID)

        store.update { it.copy(backgroundScrim = 0.9f) }
        composeRule.waitForIdle()
        capture(SCRIM_SHOT_HIGH)

        val low = pixels(SCRIM_SHOT_LOW)
        val mid = pixels(SCRIM_SHOT_MID)
        val high = pixels(SCRIM_SHOT_HIGH)

        assertTrue("15% 与 45% 两档几乎没有区别，遮挡强度没生效", diffRatio(low, mid) > 0.15)
        assertTrue("45% 与 90% 两档几乎没有区别，遮挡强度没生效", diffRatio(mid, high) > 0.15)
        assertTrue("15% 与 90% 两档几乎没有区别，遮挡强度没生效", diffRatio(low, high) > 0.25)

        val saturatedLow = saturatedPixels(low)
        val saturatedMid = saturatedPixels(mid)
        val saturatedHigh = saturatedPixels(high)
        assertTrue(
            "背景透出程度没有随遮挡强度下降：15%=$saturatedLow 45%=$saturatedMid 90%=$saturatedHigh",
            saturatedLow > saturatedMid && saturatedMid > saturatedHigh,
        )

        listOf(SCRIM_SHOT_LOW to low, SCRIM_SHOT_MID to mid, SCRIM_SHOT_HIGH to high).forEach { (name, px) ->
            assertTrue("$name 里几乎没有深色文字像素，正文可能被背景冲淡了", darkPixels(px) > 500)
        }
    }

    /** 把截好的 PNG 读回像素数组（截图与断言用的是同一份文件，避免内存态与磁盘态不一致）。 */
    private fun pixels(name: String): IntArray {
        val file = File(outDir, "$name.png")
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
    }

    /** 两张图「明显不同」的像素占比（三通道差之和 > 12 才算不同）。 */
    private fun diffRatio(a: IntArray, b: IntArray): Double {
        var different = 0
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            val delta = abs((x shr 16 and 0xFF) - (y shr 16 and 0xFF)) +
                abs((x shr 8 and 0xFF) - (y shr 8 and 0xFF)) +
                abs((x and 0xFF) - (y and 0xFF))
            if (delta > 12) different++
        }
        return different.toDouble() / a.size
    }

    /** 彩色像素数：背景图是三色竖条，遮挡越强这些像素越接近主题色。 */
    private fun saturatedPixels(pixels: IntArray): Int = pixels.count { pixel ->
        val r = pixel shr 16 and 0xFF
        val g = pixel shr 8 and 0xFF
        val b = pixel and 0xFF
        maxOf(r, g, b) - minOf(r, g, b) > 60
    }

    /** 深色（正文）像素数：三档 scrim 下文字都必须是深的。 */
    private fun darkPixels(pixels: IntArray): Int = pixels.count { pixel ->
        val r = pixel shr 16 and 0xFF
        val g = pixel shr 8 and 0xFF
        val b = pixel and 0xFF
        r < 90 && g < 90 && b < 90
    }
}
