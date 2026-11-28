package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.File

/**
 * 「临时 Root」页截图 + 门禁行为（不支持时按钮必须禁用）。
 *
 * 用 [TempRootPage]（纯展示）而不是 [TempRootScreen]：截图不需要真机、
 * 也不会真的去导出 / 执行任何二进制。
 *
 * 产物：`app/build/screenshots/86..89-temproot-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TempRootScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中内置 profile（OnePlus PYB110 / 6.18.21）：支持。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    /** 不在表里（Xiaomi 13 Pro nuwa 一类）：不支持。 */
    private val unsupportedFacts = DeviceFacts(
        kernelRelease = "5.15.78-android13-8-g3f1c2b9e4a12-ab12345678",
        buildId = "TKQ1.230118.001",
        productDevice = "nuwa",
        boardPlatform = "taro",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    private fun setPage(
        facts: DeviceFacts,
        state: TempRootState = TempRootState.Idle,
        confirmVisible: Boolean = false,
        logLines: List<String> = emptyList(),
        onStart: () -> Unit = {},
    ) {
        composeRule.setContent {
            DevicesToolTheme {
                // 官方弹窗要 Scaffold 的 popupHost 才画得出来（与 MainScreen 的层级一致）
                Scaffold {
                    TempRootPage(
                        facts = facts,
                        match = TempRootProfiles.match(facts),
                        state = state,
                        logLines = logLines,
                        confirmVisible = confirmVisible,
                        onStartClick = onStart,
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 不支持：显示具体原因，开始按钮禁用（用户点名要的门禁）。 */
    @Test
    fun unsupportedDeviceDisablesStart() {
        setPage(unsupportedFacts)
        composeRule.onNodeWithText("Not supported").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    /** 支持：按钮可用。 */
    @Test
    fun supportedDeviceEnablesStart() {
        setPage(supportedFacts)
        composeRule.onNodeWithText("Supported").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsEnabled()
    }

    @Test
    fun unsupportedScreenshot() {
        setPage(unsupportedFacts)
        capture("86-temproot-unsupported")
    }

    @Test
    fun supportedScreenshot() {
        setPage(
            facts = supportedFacts,
            logLines = listOf(
                "[app] ==== 检查设备兼容性 ====",
                "[app] profile 命中：pyb110-61821（OnePlus PYB110 · Android 17 · 6.18.21）",
            ),
        )
        capture("87-temproot-supported")
    }

    /** 二次确认弹窗（官方 AppDialog）：列出风险与后果。 */
    @Test
    fun confirmDialogScreenshot() {
        setPage(facts = supportedFacts, confirmVisible = true)
        composeRule.onNodeWithText("Run temporary elevation?").assertExists()
        capture("88-temproot-confirm")
    }

    /** 中文界面（风险卡是需求指定的中文文案）。 */
    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
    fun chineseRiskCardScreenshot() {
        setPage(facts = unsupportedFacts)
        // 顶栏是可折叠的（大标题 + 收起后的小标题），同一个字符串可能出现两个节点，
        // 所以断言「至少有一个」而不是「恰好一个」。
        composeRule.onAllNodes(androidx.compose.ui.test.hasText("临时 Root", substring = true))
            .onFirst().assertExists()
        composeRule.onAllNodesWithText("不支持").onFirst().assertExists()
        capture("89-temproot-zh-unsupported")
    }
}
