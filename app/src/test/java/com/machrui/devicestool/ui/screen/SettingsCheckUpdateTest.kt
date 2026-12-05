package com.machrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.R
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 设置页的「检查更新」入口：行存在、摘要显示当前版本号、点一下触发一次检查。
 *
 * 入口本身是官方 [top.yukonga.miuix.kmp.preference.ArrowPreference]，与「查看日志」同一套排版。
 * 产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsCheckUpdateTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    private val version = "2.17"

    private val title: String get() = context.getString(R.string.check_update)
    private val summary: String get() = context.getString(R.string.check_update_summary, version)

    private fun setScreen(onCheckUpdate: () -> Unit) {
        val store = SettingsStore(context).apply { completeOobe() }
        composeRule.setContent {
            DevicesToolTheme(settings = store.settings) {
                SettingsScreen(
                    settings = store.settings,
                    onChange = { transform -> store.update(transform) },
                    onOpenAbout = {},
                    onOpenLog = {},
                    appVersion = version,
                    onCheckUpdate = onCheckUpdate,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
    }

    private fun exists(text: String): Boolean =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** 整页是 LazyColumn 里的单个 item：节点都在语义树里，滚到底再点。 */
    private fun scrollToBottom() {
        repeat(6) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    @Test
    fun checkUpdateRowShowsTheCurrentVersionAndTriggersTheCheck() {
        var checked = 0
        setScreen { checked++ }
        assertTrue("设置页缺少「检查更新」行", exists(title))
        assertTrue("「检查更新」摘要没有显示当前版本号", exists(summary))
        scrollToBottom()
        composeRule.onNodeWithText(title).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("点「检查更新」应当触发一次检查", 1, checked)
    }

    @Test
    fun checkUpdateRowScreenshot() {
        setScreen {}
        scrollToBottom()
        capture("59-settings-check-update")
        assertTrue(outDir.isDirectory)
    }
}
