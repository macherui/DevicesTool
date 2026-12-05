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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.adbwireless.PairingPromptState
import com.machrui.devicestool.adbwireless.WIRELESS_ADB_BLOCK_TAG
import com.machrui.devicestool.adbwireless.WirelessAdbError
import com.machrui.devicestool.adbwireless.WirelessAdbState
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ShizukuStatus
import com.machrui.devicestool.temproot.TempRootPackManifest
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
 * 无线调试区块的截图与门禁行为（v2.8）。
 *
 * 四张图：未配对 / 已连接 / 失败 / **通知式配对弹框**。产物：
 * `app/build/screenshots/98..101-temproot-wireless-*.png`。
 *
 * 用的是 [TempRootPage]（纯展示）：不碰 binder、不连 adbd、不执行任何东西，也不需要真机。
 * 断言部分钉住三件事：
 *  - 没连接时「开始」必须禁用（不能靠"反正点了会失败"糊过去）；
 *  - **已连接（id 已验证 uid=2000）时「开始」可用**，且通道那一行显示无线调试；
 *  - **自动发现（mDNS）已删除**，配对码只在通知 + 弹框里输（页面里没有输入框）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class WirelessAdbScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中 pyb110 profile（OnePlus PYB110 / 6.18.21）：链路本身可运行，门禁只剩通道这一项。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    /** v2.13 起 pyb110 也是导入包：给一个已导入的包，门禁才只剩「通道」这一项。 */
    private val pyb110Pack = TempRootPackManifest(
        family = "pyb110",
        label = "RealCred · OnePlus PYB110",
        sizeBytes = 2_302_484L,
        archiveBytes = 1_100_000L,
        importedAt = 1_764_200_000_000L,
        sha256 = "b".repeat(64),
        devices = listOf("PYB110"),
        kernelSuffix = "-ab16353812-4k",
        pageSize = 4096,
        abi = "arm64",
        entry = "shell",
        hasModule = false,
        hasKsud = false,
    )

    private val shellId = "uid=2000(shell) gid=2000(shell) groups=2000(shell) context=u:r:shell:s0"

    private fun setPage(
        state: WirelessAdbState,
        prompt: PairingPromptState = PairingPromptState.Idle,
        codeDialogVisible: Boolean = false,
        notificationsEnabled: Boolean = true,
    ) {
        composeRule.setContent {
            DevicesToolTheme {
                // 官方弹窗要 Scaffold 的 popupHost 才画得出来（与 MainScreen 的层级一致）
                Scaffold {
                    TempRootPage(
                        facts = supportedFacts,
                        match = TempRootProfiles.match(supportedFacts),
                        packs = listOf(pyb110Pack),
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
                        pairingPrompt = prompt,
                        codeDialogVisible = codeDialogVisible,
                        notificationsEnabled = notificationsEnabled,
                        // v2.9：工作台按模式渲染；本组用例全部固定在「无线调试」模式，
                        // 并且给一个真实的 API 级别（否则模式会被判为「系统太老」而禁用）
                        mode = com.machrui.devicestool.temproot.TempRootMode.Wireless,
                        sdkInt = 35,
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

    /** 弹框是页面之上的浮层：截整屏（root），不是区块节点。 */
    private fun captureScreen(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 不推进时钟直接拍（配合 mainClock.autoAdvance = false 拍中间帧）。 */
    private fun captureScreenNow(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  mid " + bitmap.width + "x" + bitmap.height)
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

    /** v2.8：mDNS「自动发现」两个按钮必须彻底消失（改成一通知式配对）。 */
    @Test
    fun autoDetectButtonsAreGone() {
        setPage(WirelessAdbState.NotPaired)
        composeRule.onNodeWithText("Auto-detect").assertDoesNotExist()
        composeRule.onNodeWithText("Searching…").assertDoesNotExist()
        // 手填端口仍然保留（配对 / 连接两个输入框）
        composeRule.onNodeWithText("Pairing IP:port").assertExists()
        composeRule.onNodeWithText("Connect IP:port").assertExists()
    }

    /**
     * 通知式配对：等码时页面里**没有**配对码输入框，只有一个「输入配对码」入口。
     *
     * 这是「配对码输入搬进通知 + 弹框」这条需求的可执行断言 —— 页面里再冒出一个
     * 常驻的 6 位码输入框就会失败。
     */
    @Test
    fun awaitingCodeShowsNotificationHintInsteadOfInlineCodeField() {
        setPage(WirelessAdbState.NotPaired, prompt = PairingPromptState.AwaitingCode(37123))
        composeRule.onNodeWithText("Pairing notification sent", substring = true).assertExists()
        composeRule.onNodeWithText("Enter pairing code").assertExists()
        composeRule.onNodeWithText("6-digit pairing code").assertDoesNotExist()
    }

    /** 通知被关掉时给出替代入口的说明（不静默失败）。 */
    @Test
    fun notificationsDisabledShowsFallbackHint() {
        setPage(
            WirelessAdbState.NotPaired,
            prompt = PairingPromptState.AwaitingCode(37123),
            notificationsEnabled = false,
        )
        composeRule.onNodeWithText("Notifications are off for this app", substring = true).assertExists()
        composeRule.onNodeWithText("Enter pairing code").assertExists()
    }

    /** 弹框打开时：标题、端口、确认 / 取消都在。 */
    @Test
    fun codeDialogShowsPortAndActions() {
        setPage(
            WirelessAdbState.NotPaired,
            prompt = PairingPromptState.AwaitingCode(37123),
            codeDialogVisible = true,
        )
        composeRule.onNodeWithText("Enter the 6-digit pairing code").assertExists()
        composeRule.onNodeWithText("pairing port 37123", substring = true).assertExists()
        composeRule.onNodeWithText("Cancel").assertExists()
        composeRule.onNodeWithText("6-digit pairing code").assertExists()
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

    /** 通知式配对的弹框（需求里那张「通知点回来填配对码」的图）。 */
    @Test
    fun codeDialogScreenshot() {
        setPage(
            WirelessAdbState.NotPaired,
            prompt = PairingPromptState.AwaitingCode(37123),
            codeDialogVisible = true,
        )
        captureScreen("101-temproot-wireless-code-dialog")
    }

    /** 第 7 条：配对码弹框改成官方底部弹层后的展开 / 收起帧（收起走「取消」）。 */
    @Test
    fun codeSheetExpandAndCollapse() {
        composeRule.mainClock.autoAdvance = false
        setPage(
            WirelessAdbState.NotPaired,
            prompt = PairingPromptState.AwaitingCode(37123),
            codeDialogVisible = true,
        )
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureScreenNow("131-temproot-wireless-sheet-expand-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureScreenNow("132-temproot-wireless-sheet-expanded")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(100)
        captureScreenNow("133-temproot-wireless-sheet-collapse-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureScreenNow("134-temproot-wireless-sheet-collapsed")
        composeRule.mainClock.autoAdvance = true
    }
}
