package com.machrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.logging.LogLevel
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 日志页截图（Robolectric 在 JVM 上真实渲染并导出 PNG）。
 *
 * 直接渲染 [LogScreen]（而不是整棵 MainScreen）：级别、日志内容都由用例喂进去，
 * 一次就能拍到「顶部级别行 + 等宽日志列表（Error 红 / Warn 橙）+ 底部固定两个按钮」的完整排布。
 * 产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class LogScreenScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
    }

    @Test
    fun logScreenWithEntries() {
        // 先建 store 再写日志：SettingsStore 构造时会把级别同步给 AppLog（默认 2 = Info）
        val store = SettingsStore(context)
        store.update { it.copy(logLevel = LogLevel.Debug.id) }
        AppLog.clear()
        AppLog.info("romquery", "查询开始 codeName=fuxi region=CN android=15 login=true")
        AppLog.debug("romquery", "请求 https://update.miui.com/updates/miotaV3.php s=2 keySet=登录态(serviceToken)")
        AppLog.info("romquery", "HTTP 200 响应长度=48 contentType=application/json")
        AppLog.info("romquery", "解码策略=明文 JSON 明文长度=48")
        AppLog.warn("flash", "Bootloader 探测 flash.locked=0 verifiedbootstate=orange lockstate=? → Unlocked")
        AppLog.error("romquery", "响应解码失败（已尝试：AES/CBC/PKCS5 → 明文 JSON → Base64 → 明文 JSON）")

        composeRule.setContent {
            CompositionLocalProvider(LocalSettingsStore provides store) {
                DevicesToolTheme(settings = store.settings) {
                    LogScreen(
                        level = LogLevel.fromId(store.settings.logLevel),
                        onLevelChange = {},
                        onBack = {},
                    )
                }
            }
        }

        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "32-log-screen.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }
}
