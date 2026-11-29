package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ExecutionChannel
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

    /** 命中内置 profile（OnePlus PYB110 / 6.18.21）：链路本身是「可运行」的。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
        buildId = "BP2A.250705.008",
        productDevice = "PYB110",
        boardPlatform = "sun",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    /**
     * @param installedVersion 内置安装器看到的「设备上已装版本」：未安装必然是 null，
     *        其它三态默认「已装 13.6.0」（能跑起来就一定装了 manager）
     */
    private fun setPage(
        status: ShizukuStatus,
        allowInApp: Boolean = false,
        installedVersion: String? = if (status is ShizukuStatus.NotInstalled) null else "13.6.0",
        installNotice: String? = null,
        rootAvailable: Boolean = false,
    ) {
        composeRule.setContent {
            DevicesToolTheme {
                // 官方弹窗要 Scaffold 的 popupHost 才画得出来（与 MainScreen 的层级一致）
                Scaffold {
                    TempRootPage(
                        facts = supportedFacts,
                        match = TempRootProfiles.match(supportedFacts),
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
                        installedShizukuVersion = installedVersion,
                        shizukuInstallNotice = installNotice,
                        rootAvailable = rootAvailable,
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

    /** 未授权 + 勾选「仍然尝试应用内」：「开始」可用，但通道降级为应用内。 */
    @Test
    fun inAppFallbackEnablesStart() {
        setPage(ShizukuStatus.PermissionDenied, allowInApp = true)
        composeRule.onNodeWithText("In-app (almost certainly fails)").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertIsEnabled()
    }

    // ———— v2.7：内置 Shizuku 安装器 ————

    /** 没装 Shizuku：卡片里直接给「内置 13.6.0 · 2.5 MB」+「安装 Shizuku」，不必去商店。 */
    @Test
    fun installerOffersBundledInstallWhenMissing() {
        setPage(ShizukuStatus.NotInstalled)
        composeRule.onNodeWithText("Bundled Shizuku 13.6.0 · 2.5 MB").assertExists()
        composeRule.onNodeWithText("Install Shizuku").assertExists()
        composeRule.onNodeWithText("Shizuku is a third-party open-source app", substring = true).assertExists()
        composeRule.onNodeWithText("https://github.com/RikkaApps/Shizuku").assertExists()
        // 已安装 / 可更新的两行此时都不该出现
        composeRule.onNodeWithText("Installed", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Can update to", substring = true).assertDoesNotExist()
    }

    /** 装了 13.5.2：显示「已安装 13.5.2」+「可更新到 13.6.0」，按钮变成「更新 Shizuku」。 */
    @Test
    fun installerOffersUpdateWhenInstalledVersionIsOlder() {
        setPage(ShizukuStatus.Authorized, installedVersion = "13.5.2")
        composeRule.onNodeWithText("Installed 13.5.2").assertExists()
        composeRule.onNodeWithText("Can update to 13.6.0").assertExists()
        composeRule.onNodeWithText("Update Shizuku").assertExists()
        composeRule.onNodeWithText("Install Shizuku").assertDoesNotExist()
    }

    /** 已是最新（13.6.0）：只显示「已安装 13.6.0」，没有安装 / 更新按钮。 */
    @Test
    fun installerShowsInstalledVersionWithoutButtonsWhenUpToDate() {
        setPage(ShizukuStatus.Authorized, installedVersion = "13.6.0")
        composeRule.onNodeWithText("Installed 13.6.0").assertExists()
        composeRule.onNodeWithText("Install Shizuku").assertDoesNotExist()
        composeRule.onNodeWithText("Update Shizuku").assertDoesNotExist()
    }

    // ———— v2.7：root 通道（已 root 的设备不需要 Shizuku）————

    /** 已有 root：通道显示「Root（推荐）」，执行身份写明「已检测到」，没装 Shizuku 也能点开始。 */
    @Test
    fun rootChannelIsRecommendedWithoutShizuku() {
        setPage(ShizukuStatus.NotInstalled, rootAvailable = true)
        composeRule.onNodeWithText("Root (recommended)").assertExists()
        composeRule.onNodeWithText("Root (uid 0), detected").assertExists()
        composeRule.onNodeWithText("Start (needs confirmation)").assertExists().assertIsEnabled()
        // 已有 root 时安装块降级为「可选」，但仍可主动安装（不会藏起来）
        composeRule.onNodeWithText("Shizuku (optional when not rooted)").assertExists()
        composeRule.onNodeWithText("Install Shizuku").assertExists()
    }

    /** 没有 root 时不能声称 Root 通道可用（仍然走 Shizuku 门禁）。 */
    @Test
    fun withoutRootTheChannelIsNotRoot() {
        setPage(ShizukuStatus.NotInstalled, rootAvailable = false)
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
        setPage(ShizukuStatus.NotInstalled, rootAvailable = true)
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

    /** v2.7：未安装 + 内置安装按钮（就是需求里那张「执行通道卡（未安装显示内置安装按钮）」）。 */
    @Test
    fun shizukuBundledInstallerScreenshot() {
        setPage(ShizukuStatus.NotInstalled)
        captureChannelCard("96-temproot-shizuku-installer")
    }

    /** v2.7：装了更旧版本 → 「已安装 13.5.2」+「可更新到 13.6.0」+「更新 Shizuku」。 */
    @Test
    fun shizukuBundledInstallerUpdateScreenshot() {
        setPage(ShizukuStatus.Authorized, installedVersion = "13.5.2")
        captureChannelCard("97-temproot-shizuku-installer-update")
    }
}
