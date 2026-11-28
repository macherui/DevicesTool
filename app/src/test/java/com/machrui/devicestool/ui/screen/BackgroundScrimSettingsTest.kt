package com.machrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.R
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 设置页里的「背景遮挡强度」：
 *
 *  - 只在**有自定义背景**时出现（FoldUnder 折叠在背景图片行下面）；
 *  - 尾随百分比跟当前值走；
 *  - 强度 < 25% 时背景行摘要多一行可读性警告，但**不阻止**设置（滑杆照样在）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class BackgroundScrimSettingsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val warning: String get() = context.getString(R.string.settings_background_scrim_warning)

    private fun setScreen(uri: String?, scrim: Float) {
        val store = SettingsStore(context).apply { completeOobe() }
        store.update { it.copy(customBackgroundUri = uri, backgroundScrim = scrim) }
        composeRule.setContent {
            DevicesToolTheme(settings = store.settings) {
                SettingsScreen(
                    settings = store.settings,
                    onChange = { transform -> store.update(transform) },
                    onOpenAbout = {},
                    onOpenLog = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
    }

    private fun exists(text: String): Boolean =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private val testUri = "file:///data/user/0/com.machrui.devicestool/cache/bg.png"

    @Test
    fun scrimRowIsHiddenWithoutACustomBackground() {
        setScreen(uri = null, scrim = 0.45f)
        assertTrue("背景图片行本身要在", exists("Background image"))
        assertFalse("没有自定义背景时不该出现遮挡强度设置", exists("Background dimming"))
    }

    @Test
    fun scrimRowShowsTheCurrentStrength() {
        setScreen(uri = testUri, scrim = 0.45f)
        assertTrue("有自定义背景时必须出现遮挡强度行", exists("Background dimming"))
        assertTrue("尾随百分比应与当前强度一致", exists("45%"))
        assertFalse("45% 不该提示过透", exists(warning))
    }

    @Test
    fun tooTransparentBackgroundShowsAReadabilityWarning() {
        setScreen(uri = testUri, scrim = 0.15f)
        assertTrue(exists("15%"))
        assertTrue("遮挡强度 < 25% 时必须提示可读性", exists(warning))
    }

    /** 阈值边界：25% 正好在线上不提示，24% 提示（都只是提示，滑杆一直可用）。 */
    @Test
    fun noWarningExactlyAtTheThreshold() {
        setScreen(uri = testUri, scrim = 0.25f)
        assertTrue("25% 正好在阈值上，不该提示", !exists(warning))
        assertTrue("滑杆本身仍然可用（只是提示，不阻止设置）", exists("Background dimming"))
    }

    @Test
    fun warningJustBelowTheThreshold() {
        setScreen(uri = testUri, scrim = 0.24f)
        assertTrue("24% 低于阈值，应该提示", exists(warning))
    }

    /** 把设置页滚到「背景图片 / 背景遮挡强度」那一段再截图。 */
    private fun captureBackgroundSection(name: String) {
        repeat(3) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst()
                    .performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File("build/screenshots/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    /** 截图：默认 45% 下的「背景遮挡强度」行（标题 + 百分比 + 官方滑杆）。 */
    @Test
    fun scrimRowScreenshot() {
        setScreen(uri = testUri, scrim = 0.45f)
        captureBackgroundSection("57-settings-scrim-row")
    }

    /** 截图：15% 时背景行摘要下面的可读性警告小字。 */
    @Test
    fun scrimWarningScreenshot() {
        setScreen(uri = testUri, scrim = 0.15f)
        captureBackgroundSection("58-settings-scrim-warning")
    }
}
