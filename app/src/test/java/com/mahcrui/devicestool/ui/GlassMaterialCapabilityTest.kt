package com.mahcrui.devicestool.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.core.snap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.mahcrui.devicestool.ui.component.LocalGlassBackdrop
import com.mahcrui.devicestool.ui.component.LocalHasCustomBackground
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import com.mahcrui.devicestool.ui.util.isGlassMaterialRenderable
import com.mahcrui.devicestool.ui.util.isSoftwareRasterEnvironment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

/**
 * 「玻璃材质在这台设备 / 这个渲染后端上画得出来吗」——**能力判定**的回归测试。
 *
 * 这一条钉住的是一个已知限制（也是 AppCard 在截图环境里必须退化的原因）：
 * Robolectric 用软件光栅渲染，AGSL 走 SkSL 的 SkVM 后端，**不支持数组构造**；
 * miuix 玻璃材质的模糊 shader 正是 `const float2 kVogel[25] = float2[25](...)` 写的，
 * 绘制期会抛：
 *
 * ```
 * IllegalArgumentException: error: 194: construction of array type 'float2[25]' is not supported
 * ```
 *
 * 真机（HWUI / GPU 后端）没有这个问题。所以：
 *  - [isGlassMaterialRenderable] 在软件光栅下必须是 false（AppCard 据此退回不透明兜底，不崩）；
 *  - 记录层本身**照常建立**（[LocalGlassBackdrop] 非空），底栏玻璃仍然真实渲染 —— 见
 *    GlassOverBackgroundScreenshotTest。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class GlassMaterialCapabilityTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 截图环境 = 软件光栅：判据必须成立，否则 AppCard 会去采样、然后在绘制期崩。 */
    @Test
    fun softwareRasterIsDetected() {
        assertTrue("Robolectric 应该被识别为软件光栅环境", isSoftwareRasterEnvironment)
        assertFalse("软件光栅下玻璃材质不可渲染", isGlassMaterialRenderable())
    }

    /**
     * 记录层与「能不能画」是两件事：
     *  - API<33 / 画不了 shader 时记录层为 null（[AppBackground] 不挂 layerBackdrop）；
     *  - 这里给的是一个真实 LayerBackdrop，所以记录层必须原样下发，不被能力判定顺手吃掉。
     */
    @Test
    fun recordLayerIsProvidedEvenWhenTheMaterialCannotBeRendered() {
        var seen: Any? = null
        var seenBackground: Boolean? = null
        composeRule.setContent {
            DevicesToolTheme {
                val backdrop = rememberLayerBackdrop()
                // AppBackgroundHost 才是「记录层 → LocalGlassBackdrop」的那一处 provide
                AppBackgroundHost(
                    uri = "content://glass-probe/missing.png",
                    scrimAlpha = 0.45f,
                    backdrop = backdrop,
                ) {
                    Probe { glass, hasBg ->
                        seen = glass
                        seenBackground = hasBg
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue("记录层应该原样下发（玻璃是否可画由消费端自己判断）", seen != null)
        assertTrue(seenBackground == true)
    }

    /** 没有记录层时 [LocalGlassBackdrop] 必须是 null（卡片据此走不透明兜底，与改动前逐像素一致）。 */
    @Test
    fun noRecordLayerMeansNullBackdrop() {
        var seen: Any? = "sentinel"
        composeRule.setContent {
            DevicesToolTheme {
                CompositionLocalProvider(LocalGlassBackdrop provides null) {
                    Probe { glass, _ -> seen = glass }
                }
            }
        }
        composeRule.waitForIdle()
        assertNull(seen)
    }

    @Composable
    private fun Probe(onSeen: (Any?, Boolean) -> Unit) {
        onSeen(LocalGlassBackdrop.current, LocalHasCustomBackground.current)
        Box(Modifier.fillMaxSize())
    }
}
