package com.machrui.devicestool.ui.util

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * 第 1 条：[BlurredBar] 里那段 `graphicsLayer { alpha = … }` 死分支删除后**渲染逐像素不变**。
 *
 * [TopBarBlurConfig.ScrollFadeDistance] 恒为 0.dp，那段分支的 alpha 永远算成 1f；
 * 这里把「改动前的实现」原样复刻一份（带 graphicsLayer）与当前实现**同屏左右并排**渲染，
 * 按语义树给出的两块矩形逐像素比较——任何一个像素不同都算回归。
 *
 * 产物：`app/build/screenshots/28-blur-ext-legacy-vs-current.png`（左 = 改动前，右 = 当前）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class BlurExtDeadBranchTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 改动前的 BlurredBar：带那段恒为 1f 的 graphicsLayer。 */
    @Composable
    private fun LegacyBlurredBar(
        backdrop: LayerBackdrop?,
        blurEnabled: Boolean,
        content: @Composable () -> Unit,
    ) {
        val blurActive = blurEnabled && backdrop != null
        Box {
            if (blurActive) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = 1f }
                        .progressiveTextureBlur(
                            backdrop = backdrop,
                            shape = RectangleShape,
                            gradient = ProgressiveBlur.Top.copy(curve = TopBarBlurConfig.GradientCurve),
                            blurRadius = TopBarBlurConfig.BlurRadius,
                            colors = BlurDefaults.blurColors(
                                blendColors = listOf(
                                    BlendColorEntry(
                                        color = MiuixTheme.colorScheme.surface
                                            .copy(alpha = TopBarBlurConfig.SurfaceAlpha),
                                    ),
                                ),
                            ),
                        ),
                )
            }
            content()
        }
    }

    /** 半屏页面：内容层 + 顶栏渐进模糊（legacy = 改动前实现）。 */
    @Composable
    private fun Half(legacy: Boolean, modifier: Modifier) {
        val backdrop = rememberLayerBackdrop()
        Box(modifier) {
            Column(
                Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop),
            ) {
                repeat(12) { row ->
                    Text("row " + row, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .align(Alignment.TopCenter),
            ) {
                if (legacy) {
                    LegacyBlurredBar(backdrop = backdrop, blurEnabled = true) {
                        Text("Top bar", modifier = Modifier.padding(16.dp))
                    }
                } else {
                    BlurredBar(backdrop = backdrop, blurEnabled = true) {
                        Text("Top bar", modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }

    /** 死分支的前提：滚动渐显距离恒为 0.dp（否则那段 alpha 就不是恒 1f 了）。 */
    @Test
    fun scrollFadeDistanceIsStillZero() {
        assertEquals(0.dp, TopBarBlurConfig.ScrollFadeDistance)
    }

    /** 删除死分支后，顶栏渐进模糊的渲染与改动前逐像素一致。 */
    @Test
    fun removingTheDeadAlphaBranchRendersIdentically() {
        composeRule.setContent {
            DevicesToolTheme {
                Row(Modifier.fillMaxSize()) {
                    Half(
                        legacy = true,
                        modifier = Modifier
                            .width(200.dp)
                            .fillMaxHeight()
                            .testTag(TAG_LEGACY),
                    )
                    Half(
                        legacy = false,
                        modifier = Modifier
                            .width(200.dp)
                            .fillMaxHeight()
                            .testTag(TAG_CURRENT),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        val bitmap: Bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "28-blur-ext-legacy-vs-current.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)

        // 两块矩形由语义树给出（不猜像素坐标）：左 = 改动前，右 = 当前。
        val legacy = composeRule.onNodeWithTag(TAG_LEGACY).fetchSemanticsNode().boundsInRoot
        val current = composeRule.onNodeWithTag(TAG_CURRENT).fetchSemanticsNode().boundsInRoot
        assertEquals("两半的宽度必须一致", legacy.width, current.width)
        assertEquals("两半的高度必须一致", legacy.height, current.height)
        val w = legacy.width.toInt()
        val h = legacy.height.toInt()
        var different = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val a = bitmap.getPixel(legacy.left.toInt() + x, legacy.top.toInt() + y)
                val b = bitmap.getPixel(current.left.toInt() + x, current.top.toInt() + y)
                if (a != b) different++
            }
        }
        assertEquals("删除死分支后顶栏模糊渲染应当逐像素不变（左=改动前，右=当前）", 0, different)
    }

    private companion object {
        const val TAG_LEGACY = "blur-ext-legacy"
        const val TAG_CURRENT = "blur-ext-current"
    }
}
