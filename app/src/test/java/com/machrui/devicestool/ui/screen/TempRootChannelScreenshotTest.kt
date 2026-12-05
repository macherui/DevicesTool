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
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ExecutionChannel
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
 * 「执行通道」卡的截图 + 门禁行为（v2.6 / Shizuku）。
 *
 * 三种状态各出一张图（未安装 / 未授权 / 已授权）：
 *  - 未安装 / 未授权：没有授权时「开始」必须禁用（除非勾选「仍然尝试应用内」）；
 *  - 已授权：通道=Shizuku，「开始」可用。
 *
 * 用 [TempRootPage]（纯展示）：不碰 binder、不执行任何东西，也不需要真机。
 * 产物：`app/build/screenshots/93..95-temproot-shizuku-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TempRootChannelScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中 pyb110 profile（OnePlus PYB110 / 6.18.21）：链路本身可运行（v2.13 起需导入链路包）。 */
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

    /** v2.8：内置 Shizuku 安装器已删除，这里不再有「已装版本 / 安装提示」这类参数。 */
    private fun setPage(
        status: ShizukuStatus,
        allowInApp: Boolean = false,
        rootAvailable: Boolean = false,
        // v2.9：工作台按模式渲染；通道相关的断言固定在 Shizuku 模式，
        // root 那两条固定到 Root 模式（见各用例）
        mode: com.machrui.devicestool.temproot.TempRootMode = com.machrui.devicestool.temproot.TempRootMode.Shizuku,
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
                        logLines = listOf(
                            "[app] 通道=" + ExecutionChannel.Shizuku.logTag,
                            "[app] 已发布 2 个文件（7 字节）→ /data/local/tmp/devicestool-temproot/pyb110-61821，入口 chmod 755",
                        ),
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        shizukuStatus = status,
                        allowInAppFallback = allowInApp,
                        rootAvailable = rootAvailable,
                        mode = mode,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 没装 Shizuku：明确说「未安装」，「开始」禁用。 */
    @Test
    fun notInstalledDisablesStart() {
        setPage(ShizukuStatus.NotInstalled)
        composeRule.onNodeWithText("Not installed").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    /** 装了没运行：提示用 ADB 启动，仍禁用。 */
    @Test
    fun notRunningDisablesStart() {
        setPage(ShizukuStatus.NotRunning)
        composeRule.onNodeWithText("Not running").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    /** 运行中但未授权：显示「未授权」，「开始」禁用。 */
    @Test
    fun deniedDisablesStart() {
        setPage(ShizukuStatus.PermissionDenied)
        composeRule.onNodeWithText("Not authorized").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    /** 已授权：通道=Shizuku，「开始」可用。 */
    @Test
    fun authorizedEnablesStart() {
        setPage(ShizukuStatus.Authorized)
        composeRule.onNodeWithText("Authorized").assertExists()
        composeRule.onNodeWithText("Shizuku (shell domain)").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsEnabled()
    }

    /**
     * 未授权 + 勾选「仍然尝试应用内」：通道那一行降级为「应用内（几乎必然失败）」，
     * 但 v2.9 起 Shizuku 模式在未授权时整体禁用，所以「开始」仍然禁用 —— 勾选只是
     * 让用户看清「这条通道也不会成功」，不再允许硬点。
     */
    @Test
    fun inAppFallbackShowsChannelButStaysDisabled() {
        setPage(ShizukuStatus.PermissionDenied, allowInApp = true)
        composeRule.onNodeWithText("In-app (almost certainly fails)").assertExists()
        // 原因会出现两次（模式可用性清单 + 操作区的禁用说明），断言用集合
        composeRule.onAllNodesWithText("Shizuku is not authorized for this app").onFirst().assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    // ———— v2.8：内置 Shizuku 安装器已彻底删除 ————

    /**
     * 安装器相关的文案 / 链接一个都不能再出现。
     *
     * 这条用例是「删除」这一步的护栏：只要有人把安装块（或它的 strings）加回来就会失败。
     * Shizuku 通道本身仍然保留 —— 检测已安装的 Shizuku 并走 binder，所以
     * 「Shizuku 状态 / 授权 Shizuku」这些行必须还在。
     */
    @Test
    fun bundledInstallerIsGone() {
        setPage(ShizukuStatus.NotInstalled)
        composeRule.onNodeWithText("Built-in installer").assertDoesNotExist()
        composeRule.onNodeWithText("Bundled Shizuku", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Install Shizuku").assertDoesNotExist()
        composeRule.onNodeWithText("Update Shizuku").assertDoesNotExist()
        composeRule.onNodeWithText("https://github.com/RikkaApps/Shizuku").assertDoesNotExist()
        // 通道本身没被删：状态行与「打开 Shizuku」都还在
        composeRule.onNodeWithText("Shizuku status").assertExists()
        composeRule.onNodeWithText("Open Shizuku").assertExists()
    }

    // ———— v2.7：root 通道（已 root 的设备不需要 Shizuku）————

    /** 已有 root：通道显示「Root（推荐）」，执行身份写明「已检测到」，没装 Shizuku 也能点开始。 */
    @Test
    fun rootChannelIsRecommendedWithoutShizuku() {
        setPage(
            ShizukuStatus.NotInstalled,
            rootAvailable = true,
            mode = com.machrui.devicestool.temproot.TempRootMode.Root,
        )
        composeRule.onNodeWithText("Root (recommended)").assertExists()
        composeRule.onNodeWithText("Root (uid 0), detected").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertExists().assertIsEnabled()
        // 已有 root 时通道降级为「可选」；但安装器已经不存在了（v2.8），只剩通道本身
        composeRule.onNodeWithText("Shizuku (optional when not rooted)").assertExists()
        composeRule.onNodeWithText("Install Shizuku").assertDoesNotExist()
    }

    /** 没有 root 时不能声称 Root 通道可用（仍然走 Shizuku 门禁）。 */
    @Test
    fun withoutRootTheChannelIsNotRoot() {
        setPage(
            ShizukuStatus.NotInstalled,
            rootAvailable = false,
            mode = com.machrui.devicestool.temproot.TempRootMode.Root,
        )
        composeRule.onNodeWithText("No root (su unavailable)").assertExists()
        composeRule.onNodeWithText("Root (recommended)").assertDoesNotExist()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsNotEnabled()
    }

    // ———— 截图 ————

    /**
     * 截「执行通道」卡本身。
     *
     * 通道卡在页面中部（风险卡 / 设备卡 / 链路包卡之后）：直接截整页只会拍到顶部的风险卡，
     * 三张图会一模一样；所以先滚到卡片（[CHANNEL_CARD_TAG]），再只截这张卡的节点。
     */
    private fun captureChannelCard(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val node = composeRule.onNodeWithTag(CHANNEL_CARD_TAG)
        node.performScrollTo()
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    @Test
    fun shizukuNotInstalledScreenshot() {
        setPage(ShizukuStatus.NotInstalled)
        captureChannelCard("93-temproot-shizuku-not-installed")
    }

    /** 已有 root：通道卡截图（v2.7 的核心状态）。 */
    @Test
    fun rootRecommendedScreenshot() {
        setPage(
            ShizukuStatus.NotInstalled,
            rootAvailable = true,
            mode = com.machrui.devicestool.temproot.TempRootMode.Root,
        )
        captureChannelCard("96-temproot-root-recommended")
    }

    @Test
    fun shizukuDeniedScreenshot() {
        setPage(ShizukuStatus.PermissionDenied)
        captureChannelCard("94-temproot-shizuku-denied")
    }

    @Test
    fun shizukuAuthorizedScreenshot() {
        setPage(ShizukuStatus.Authorized)
        captureChannelCard("95-temproot-shizuku-authorized")
    }

}
