package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.adbwireless.WIRELESS_ADB_BLOCK_TAG
import com.machrui.devicestool.adbwireless.WirelessAdbError
import com.machrui.devicestool.adbwireless.WirelessAdbState
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ShizukuStatus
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
 * 无线调试区块的截图与门禁行为（v2.8 未发布）。
 *
 * 三张图：未配对 / 已连接 / 失败。产物：
 * `app/build/screenshots/98..100-temproot-wireless-*.png`。
 *
 * 用的是 [TempRootPage]（纯展示）：不碰 binder、不连 adbd、不执行任何东西，也不需要真机。
 * 断言部分钉住两件最关键的事：
 *  - 没连接时「开始」必须禁用（不能靠"反正点了会失败"糊过去）；
 *  - **已连接（id 已验证 uid=2000）时「开始」可用**，且通道那一行显示无线调试。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class WirelessAdbScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中内置 profile（OnePlus PYB110 / 6.18.21）：链路本身可运行，门禁只剩通道这一项。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private val shellId = "uid=2000(shell) gid=2000(shell) groups=2000(shell) context=u:r:shell:s0"

    private fun setPage(state: WirelessAdbState) {
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    TempRootPage(
                        facts = supportedFacts,
                        match = TempRootProfiles.match(supportedFacts),
                        state = TempRootState.Idle,
                        logLines = emptyList(),
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        shizukuStatus = ShizukuStatus.NotInstalled,
                        rootAvailable = false,
                        wirelessState = state,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun captureBlock(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val node = composeRule.onNodeWithTag(WIRELESS_ADB_BLOCK_TAG)
        node.performScrollTo()
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    // ———— 行为 ————

    /** 没配对、也没连：区块在，但「开始」禁用（没有 shell 身份，跑必失败）。 */
    @Test
    fun notPairedKeepsStartDisabled() {
        setPage(WirelessAdbState.NotPaired)
        composeRule.onNodeWithText("Wireless debugging (no Shizuku needed)", substring = true).assertExists()
        composeRule.onNodeWithText("Not paired").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    /** 已连接（uid=2000 已验证）：通道行显示无线调试，「开始」可用。 */
    @Test
    fun connectedEnablesStart() {
        setPage(WirelessAdbState.Connected(37123, shellId))
        composeRule.onNodeWithText("Connected").assertExists()
        // 身份会在两处出现（「执行身份」一行的值与等宽的"证明"行），所以用 onAllNodes
        composeRule.onAllNodesWithText(shellId).assertCountEquals(2)
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsEnabled()
    }

    /** 失败态：给出具体原因，且仍然禁用「开始」。 */
    @Test
    fun failedStateShowsReasonAndKeepsStartDisabled() {
        setPage(WirelessAdbState.Failed(WirelessAdbError.PairingCodeRejected, "PeerInfo decrypt failed"))
        composeRule.onNodeWithText("Failed").assertExists()
        composeRule.onNodeWithText("The pairing code was rejected", substring = true).assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    // ———— 截图 ————

    @Test
    fun notPairedScreenshot() {
        setPage(WirelessAdbState.NotPaired)
        captureBlock("98-temproot-wireless-not-paired")
    }

    @Test
    fun connectedScreenshot() {
        setPage(WirelessAdbState.Connected(37123, shellId))
        captureBlock("99-temproot-wireless-connected")
    }

    @Test
    fun failedScreenshot() {
        setPage(WirelessAdbState.Failed(WirelessAdbError.PairingCodeRejected, "PeerInfo decrypt failed"))
        captureBlock("100-temproot-wireless-failed")
    }
}
