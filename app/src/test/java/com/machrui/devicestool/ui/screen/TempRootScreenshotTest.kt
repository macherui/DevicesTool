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
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.R
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.TempRootChainSource
import com.machrui.devicestool.temproot.TempRootPackManifest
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
 * 「临时 Root」页截图 + 门禁行为（不支持时按钮必须禁用）。
 *
 * 用 [TempRootPage]（纯展示）而不是 [TempRootScreen]：截图不需要真机、
 * 也不会真的去导出 / 执行任何二进制。
 *
 * 产物：`app/build/screenshots/86..92-temproot-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TempRootScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中 pyb110 profile（OnePlus PYB110 / 6.18.21）：支持（v2.13 起需要导入链路包）。 */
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
                        // v2.13 起 pyb110 也要导入链路包：给一个已导入的包，门禁才只剩「通道」这一项
                        packs = listOf(pyb110Pack),
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        // 执行通道：截图固定成「Shizuku 已授权」，否则门禁会禁用「开始」
                        shizukuStatus = ShizukuStatus.Authorized,
                        // v2.9：工作台按模式渲染，截图固定用 Shizuku 模式（链路包那一套）
                        mode = com.machrui.devicestool.temproot.TempRootMode.Shizuku,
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

    // ---------------------------------------------------------------- 多机型族 + 链路包导入

    /** prague（REDMI K90 Max）：外部链路包族。 */
    private val pragueFacts = DeviceFacts(
        kernelRelease = "6.12.69-android16-6-g586bfab1b9c5-abogki536749445-4k",
        buildId = "BP2A.250705.008",
        productDevice = "prague",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private fun manifest(
        family: String,
        label: String,
        sizeBytes: Long,
        importedAt: Long,
        kernelSuffix: String,
        hasKsud: Boolean = true,
    ) = TempRootPackManifest(
        family = family,
        label = label,
        sizeBytes = sizeBytes,
        archiveBytes = sizeBytes,
        importedAt = importedAt,
        sha256 = "a".repeat(64),
        devices = listOf("prague", "yili"),
        kernelSuffix = kernelSuffix,
        pageSize = 4096,
        abi = "arm64",
        entry = "shell",
        ksudVariant = "kernelsu",
        hasModule = true,
        hasKsud = hasKsud,
        sourceName = family + ".dtpack",
    )

    private val praguePack = manifest(
        family = "prague",
        label = "JANUS-KSU · KernelSU",
        sizeBytes = 2_580_000L,
        importedAt = 1_764_300_000_000L,
        kernelSuffix = "-abogki536749445-4k",
    )

    private val xringPack = manifest(
        family = "xring",
        label = "XRING-KSU · SukiSU",
        sizeBytes = 2_540_000L,
        importedAt = 1_764_400_000_000L,
        kernelSuffix = "-abogki553682993-4k",
        hasKsud = false,
    )

    /** v2.13 起 pyb110 也是导入包：给一个已导入的包，门禁才只剩「通道」这一项。 */
    private val pyb110Pack = manifest(
        family = "pyb110",
        label = "RealCred · OnePlus PYB110",
        sizeBytes = 2_302_484L,
        importedAt = 1_764_200_000_000L,
        kernelSuffix = "-ab16353812-4k",
        hasKsud = false,
    )

    private fun setPackPage(
        facts: DeviceFacts,
        packs: List<TempRootPackManifest>,
        selected: TempRootChainSource? = null,
        packNotice: String? = null,
        state: TempRootState = TempRootState.Idle,
        logLines: List<String> = emptyList(),
    ) {
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold {
                    TempRootPage(
                        facts = facts,
                        match = TempRootProfiles.match(facts),
                        state = state,
                        logLines = logLines,
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        packs = packs,
                        selected = selected,
                        packNotice = packNotice,
                        shizukuStatus = ShizukuStatus.Authorized,
                        mode = com.machrui.devicestool.temproot.TempRootMode.Shizuku,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 90：PYB110 命中但没导入链路包（v2.13 起不再内置），按钮禁用并提示需导入。 */
    @Test
    fun needsImportedPackScreenshot() {
        setPackPage(
            facts = supportedFacts,
            packs = emptyList(),
            selected = null,
            logLines = listOf(
                "[app] ==== 检查设备兼容性 ====",
                "[app] profile 复核通过：pyb110-61821（OnePlus PYB110 · Android 17 · 6.18.21）",
                "[app] 链路包未导入：pyb110 需要先导入 .dtpack",
            ),
        )
        // 视口只有 891dp 高：先滚到「链路包」卡，让它与下面的「操作」卡一起进画面
        composeRule.onNodeWithText("Import chain pack (.dtpack)…").performScrollTo()
        composeRule.onNodeWithText("No packs imported yet.").assertExists()
        composeRule.onNodeWithText("This family runs from an imported chain pack — import one first.")
            .assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
        capture("90-temproot-needs-imported-pack")
    }

    /** 91：已导入两个包（prague 在使用、xring 备用；当前设备是 prague）。 */
    @Test
    fun importedPacksScreenshot() {
        setPackPage(
            facts = pragueFacts,
            packs = listOf(praguePack, xringPack),
            selected = TempRootChainSource.Imported(praguePack),
            logLines = listOf(
                "[app] ==== 导入链路包 ====",
                "[app] 已导入 prague（JANUS-KSU · KernelSU） · exploit sha256=aaaaaaaaaaaa",
                "[app] 已导入 xring（XRING-KSU · SukiSU） · exploit sha256=aaaaaaaaaaaa",
            ),
        )
        // 滚到第二个包，两张已导入包卡片就都在画面里了
        composeRule.onNodeWithText("xring · XRING-KSU · SukiSU").performScrollTo()
        composeRule.onNodeWithText("In use").assertExists()
        composeRule.onNodeWithText("prague · JANUS-KSU · KernelSU").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsEnabled()
        capture("91-temproot-imported-packs")
    }

    /** 92：导入失败的原因（页面把 issue 与细节原样显示）。 */
    @Test
    fun importRejectedScreenshot() {
        val notice = composeRule.activity.getString(R.string.temproot_issue_exploit) +
            "（ExploitNotElf） · exploit"
        setPackPage(
            facts = pragueFacts,
            packs = emptyList(),
            packNotice = notice,
            state = TempRootState.Failed(
                reason = com.machrui.devicestool.temproot.TempRootFailureReason.PackMissing,
                detail = "prague",
            ),
            logLines = listOf(
                "[app] ==== 导入链路包 ====",
                "[app] 导入失败：" + notice,
            ),
        )
        composeRule.onNodeWithText("Pack rejected", substring = true).performScrollTo()
        composeRule.onNodeWithText("Pack rejected", substring = true).assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
        capture("92-temproot-import-rejected")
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
