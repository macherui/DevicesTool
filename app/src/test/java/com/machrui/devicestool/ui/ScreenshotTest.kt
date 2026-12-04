package com.machrui.devicestool.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.data.ThemeMode
import com.machrui.devicestool.flash.BackupUiState
import com.machrui.devicestool.flash.FlashError
import com.machrui.devicestool.flash.FlashStep
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.flash.FlasherRepository
import com.machrui.devicestool.flash.FlashingViewModel
import com.machrui.devicestool.flash.RootUiState
import com.machrui.devicestool.ui.screen.AboutScreen
import com.machrui.devicestool.ui.screen.HomeScreen
import com.machrui.devicestool.ui.screen.OobeScreen
import com.machrui.devicestool.ui.screen.PartitionScreen
import com.machrui.devicestool.ui.screen.TerminalScreen
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 界面截图测试 —— 在 JVM 上真实渲染 Compose 并导出 PNG，用于在无真机/模拟器时核对视觉效果。
 *
 * 产物输出到 `app/build/screenshots/` 目录（PNG 文件）。
 * 渲染在英文语言环境下进行（Robolectric 默认 en-US），因此断言文案使用英文资源。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {

    // 用 Android Compose 规则而非纯 Compose 规则：OverlayDialog 需要真实的窗口宿主
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        // 推进动画时钟，让级联入场等动画结算完毕，避免拍到尚未浮现的空白
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    /** 不推进时钟直接拍：配合 mainClock.autoAdvance = false 拍**中间帧**。 */
    private fun captureNow(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  mid ${bitmap.width}x${bitmap.height}")
    }

    private fun setMainContent(configure: (SettingsStore) -> Unit = {}) {
        composeRule.setContent {
            val store = remember {
                SettingsStore(context).also {
                    // 完成状态模拟为已走过 OOBE，直接进主界面
                    it.completeOobe()
                    configure(it)
                }
            }
            CompositionLocalProvider(LocalSettingsStore provides store) {
                DevicesToolTheme(settings = store.settings) {
                    MainScreen(FlashingViewModel(FlasherRepository(context)))
                }
            }
        }
    }

    /**
     * 点底栏的一个标签（主页 / 功能 / 设置）。
     *
     * 先按 Role.Tab 精确匹配底栏项（OS4 玻璃胶囊与 OS3 NavigationBar 都带这个 Role），
     * 匹配不到再退回按文本点击——不同 miuix 版本的可访问性配置略有差异。
     */
    private fun openTab(label: String) {
        val clickedAsTab = runCatching {
            composeRule.onNode(
                SemanticsMatcher("Tab '$label'") { node ->
                    node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        node.config.getOrNull(SemanticsProperties.Text)
                            ?.any { it.contains(label) } == true
                },
            ).performClick()
        }.isSuccess
        if (!clickedAsTab) {
            composeRule.onAllNodesWithText(label).onFirst().performClick()
        }
        composeRule.waitForIdle()
    }

    /**
     * 主页现在只剩状态卡 + 设备信息（「快捷操作」卡已整块搬到「功能」页），
     * 这里仍把列表滚到最底，确认底部留白与悬浮底栏不打架。
     */
    private fun scrollHomeToBottom() {
        repeat(3) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst()
                    .performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    /**
     * 从「功能」页的入口行进入功能页（分区刷写/备份 / AK3 内核 / USB 刷写 / 终端 / ROM 查询）。
     *
     * 入口已经不在主页：先点底栏第二项「功能」，再点那一行。
     */
    private fun openFeatureFromFeaturesTab(rowLabel: String) {
        openTab("Features")
        composeRule.onAllNodesWithText(rowLabel).onFirst().performClick()
        composeRule.waitForIdle()
    }

    /** 当前页显示的副标题（用来确认底栏切页真的切到了那一页）。 */
    private fun subtitleVisible(text: String): Boolean =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun homeTab() {
        setMainContent()
        scrollHomeToBottom()
        capture("01-home")
    }

    /**
     * 底栏第二项「功能」：刷写（分区 / 内核·Dtbo / USB 刷写）+ 工具（终端 / ROM 查询）两组入口。
     *
     * 这一页就是原来主页「快捷操作」卡的去处；底栏三项同框可见。
     */
    @Test
    fun featuresTab() {
        setMainContent()
        openTab("Features")
        assertTrue("没进到「功能」页", subtitleVisible("Flashing and tools"))
        capture("15-features")
    }

    /** 底栏三项：主页 / 功能 / 设置——每一项都能切到自己的页面（0 / 1 / 2）。 */
    @Test
    fun bottomBarSwitchesBetweenThreeTabs() {
        setMainContent()
        assertTrue("没停在主页", subtitleVisible("Status and device information"))
        openTab("Features")
        assertTrue("没进到「功能」页", subtitleVisible("Flashing and tools"))
        openTab("Settings")
        assertTrue("没进到设置页", subtitleVisible("Appearance and behaviour"))
    }

    /** 已授权态：验证绿色状态卡与分区计数。 */
    @Test
    fun homeGranted() {
        composeRule.setContent {
            DevicesToolTheme {
                HomeScreen(
                    rootState = RootUiState.Granted,
                    partitionCount = 42,
                    hasRustEngine = true,
                    appVersion = "2.1",
                )
            }
        }
        capture("02-home-granted")
    }

    @Test
    fun partitionTab() {
        setMainContent()
        openFeatureFromFeaturesTab("Partition flash / backup")
        capture("03-partition")
    }

    /**
     * AK3 内核页：入口文案与页面标题都改成了「AK3 kernel」，这一页只收 AnyKernel3 的 zip。
     */
    @Test
    fun kernelTab() {
        setMainContent()
        openFeatureFromFeaturesTab("AK3 kernel")
        capture("04-kernel")
    }

    @Test
    fun settingsTab() {
        setMainContent()
        openTab("Settings")
        capture("05-settings")
    }

    @Test
    fun settingsTabMonetOn() {
        setMainContent()
        openTab("Settings")
        composeRule.onNodeWithText("Enable Monet colors").performClick()
        capture("06-settings-monet")
    }

    /** 悬浮底栏开启后的样子。注意：悬浮底栏只在选中项显示文字，因此不再切换标签。 */
    @Test
    fun floatingBottomBar() {
        setMainContent()
        openTab("Settings")
        capture("07-floating-bar")
    }

    @Test
    fun rootDenied() {
        composeRule.setContent {
            DevicesToolTheme { RootExitScreen() }
        }
        capture("08-root-denied")
    }

    /**
     * 无 root 时的应用根：**不再**被 RootExitScreen 挡在门外。
     *
     * 终端 / ROM 查询 / USB 刷写（目标机侧）都不需要 root，只有「刷本机分区」需要；
     * 这条截图钉住「没有 root 也能进主界面」，刷写权限由 FlashingViewModel 在刷写入口处拦。
     */
    @Test
    fun noRootStillUsable() {
        composeRule.setContent {
            val store = remember { SettingsStore(context) }
            store.completeOobe()
            CompositionLocalProvider(LocalSettingsStore provides store) {
                DevicesToolTheme(settings = store.settings) {
                    DevicesToolApp(FlashingViewModel(FlasherRepository(context)))
                }
            }
        }
        capture("24-no-root-home")
    }

    /** 日志面板在有内容时的样子（含错误态）。 */
    @Test
    fun flashLogStates() {
        composeRule.setContent {
            DevicesToolTheme {
                Box(Modifier.fillMaxWidth().padding(16.dp)) {
                    FlashLog(
                        log = SAMPLE_LOG,
                        running = false,
                        step = FlashStep.Idle,
                        error = FlashError.VERIFY_FAILED,
                    )
                }
            }
        }
        capture("09-log-error")
    }

    /** 首次启动 OOBE 引导（欢迎页，动态光效关闭状态）。 */
    @Test
    fun oobeWelcome() {
        composeRule.setContent {
            DevicesToolTheme {
                OobeScreen(
                    rootState = RootUiState.Granted,
                    selectedTheme = ThemeMode.System,
                    onSelectTheme = {},
                    dynamicBackground = false,
                    onFinish = {},
                )
            }
        }
        capture("00-oobe")
    }

    /** 终端页：输入行 + 输出区。 */
    @Test
    fun terminalScreen() {
        composeRule.setContent {
            DevicesToolTheme {
                Box(Modifier.fillMaxSize()) {
                    TerminalScreen(onBack = {})
                }
            }
        }
        capture("12-terminal")
    }

    /**
     * 一镜到底：**从「功能」页**「分区刷写/备份」那一行点下去后，页面从那一行连续长成整页。
     *
     * 这里只在动画中途截一张（不推进到 1200ms），用来核对起点确实是那一行的矩形
     * ——入口搬到功能页之后，这条链路必须和原来在主页时一模一样。
     */
    @Test
    fun seamlessPartitionOpen() {
        setMainContent()
        openTab("Features")
        // 关掉自动推进：否则 captureToImage 内部会 waitForIdle，把动画直接跑完，
        // 只能拍到终点。手动推进时钟才能看到「从那一行长成整页」的中间帧。
        composeRule.mainClock.autoAdvance = false
        composeRule.onAllNodesWithText("Partition flash / backup").onFirst().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        // 240ms：页面已经长到接近整屏但还没落定，边界、缩放和模糊都还看得出来，
        // 比 120ms 那种「刚起步、还很糊」的帧更能说明「从那一行长成整页」。
        composeRule.mainClock.advanceTimeBy(240)
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "13-seamless-mid.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  mid-frame ${bitmap.width}x${bitmap.height}")
        composeRule.mainClock.autoAdvance = true
        capture("14-partition-open")
    }

    /** 全屏「关于」页（动态光效关闭状态）。 */
    @Test
    fun aboutScreen() {
        composeRule.setContent {
            DevicesToolTheme {
                AboutScreen(dynamicBackground = false, onBack = {})
            }
        }
        capture("10-about-screen")
    }

    /**
     * 分区选择器展开态：OS4 下是玻璃下拉（GlassDropdownPreference），OS3 下退回覆盖层列表。
     *
     * 测试环境没有 root、读不到真实分区，所以直接渲染分区页（internal 可见），
     * 喂一组示例分区后点开下拉 —— 弹层才会真正弹出来。
     */
    @Test
    fun partitionPickerDialog() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = SAMPLE_PARTITIONS,
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = emptySet(),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                )
            }
        }
        composeRule.waitForIdle()
        // 点「分区」这一行（官方 spinner，Role = DropdownList）展开覆盖层。
        // 该行合并了 bottomAction（重新读取按钮），节点中心会落在按钮上，
        // 所以按位置点在行的上半部分（标题/取值所在的那一行）。
        composeRule.onNode(
            SemanticsMatcher("Partition spinner") { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList
            },
        ).performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width / 2f, height * 0.18f))
        }
        capture("11-partition-picker")
    }

    // ———— 动画审计（第 5 / 6 条）：中间帧与落定帧 ————

    /**
     * tab 切换：中间帧（120ms）与落定帧。
     *
     * 淡入淡出 / 缩放已换成官方 GlassMotion token，滑动位移与时长保留（曲线换 SinOutEasing）。
     */
    @Test
    fun tabSwitchMidFrameAndSettled() {
        setMainContent()
        composeRule.mainClock.autoAdvance = false
        openTab("Features")
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("16-tab-switch-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("17-tab-switch-settled")
        composeRule.mainClock.autoAdvance = true
    }

    /**
     * 覆盖层进 / 出：关掉「一镜到底」走 overlayEnter / overlayExit（滑入 1/7 幅、252ms）。
     */
    @Test
    fun overlayEnterAndExitFrames() {
        setMainContent { store -> store.update { it.copy(seamlessAnimation = false) } }
        openTab("Features")
        composeRule.mainClock.autoAdvance = false
        composeRule.onAllNodesWithText("Partition flash / backup").onFirst().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("18-overlay-enter-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("19-overlay-enter-settled")
        // 关闭：点覆盖页自己的返回键
        composeRule.onAllNodesWithContentDescription("Back").onLast().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(100)
        captureNow("20-overlay-exit-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("21-overlay-exit-settled")
        composeRule.mainClock.autoAdvance = true
    }

    /**
     * 底栏显隐（官方 GlassNavigationBar(visible = …) / navShowHide 弹簧）：隐藏中间帧、隐藏落定帧、
     * 出现中间帧、出现落定帧。
     */
    @Test
    fun bottomBarShowHideFrames() {
        setMainContent { store -> store.update { it.copy(seamlessAnimation = false) } }
        openTab("Features")
        composeRule.mainClock.autoAdvance = false
        composeRule.onAllNodesWithText("Partition flash / backup").onFirst().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(80)
        captureNow("22-bottom-bar-hiding-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("23-bottom-bar-hidden")
        composeRule.onAllNodesWithContentDescription("Back").onLast().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(80)
        captureNow("26-bottom-bar-showing-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("27-bottom-bar-shown")
        composeRule.mainClock.autoAdvance = true
    }

    private companion object {
        val SAMPLE_PARTITIONS = listOf(
            "boot",
            "dtbo",
            "init_boot",
            "vendor_boot",
            "super",
            "system",
            "vendor",
            "product",
        )

        val SAMPLE_LOG = """
            preparing partition: boot
            image ready: /data/user/0/com.machrui.devicestool/cache/flash_image_1759776000
            image 100663296 bytes -> partition boot
            OK: wrote 100663296 bytes to partition 'boot'

            --- verify ---
            ERROR: 3 block(s) mismatch
        """.trimIndent()
    }
}