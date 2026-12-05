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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ShizukuStatus
import com.machrui.devicestool.temproot.TempRootMode
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.payload.PayloadFixtures
import com.machrui.devicestool.temproot.payload.PayloadIndex
import com.machrui.devicestool.temproot.payload.PayloadLibrary
import com.machrui.devicestool.temproot.payload.PayloadMatcher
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
 * **提权工作台**的截图与模式门禁（v2.9）。
 *
 * 六张图：
 *  - 104 / 105 / 106 / 107：四个模式各一张（页面只显示当前模式的控件）；
 *  - 108：载荷库**匹配成功**；
 *  - 109：载荷库**不匹配**（给出机型 / 内核 / ABI 的具体原因）。
 *
 * 用 [TempRootPage]（纯展示）：不碰 binder、不执行任何东西、不需要真机。
 * 产物：`app/build/screenshots/104..109-temproot-workbench-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TempRootWorkbenchScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中 pyb110 profile（PYB110），同时是载荷库里 google/pixel7 的那条。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.6.57-android16-6-gdf8d34cadbf7-abogki584560711-4k",
        buildId = "BP2A.250705.008",
        productDevice = "pixel7",
        boardPlatform = "tensor",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    /** 载荷库：一份 google/pixel7（any）+ 一份 vivo/neon10pp（6657）。 */
    private val payloadIndex: PayloadIndex = PayloadLibrary.index(
        listOf(
            PayloadFixtures.dir(
                label = "导入包 · yuehong-arm64",
                kind = com.machrui.devicestool.temproot.payload.PayloadSourceKind.ImportedPack,
                files = listOf(
                    PayloadFixtures.file("libksu_google_pixel7_any_b0d4.so"),
                    PayloadFixtures.file("libksu_vivo_neon10pp_6657_a.so", seed = 2),
                ),
            ),
        ),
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
        facts: DeviceFacts = supportedFacts,
        mode: TempRootMode,
        rootAvailable: Boolean = false,
        shizuku: ShizukuStatus = ShizukuStatus.NotInstalled,
    ) {
        val payloadMatch = PayloadMatcher.match(payloadIndex, facts)
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    TempRootPage(
                        facts = facts,
                        match = TempRootProfiles.match(facts),
                        state = TempRootState.Idle,
                        logLines = listOf(
                            "[app] 工作台：模式=" + mode.logTag,
                            "[app] 前置条件检查完成（内核 / 系统 / ABI / 页大小 / 依赖）",
                        ),
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        shizukuStatus = shizuku,
                        rootAvailable = rootAvailable,
                        mode = mode,
                        sdkInt = 35,
                        payloadIndex = payloadIndex,
                        payloadMatch = payloadMatch,
                        selectedPayload = payloadMatch.entryOrNull,
                        payloadPackIds = listOf("pack · yuehong-arm64"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun rootModeScreenshot() {
        setPage(mode = TempRootMode.Root, rootAvailable = true)
        composeRule.onNodeWithText("Root (uid 0), detected").assertExists()
        capture("104-temproot-workbench-root")
    }

    @Test
    fun wirelessModeScreenshot() {
        setPage(mode = TempRootMode.Wireless)
        composeRule.onNodeWithTag(com.machrui.devicestool.adbwireless.WIRELESS_ADB_BLOCK_TAG)
            .performScrollTo()
        capture("105-temproot-workbench-wireless")
    }

    @Test
    fun shizukuModeScreenshot() {
        setPage(mode = TempRootMode.Shizuku, shizuku = ShizukuStatus.Authorized)
        composeRule.onNodeWithText("Authorized").assertExists()
        capture("106-temproot-workbench-shizuku")
    }

    @Test
    fun payloadModeScreenshot() {
        setPage(mode = TempRootMode.ExternalPayload, rootAvailable = true)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        // 「Matched」会出现两次（匹配结论行 + 载荷条目上的角标），断言用集合
        composeRule.onAllNodesWithText("Matched").onFirst().assertExists()
        composeRule.onNodeWithText("Run payload (needs confirmation)").assertIsEnabled()
        capture("107-temproot-workbench-payload")
    }

    /** 载荷库：匹配成功（设备就是载荷登记的机型）。 */
    @Test
    fun payloadMatchedScreenshot() {
        setPage(mode = TempRootMode.ExternalPayload, rootAvailable = true)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onAllNodesWithText("Matched").onFirst().assertExists()
        composeRule.onAllNodesWithText("google · pixel7", substring = true).onFirst().assertExists()
        capture("108-temproot-workbench-payload-matched")
    }

    /** 载荷库：机型对不上（页面必须给出「机型 / 期望 / 实际」而不是一句「不支持」）。 */
    @Test
    fun payloadDeviceMismatchScreenshot() {
        val otherDevice = supportedFacts.copy(productDevice = "marble")
        setPage(facts = otherDevice, mode = TempRootMode.ExternalPayload, rootAvailable = true)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onNodeWithText("No match").assertExists()
        composeRule.onNodeWithText("The device code matches no payload").assertExists()
        // 没有匹配就没有可执行的载荷
        composeRule.onNodeWithText("Run payload (needs confirmation)").assertIsNotEnabled()
        capture("109-temproot-workbench-payload-mismatch")
    }

    /** 内核对不上：机型命中、内核提示不命中（pixel7 只登记了 any，所以这里换成只登记 6657 的库）。 */
    @Test
    fun payloadKernelMismatchScreenshot() {
        val onlyExact = PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    files = listOf(PayloadFixtures.file("libksu_google_pixel7_6657_a.so")),
                ),
            ),
        )
        val facts = supportedFacts.copy(kernelRelease = "6.7.1-android16-1-gabc")
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    TempRootPage(
                        facts = facts,
                        match = TempRootProfiles.match(facts),
                        state = TempRootState.Idle,
                        logLines = emptyList(),
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        rootAvailable = true,
                        mode = TempRootMode.ExternalPayload,
                        sdkInt = 35,
                        payloadIndex = onlyExact,
                        payloadMatch = PayloadMatcher.match(onlyExact, facts),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onNodeWithText("The kernel build is outside every payload hint").assertExists()
        capture("110-temproot-workbench-payload-kernel-mismatch")
    }
}
