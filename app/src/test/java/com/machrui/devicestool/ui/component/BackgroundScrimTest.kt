package com.machrui.devicestool.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 「遮挡强度」这一层 scrim 的两件事：
 *
 *  1. [backgroundScrimColor] 是纯函数：亮色取 surface、暗色取 background，alpha = 用户选的强度；
 *  2. [AppBackground] 在强度为 0 时**根本不组合**那层 scrim（图片原样透出），
 *     强度 > 0 时才画（用 [BACKGROUND_SCRIM_TEST_TAG] 语义 tag 断言）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class BackgroundScrimTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val surface = Color(0xFFFFFFFF)
    private val background = Color(0xFF000000)

    /** 亮色主题压 surface、暗色主题压 background —— 与需求里的公式逐字对应。 */
    @Test
    fun scrimColorFollowsTheThemeAndTheStrength() {
        assertEquals(
            surface.copy(alpha = 0.45f),
            backgroundScrimColor(light = true, surface = surface, background = background, scrimAlpha = 0.45f),
        )
        assertEquals(
            background.copy(alpha = 0.45f),
            backgroundScrimColor(light = false, surface = surface, background = background, scrimAlpha = 0.45f),
        )
        // 0 = 全透明（调用方据此跳过这一层）
        assertEquals(
            0f,
            backgroundScrimColor(light = true, surface = surface, background = background, scrimAlpha = 0f).alpha,
            0f,
        )
        // 越界输入夹到 0..1
        assertEquals(
            0f,
            backgroundScrimColor(light = true, surface = surface, background = background, scrimAlpha = -2f).alpha,
            0f,
        )
        assertEquals(
            1f,
            backgroundScrimColor(light = true, surface = surface, background = background, scrimAlpha = 2f).alpha,
            0f,
        )
    }

    /** 生成一张三色竖条 PNG（够花，压在 scrim 下面也一眼能认出来）。 */
    private fun testImage(): File {
        val width = 240
        val height = 480
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (x in 0 until width) {
            val color = when {
                x < width / 3 -> AndroidColor.MAGENTA
                x < width * 2 / 3 -> AndroidColor.CYAN
                else -> AndroidColor.YELLOW
            }
            for (y in 0 until height) bitmap.setPixel(x, y, color)
        }
        val file = File(context.cacheDir, "app-background-scrim-test.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun setBackground(scrim: Float) {
        val uri = Uri.fromFile(testImage()).toString()
        composeRule.setContent {
            DevicesToolTheme {
                AppBackground(enabled = true, uri = uri, scrimAlpha = scrim) {}
            }
        }
        // 解码在 IO 线程上跑：等图真的进到语义树里
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag(BACKGROUND_IMAGE_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun zeroScrimDrawsNoScrimLayer() {
        setBackground(0f)
        assertTrue(
            "遮挡强度 0 = 图片原样：scrim 那一层不该被组合出来",
            composeRule.onAllNodesWithTag(BACKGROUND_SCRIM_TEST_TAG).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun positiveScrimDrawsTheLayer() {
        setBackground(0.45f)
        assertTrue(
            "有遮挡强度时必须画出 scrim 那一层",
            composeRule.onAllNodesWithTag(BACKGROUND_SCRIM_TEST_TAG).fetchSemanticsNodes().isNotEmpty(),
        )
        // 图片本身也还在（scrim 是压在上面的一层，不是替换）
        assertTrue(
            composeRule.onAllNodesWithTag(BACKGROUND_IMAGE_TEST_TAG).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    /** 没有自定义背景（enabled = false）时两层都不画：与改动前一致的纯色底。 */
    @Test
    fun disabledBackgroundDrawsNeitherImageNorScrim() {
        composeRule.setContent {
            DevicesToolTheme {
                AppBackground(enabled = false, uri = null, scrimAlpha = 0.45f) {}
            }
        }
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag(BACKGROUND_IMAGE_TEST_TAG).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag(BACKGROUND_SCRIM_TEST_TAG).fetchSemanticsNodes().isEmpty(),
        )
    }
}
