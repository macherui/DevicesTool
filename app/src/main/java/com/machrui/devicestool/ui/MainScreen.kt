package com.machrui.devicestool.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.data.AppSettings
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.flash.FlashError
import com.machrui.devicestool.flash.FlashStep
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.flash.FlashingViewModel
import com.machrui.devicestool.flash.ImageInfo
import com.machrui.devicestool.ui.component.AppBackground
import com.machrui.devicestool.ui.component.LocalGlassBackdrop
import com.machrui.devicestool.ui.component.LocalHasCustomBackground
import com.machrui.devicestool.ui.component.KeyEventBlocker
import com.machrui.devicestool.ui.screen.DeveloperOptionsScreen
import com.machrui.devicestool.ui.screen.FastbootScreen
import com.machrui.devicestool.ui.component.RebootDialog
import com.machrui.devicestool.ui.component.RebootIcon
import com.machrui.devicestool.ui.screen.AboutScreen
import com.machrui.devicestool.ui.screen.FeaturesScreen
import com.machrui.devicestool.hwprobe.HwProbeRepository
import com.machrui.devicestool.ui.screen.HomeScreen
import com.machrui.devicestool.ui.screen.HwProbeScreen
import com.machrui.devicestool.ui.screen.LogScreen
import com.machrui.devicestool.ui.screen.SettingsScreen
import com.machrui.devicestool.updater.ApkUpdater
import com.machrui.devicestool.updater.AutoUpdateCheck
import com.machrui.devicestool.updater.GitHubReleases
import com.machrui.devicestool.updater.InstallOutcome
import com.machrui.devicestool.updater.ReleaseInfo
import com.machrui.devicestool.updater.UpdateFailure
import com.machrui.devicestool.updater.UpdateMessageDialog
import com.machrui.devicestool.updater.UpdateNotesDialog
import com.machrui.devicestool.updater.UpdateProgressDialog
import com.machrui.devicestool.updater.UpdateUiState
import com.machrui.devicestool.ui.screen.Ak3KernelScreen
import com.machrui.devicestool.ui.screen.PartitionScreen
import com.machrui.devicestool.ui.screen.RomLoginDialog
import com.machrui.devicestool.ui.screen.RomQueryScreen
import com.machrui.devicestool.ui.screen.TempRootScreen
import com.machrui.devicestool.ui.screen.TerminalScreen
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.logging.LogLevel
import com.machrui.devicestool.romquery.RomQueryViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.machrui.devicestool.ui.util.BlurredBar
import com.machrui.devicestool.ui.util.MomentumBackState
import com.machrui.devicestool.ui.util.MomentumPredictiveBackEffect
import com.machrui.devicestool.ui.util.momentumBackTransform
import com.machrui.devicestool.ui.util.rememberBlurBackdrop
import com.machrui.devicestool.util.OpenUrl
import top.yukonga.miuix.kmp.blur.layerBackdrop as miuixLayerBackdrop
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.anim.SinOutEasing
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.material.GlassDefaults
import com.machrui.devicestool.ui.theme.isInDarkTheme
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.FeatureWindow
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.LocalOs4Ui
import com.machrui.devicestool.ui.util.GlassDiagnostics
import com.machrui.devicestool.ui.util.LocalGlassOverBackground
import com.machrui.devicestool.ui.util.isRuntimeShaderAvailable
import com.machrui.devicestool.ui.util.LocalPageBackdrop
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.rememberDeviceCornerPx
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import com.machrui.devicestool.ui.util.SeamlessPageFrame
import com.machrui.devicestool.ui.util.SeamlessPredictiveBack
import com.machrui.devicestool.ui.util.rememberSeamlessNavigation
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
// 0.9.5-rc03 起 miuix-icons 模块被移除，图标统一来自 miuix-icons-symbol：
// 每个图标是 MiuixIcons.Symbol 上的扩展属性（top.yukonga.miuix.kmp.icon.symbol.<Name>），
// 类型也从 ImageVector 换成了可变符号 VariableSymbol。
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 页面转场动画（HyperChanger 式方向感知滑动 + 模糊）
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

/**
 * 第 4 条：覆盖层打开时下层模糊（12dp→0）的过渡。
 *
 * 0 = 官方 token（GlassMotion.fadeIn() = tween(80ms, LinearEasing)、fadeOut() = tween(150ms, LinearEasing)）；
 * >0 = 改动前的时长（tween(N, FastOutSlowInEasing)）。真机观感不合适时改成 252 即可回到原样。
 */
private const val BaseCoveredBlurLegacyDurationMs = 0

/**
 * 第 6 条：底栏显隐。
 *
 * true = 官方 `GlassNavigationBar(visible = …)`（内部 GlassMotion.navShowHide() 弹簧）；
 * false = 改动前的「覆盖层打开时把底栏整块摘掉」。真机若出现闪动 / 跳动就改成 false。
 */
private const val UseOfficialNavBarVisibility = true

/**
 * 第 5 条：滑动位移（1/7 幅、1/3 幅）是设计决定，官方没有对应 token，**保留原时长**；
 * 曲线统一换成官方 [SinOutEasing]（t → sin(t·π/2)，javap 核对）。
 */
private const val OverlaySlideInMs = 252
private const val OverlaySlideOutMs = 207
private const val TabSlideInMs = 560
private const val TabSlideOutMs = 460
private const val TabBackSlideInMs = 520
private const val TabBackSlideOutMs = 420

/**
 * 待确认的刷写请求。
 *
 * 用户点击「开始刷写」后不会立即执行，而是先构造该对象并弹出确认对话框；
 * 只有在对话框中再次确认后才会真正调用刷写。
 */
private data class PendingFlash(
    val partition: String,
    val uri: Uri,
    val imageInfo: ImageInfo?,
)

/** 底部导航的一个入口。 */
private data class NavEntry(val icon: ImageVector, val label: Int)

/**
 * AK3 选择器只列 zip。
 *
 * 有的文件管理器把 zip 报成 x-zip-compressed，两个都写上；即便被当成 octet-stream 漏进来，
 * 选完还会再校验一次文件头（见 FlasherRepository.isAk3Archive），不会误刷 img。
 */
private val Ak3MimeTypes = arrayOf("application/zip", "application/x-zip-compressed")

/**
 * 底部导航的三个标签，顺序即页面下标（0 主页 / 1 功能 / 2 设置，见 [MainTabs]）。
 *
 * 玻璃胶囊的宽度只由 `items.size` 决定（3 * 84dp + 16dp = 268dp），
 * 所以增减标签不需要再改任何宽度常量。
 */
private val NavEntries = listOf(
    // NavigationBarItem 与 GlassNavigationItem 的 icon 参数仍要求 ImageVector，
    // 而新图标是 VariableSymbol，所以在这里一次性物化（顶层 val，只算一次，
    // 不会跟着重组反复解码轮廓）。
    // index 0 的「主页」：符号库没有 Home，HomeButton 是圆角方块（导航键样式，已排除），
    // 真正对应的房子图形是 HomeScreen（外墙 + 门洞的实心房子），见交付说明里的映射表。
    NavEntry(MiuixIcons.Symbol.HomeScreen.toImageVector(), R.string.tab_home),
    NavEntry(MiuixIcons.Symbol.GridView.toImageVector(), R.string.tab_features),
    NavEntry(MiuixIcons.Symbol.Settings.toImageVector(), R.string.tab_settings),
)

/**
 * 底栏三项与页面下标的映射（纯逻辑，单测见 MainTabsTest）。
 *
 * 三件事只在这里定义一次：
 *  1. 点底栏第 N 项 → 切到哪一页（[pageForBarIndex]）；
 *  2. 当前页 → 底栏高亮第几项（[barIndexForPage]）；
 *  3. 关掉功能页覆盖层 → 回到哪一页（[pageAfterFeatureClose]，回到**来源 tab**）。
 *
 * 底栏从两项改成三项时，原来散在调用处的 `selectTab(4)` / `NavEntries.lastIndex`
 * 这类硬编码会全部错位，所以统一收进这个对象。
 */
internal object MainTabs {

    /** 主页：状态卡 + 设备信息。 */
    const val HOME = 0

    /** 功能页：刷写与工具入口（原主页「快捷操作」卡）。 */
    const val FEATURES = 1

    /** 设置页。 */
    const val SETTINGS = 2

    /** 底栏项数。 */
    const val COUNT = 3

    /** 底栏下标 → 页面下标（两者一一对应；越界按最近的一端夹住）。 */
    fun pageForBarIndex(index: Int): Int = index.coerceIn(0, COUNT - 1)

    /** 页面下标 → 底栏高亮下标。 */
    fun barIndexForPage(page: Int): Int = page.coerceIn(0, COUNT - 1)

    /** 关掉功能页后回到的页面：**打开它的那个 tab**，不是写死的主页。 */
    fun pageAfterFeatureClose(sourceTab: Int): Int = sourceTab.coerceIn(0, COUNT - 1)
}

/**
 * 主界面：底部导航三个标签（主页 / 功能 / 设置）。
 *
 *  - 主页：root / Bootloader 状态卡 + 设备信息；
 *  - 功能：分区（刷写 / 备份）/ AK3 内核 / USB 刷写 / 终端 / ROM 查询五个入口（[FeaturesScreen]）；
 *  - 设置：外观、界面、日志、开发者选项。
 *
 * 功能页（分区 / AK3 内核 / USB 刷写 / 终端 / ROM 查询 / 日志）叠在上面这三页**之上**，
 * 走「一镜到底」进出；页面顶部为 MIUI 风格大标题（含副标题，随滚动收起），
 * 刷写成功后右下角提供非打断式重启 FAB。
 */
@Composable
fun MainScreen(
    viewModel: FlashingViewModel,
) {
    var showAbout by remember { mutableStateOf(false) }
    var showReboot by remember { mutableStateOf(false) }
    var fastbootUri by remember { mutableStateOf<Uri?>(null) }
    var fastbootInfo by remember { mutableStateOf<com.machrui.devicestool.flash.ImageInfo?>(null) }

    // 页面转场：HyperChanger 式方向感知滑动 + 模糊过渡（替代 Pager 翻页）
    var selectedTab by remember { mutableIntStateOf(MainTabs.HOME) }
    var previousTab by remember { mutableIntStateOf(MainTabs.HOME) }

    // 一镜到底：从「功能」页入口行点进来的功能页由那一行连续长成整页
    // （移植自 HyperChanger 的 SharedViewTransitions，见 ui/util/SeamlessNavigation.kt）
    val seamless = rememberSeamlessNavigation()

    // —— 功能页覆盖层 ——
    // 分区 / AK3 内核 / USB 刷写 / 终端 / ROM 查询 / 日志不再是 AnimatedContent 的分支，
    // 而是叠在底栏页（主页 / 功能 / 设置）**之上**的一层
    // （与 HyperChanger 1.2.2 MainActivity 的页面栈 + AnimatedVisibility 同一结构）：
    // 两层同时可见，下层页一直保持组合（滚动位置不丢），关闭时上层缩回源行、
    // 下层页从模糊 / 圆角里恢复——这是「一镜到底」的另一半。
    var overlayOpen by remember { mutableStateOf(false) }
    // 覆盖层当前画哪一页：关闭动画跑完才允许换掉，退场期间内容还得继续画。
    var overlayPage by remember { mutableIntStateOf(1) }
    // 本次关闭是不是「一镜到底」：是则不叠第二段滑出动画（缩回那一行本身就够明确）。
    var overlayExitSeamless by remember { mutableStateOf(false) }
    /**
     * 关闭已经开始（视觉上还在收尾）。
     *
     * 覆盖层在关闭期间**立即交出指针事件**：收尾只是视觉，用户此刻已经在看来源页了。
     * 这是「返回主页后头 ~1 秒点什么都没反应」的修复点——之前兜底层（铺满整屏、吞掉所有
     * down / move / up 的那个 Box）在整个收尾 spring 期间都留在组合里且可命中。
     */
    var overlayClosing by remember { mutableStateOf(false) }

    /**
     * 打开功能页覆盖层时所在的 tab（来源页）。
     *
     * 功能页现在从底栏第二项「功能」进入，关掉后必须回到「功能」页而不是写死的主页。
     * 回到哪一页只由来源决定，映射见 [MainTabs.pageAfterFeatureClose]。
     */
    var featureSourceTab by remember { mutableIntStateOf(MainTabs.HOME) }

    // 设置先读出来：下面的 openFeature / closeFeature 要用到「一镜到底」与「预测性返回」两个开关。
    val settingsStore = LocalSettingsStore.current
    val settings = settingsStore.settings

    /** 切换底部标签（主页 / 功能 / 设置三项，下标见 [MainTabs]）：页面走方向感知滑动过渡。 */
    fun selectTab(index: Int) {
        if (index == selectedTab) return
        previousTab = selectedTab
        selectedTab = index
    }

    /**
     * 打开功能页覆盖层。
     *
     * 先登记转场的源行（[SeamlessNavigationState.open]）：入口行已经登记了源，这一页就从那一行
     * 「长出来」；没有源就以普通滑入出现。
     */
    fun openFeature(page: Int) {
        if (overlayOpen && overlayPage == page) return
        // 记住「从哪一页点进来的」：关闭功能页时按这个回到来源 tab（见 closeFeature）
        featureSourceTab = selectedTab
        // 「一镜到底」关闭时走原有普通转场：不登记源行，SeamlessPageFrame 原样画页面，
        // 进出场交给 AnimatedVisibility 的滑入 / 滑出（252ms 进、207ms 出）。
        val seamlessOpen = settings.seamlessAnimation && seamless.open(page)
        if (!seamlessOpen) seamless.clear(page)
        overlayPage = page
        overlayExitSeamless = false
        overlayClosing = false
        overlayOpen = true
    }

    // ROM 查询页的 ViewModel（页面级：只在这一页存活，退出覆盖层也不会丢状态太多）。
    // 登录态要用 SharedPreferences + AndroidKeyStore，所以需要 applicationContext。
    val romAppContext = LocalContext.current.applicationContext
    val romQueryViewModel: RomQueryViewModel = viewModel { RomQueryViewModel(romAppContext) }
    val romForm by romQueryViewModel.form.collectAsState()
    val romState by romQueryViewModel.state.collectAsState()
    val romDevices by romQueryViewModel.devices.collectAsState()
    val romDeviceTable by romQueryViewModel.deviceTableSource.collectAsState()
    val romLoginState by romQueryViewModel.loginState.collectAsState()
    val romLoginUi by romQueryViewModel.loginUi.collectAsState()
    val romNotice by romQueryViewModel.notice.collectAsState()
    val romHistory by romQueryViewModel.history.collectAsState()
    val romOtaMeta by romQueryViewModel.otaMeta.collectAsState()
    val romXms by romQueryViewModel.xms.collectAsState()

    val flashState by viewModel.flashState.collectAsState()
    val log by viewModel.log.collectAsState()
    val partitions by viewModel.partitions.collectAsState()
    val partitionsLoading by viewModel.partitionsLoading.collectAsState()
    val rootState by viewModel.rootState.collectAsState()
    // RAM/ROM 厂商探测：root 就绪后后台跑一次，主页摘要与「RAM/ROM 厂商」页共用同一份报告
    val hwProbe by HwProbeRepository.state.collectAsState()
    val hwAppContext = LocalContext.current.applicationContext
    LaunchedEffect(rootState) {
        if (rootState == com.machrui.devicestool.flash.RootUiState.Granted) {
            HwProbeRepository.refresh(hwAppContext, force = false)
        }
    }
    // Bootloader 解锁状态（无 root 也能读）：主页状态卡展示，刷写入口用它做前置校验
    val bootloaderInfo by viewModel.bootloader.collectAsState()
    val privilegeNotice by viewModel.privilegeNotice.collectAsState()
    val hasRustEngine by viewModel.hasRustEngine.collectAsState()
    // 备份状态（进度 / 结果 / 失败）与 AK3 失败分类
    val backupState by viewModel.backupState.collectAsState()
    val ak3Failure by viewModel.ak3Failure.collectAsState()
    // 刷机脚本（USB 线刷页）：脚本内容 / 选项 / 扫描结果 / 日志都在 ViewModel 里
    val scriptState by viewModel.scriptState.collectAsState()

    // 预测性返回的手势进度上限：设置里的百分比（10..100）→ 0.1f..1f（与 HyperChanger 同一映射）
    val predictiveBackMaxProgress =
        AppSettings.predictiveBackMaxProgress(settings.predictiveBackProgress)

    // 底栏三项：主页 / 功能 / 设置（顺序即页面下标，见 [MainTabs]）；玻璃胶囊按项目数
    // 自动收窄并居中（3 * 84dp + 16dp = 268dp）。底栏在「Scaffold 槽」与「下层副本」
    // 两处渲染，参数必须完全一致。
    val navItems = remember { NavEntries }
    val bottomBarSelectedIndex = MainTabs.barIndexForPage(selectedTab)

    val context = LocalContext.current
    val appVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }

    val running = flashState.step.isRunning()

    // —— 官方 Snackbar：操作结果用非打断式提示反馈 ——
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 刷写被权限挡下（无 root / Bootloader 未解锁）：只弹一条 Snackbar 说明原因，
    // 不弹「刷写失败」对话框——那次刷写根本没有启动。
    LaunchedEffect(privilegeNotice) {
        privilegeNotice?.let { reason ->
            val text = context.getString(reason.messageRes())
            viewModel.clearPrivilegeNotice()
            snackbarHostState.showSnackbar(text)
        }
    }

    // ———— 检查更新（GitHub Releases）————
    // 下载进度放在 updater 包的 process 级单例里（旋转屏幕不中断），这里只做读 + 轮询 + 展示。
    val resources = LocalResources.current
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var updateMessageTitleRes by remember { mutableIntStateOf(0) }
    var updateMessageBody by remember { mutableStateOf("") }

    fun showUpdateMessage(titleRes: Int, body: String) {
        updateMessageTitleRes = titleRes
        updateMessageBody = body
    }

    /**
     * 失败原因 → 用户看得懂的文案。
     *
     * updater 包只给分类（[UpdateFailure]）+ 技术细节，不写死语言；仓库还没有任何 Release
     * （GitHub 404）与网络不可用是两种最常见的「什么都没发生」，必须说清楚、不能静默。
     */
    fun updateFailureText(failure: UpdateUiState.Failed): String = when (failure.kind) {
        UpdateFailure.NoRelease -> resources.getString(R.string.update_no_release)
        UpdateFailure.Network -> resources.getString(R.string.update_network_failed)
        else -> failure.message.ifBlank { resources.getString(R.string.update_failed_title) }
    }

    /**
     * 检查更新。
     *
     * [silent] = 启动时的自动检查：只有发现新版本才弹对话框；已是最新 / 检查失败都不打扰用户
     * （失败只写日志）。「已是最新版本」与失败原因只在用户手动点「设置 → 检查更新」时给。
     */
    fun startUpdateCheck(silent: Boolean = false) {
        if (updateState is UpdateUiState.Checking || updateState is UpdateUiState.Downloading) return
        updateState = UpdateUiState.Checking
        if (!silent) {
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.update_checking)) }
        }
        scope.launch {
            when (val result = GitHubReleases.check(appVersion)) {
                is UpdateUiState.Available -> updateState = result
                is UpdateUiState.Latest -> {
                    updateState = UpdateUiState.Idle
                    if (!silent) {
                        showUpdateMessage(
                            R.string.update_latest_title,
                            resources.getString(R.string.update_latest_message, result.current),
                        )
                    }
                }
                is UpdateUiState.Failed -> {
                    updateState = UpdateUiState.Idle
                    if (silent) {
                        AppLog.warn("update", "启动自动检查失败：" + updateFailureText(result))
                    } else {
                        showUpdateMessage(R.string.update_failed_title, updateFailureText(result))
                    }
                }
                else -> updateState = UpdateUiState.Idle
            }
        }
    }

    fun startUpdateDownload(release: ReleaseInfo) {
        val url = release.apkUrl ?: return
        updateState = UpdateUiState.Downloading(release, null)
        ApkUpdater.start(context, url, "DevicesTool-" + release.versionName + ".apk")
    }

    // 下载进度轮询：ApkUpdater.progress 是 @Volatile，200ms 读一次足够顺滑
    val downloadingRelease = (updateState as? UpdateUiState.Downloading)?.release
    LaunchedEffect(downloadingRelease) {
        if (downloadingRelease == null) return@LaunchedEffect
        while (true) {
            val current = updateState as? UpdateUiState.Downloading ?: break
            updateState = current.copy(progress = ApkUpdater.progress)
            if (!ApkUpdater.inFlight) {
                updateState = UpdateUiState.Idle
                when (val outcome = ApkUpdater.lastOutcome) {
                    is InstallOutcome.PermissionRequired -> showUpdateMessage(
                        R.string.update_permission_title,
                        resources.getString(R.string.update_permission_message),
                    )
                    is InstallOutcome.NoInstaller -> showUpdateMessage(
                        R.string.update_failed_title,
                        resources.getString(R.string.update_no_installer),
                    )
                    is InstallOutcome.Failed -> scope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.update_download_failed, outcome.message),
                        )
                    }
                    else -> Unit
                }
                break
            }
            delay(200)
        }
    }

    // 启动时静默检查一次：只有发现新版本才弹更新对话框；已是最新 / 失败都不打扰用户
    // （失败只写日志），「已是最新版本」这类反馈只在手动点「设置 → 检查更新」时给。
    // 闸门按进程算（[AutoUpdateCheck]）：转屏重建组合不会又去请求一次 GitHub。
    LaunchedEffect(Unit) { if (AutoUpdateCheck.claim()) startUpdateCheck(silent = true) }

    /**
     * 关闭功能页覆盖层。
     *
     * 有无缝记录：反向跑同一个 spring 缩回源行，期间下层主页一直可见（[SeamlessPageFrame] 只裁剪上层），
     * 动画结束后才把覆盖层撤掉；手势松手时把速度与视觉起点一并交给 spring。
     * 没有记录：退回原来的滑出 + 淡出退场。
     */
    fun closeFeature(page: Int) {
        // 先回来源 tab：功能页是从「功能」页进来的，返回时应该停在功能页上。
        // 正常情况下 selectedTab 本来就没变（覆盖层期间底栏隐藏、无法切页），这里是兜底；
        // 也让「关闭后回到哪一页」只有 [MainTabs.pageAfterFeatureClose] 一处定义。
        val returnTab = MainTabs.pageAfterFeatureClose(featureSourceTab)
        if (selectedTab != returnTab) {
            previousTab = selectedTab
            selectedTab = returnTab
        }
        val entry = seamless.entry(page)
        // 预测性返回关掉时「返回即关页」：设置里那一项要求立即关页，不播缩回动画；
        // 没有无缝记录（一镜到底关闭 / 这一页没有源行）时退回原来的滑出 + 淡出退场。
        if (entry == null || !settings.predictiveBackEnabled) {
            // 立即关页：覆盖层这一帧就没了，但仍然先标记关闭，避免退出动画那 207ms 里
            // 兜底层还在吃事件。
            overlayClosing = true
            overlayExitSeamless = false
            seamless.clear(page)
            overlayOpen = false
            return
        }
        val velocity = if (entry.gesturing) entry.releaseVelocity else 0f
        val effectOrigin = if (entry.gesturing) entry.progress.value else null
        overlayExitSeamless = true
        // 先交出指针事件（与启动收尾在同一个快照里），再开始缩回动画：
        // 用户一旦松手 / 按下返回，主页就应该立刻可点，而不是等 spring 落定。
        overlayClosing = true
        scope.launch {
            entry.close(velocity, effectOrigin)
            // 收尾：先在**帧时钟**上等两帧，让「进度 0」那一帧真的组合并画出来，再摘覆盖层。
            //  - 用 withFrameNanos 而不是固定的 delay(40ms)：spring 尾巴长度 / 屏幕刷新率一变，
            //    固定毫秒数就会早摘或晚摘一帧，晚一帧就是「最后一帧看不到」，早一帧就是「跳一下」；
            //  - 两次状态写入放进同一份可变快照：否则可能出现「entry 已经 null、覆盖层还在画」
            //    的中间帧，SeamlessPageFrame 会退回未裁剪的整页——这是收尾闪一下的另一个来源。
            withFrameNanos { }
            Snapshot.withMutableSnapshot {
                seamless.clear(page)
                overlayOpen = false
            }
        }
    }

    // AK3 的明确失败原因（缺 busybox / 设备不匹配 / 超时 …）：弹一次 Snackbar 后清空。
    // 原文同时留在 ak3FailureMessage 里：AK3 页要用它显示「分类 + 具体原因」。
    val ak3Notice by viewModel.ak3Notice.collectAsState()
    var ak3FailureMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ak3Notice) {
        val text = ak3Notice
        if (!text.isNullOrBlank()) {
            ak3FailureMessage = text
            snackbarHostState.showSnackbar(text)
            viewModel.clearAk3Notice()
        }
    }

    val flashSuccessText = stringResource(R.string.snack_flash_success)
    val flashErrorText = flashState.error?.let { stringResource(it.messageRes()) }
    val logCopiedText = stringResource(R.string.snack_log_copied)
    val backupPathCopiedText = stringResource(R.string.snack_backup_path_copied)
    val folderFallbackText = stringResource(R.string.snack_backup_folder_unsupported)
    val reloadFailedText = stringResource(R.string.partition_picker_empty)

    // 生成刷机脚本后：把保存路径弹一次（页面里也有「保存路径」一行，「执行刚生成的脚本」按钮在卡片里）
    LaunchedEffect(scriptState.generatedPath) {
        val path = scriptState.generatedPath ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(context.getString(R.string.fastboot_gen_done, path))
    }

    // 刷写结束（成功 / 失败）都通过 Snackbar 提示，不再额外弹窗打断
    LaunchedEffect(flashState.step, flashState.error) {
        when {
            flashErrorText != null -> scope.launch { snackbarHostState.showSnackbar(flashErrorText) }
            flashState.step == FlashStep.Done -> scope.launch { snackbarHostState.showSnackbar(flashSuccessText) }
        }
    }

    // 重新读取分区：读完后列表仍为空 → 提示需要手动输入分区名
    var reloadRequested by remember { mutableStateOf(false) }
    LaunchedEffect(partitionsLoading, partitions) {
        if (reloadRequested && !partitionsLoading) {
            reloadRequested = false
            if (partitions.isEmpty()) scope.launch { snackbarHostState.showSnackbar(reloadFailedText) }
        }
    }

    // —— 各刷写卡片的状态 ——
    // 分区名只有一个来源：下拉里选中的分区（不再有手输输入框）
    var partitionName by remember { mutableStateOf("") }
    var partitionUri by remember { mutableStateOf<Uri?>(null) }
    var partitionInfo by remember { mutableStateOf<ImageInfo?>(null) }

    // —— AK3 页 ——
    // 这一页只接受 AnyKernel3 的 .zip：选中后先确认「真的是 zip」，不是就当场拒绝并在页面上
    // 给出「请选择 AnyKernel3 的 .zip 压缩包，镜像刷写请用分区刷写」。
    var ak3Uri by remember { mutableStateOf<Uri?>(null) }
    var ak3Info by remember { mutableStateOf<ImageInfo?>(null) }
    var ak3Rejected by remember { mutableStateOf(false) }

    // —— 备份段 ——
    // 与「刷写」段共用同一份 partitions 列表；选中的分区在切换分段时保留
    var backupSelection by remember { mutableStateOf<Set<String>>(emptySet()) }

    var pendingTarget by remember { mutableStateOf("") }

    // 刷写后是否回读校验（默认开启，更安全；跨旋转保留）
    var verifyAfterFlash by rememberSaveable { mutableStateOf(true) }

    // 二次确认：非 null 表示存在待确认的刷写请求
    var pendingConfirm by remember { mutableStateOf<PendingFlash?>(null) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            when (pendingTarget) {
                "partition" -> partitionUri = uri
                "fastboot" -> fastbootUri = uri
            }
        }
    }

    // AK3 专用选择器：MIME 只列 zip，用户在系统选择器里根本看不到 img
    val ak3Picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ak3Uri = uri
            ak3Rejected = false
        }
    }

    // —— 刷机脚本（v2.4）：选 .sh / 选镜像目录 ——
    // .sh 用 OpenDocument 全类型：部分文件管理器把脚本报成 application/octet-stream，
    // 限定 text/x-sh 会让用户在系统选择器里根本看不到文件。
    val scriptPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importScript(uri)
    }
    // 镜像目录用 OpenDocumentTree（SAF 目录授权）：扫描走 DocumentFile，不要求任何存储权限
    val scriptDirPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) viewModel.pickScriptDirectory(uri)
    }

    // 异步解析所选镜像的文件名与大小
    LaunchedEffect(partitionUri) {
        partitionInfo = partitionUri?.let { viewModel.queryImageInfo(it) }
    }
    LaunchedEffect(fastbootUri) {
        fastbootInfo = fastbootUri?.let { viewModel.queryImageInfo(it) }
    }
    // AK3：解析名字 / 大小，并确认真的是 zip（扩展名或文件头）
    LaunchedEffect(ak3Uri) {
        val uri = ak3Uri
        if (uri == null) {
            ak3Info = null
            ak3Rejected = false
        } else {
            ak3Info = viewModel.queryImageInfo(uri)
            ak3Rejected = !viewModel.isAk3Archive(uri)
        }
    }

    fun pickFor(target: String) {
        pendingTarget = target
        imagePicker.launch(arrayOf("*/*"))
    }

    /**
     * 「打开所在目录」：尽量直接把文件管理器定位到 zip 所在目录。
     *
     * 不用 file:// URI（API 24+ 会 FileUriExposedException），改用系统外部存储文档 URI；
     * 打不开（没有对应文件管理器 / 目录不在主存储）就退回「复制路径」，并把提示交给 Snackbar。
     */
    fun openBackupFolder(path: String?) {
        val folder = path?.substringBeforeLast('/').orEmpty()
        if (folder.isEmpty()) return
        val relative = folder
            .removePrefix("/sdcard/")
            .removePrefix("/storage/emulated/0/")
            .takeIf { it != folder }
        val opened = if (relative != null) {
            val documentId = "primary:" + relative
            val uri = Uri.parse(
                "content://com.android.externalstorage.documents/document/" +
                    Uri.encode(documentId),
            )
            OpenUrl.open(
                context,
                uri,
                mimeType = "vnd.android.document/directory",
                newTask = true,
            )
        } else {
            false
        }
        if (!opened) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("backup-path", path))
            scope.launch { snackbarHostState.showSnackbar(folderFallbackText) }
        }
    }

    /**
     * 发起一次刷写请求（第一次点击）。
     *
     * 不直接执行刷写，而是构造 [PendingFlash] 触发二次确认对话框。
     * 触发条件（三者同时满足，也正是「开始刷写」按钮的可用条件）：
     *  1. 当前没有进行中的刷写任务；
     *  2. 已选择镜像；
     *  3. 分区名非空。
     */
    fun requestFlash(partition: String, uri: Uri?, info: ImageInfo?) {
        if (running || uri == null || partition.isBlank()) return
        // 刷写前先验证「root 权限 + Bootloader 已解锁」：不合格就说明原因，不进入二次确认
        viewModel.flashBlockReason()?.let { reason ->
            viewModel.reportBlocked(reason)
            return
        }
        pendingConfirm = PendingFlash(partition = partition, uri = uri, imageInfo = info)
    }


    // 内容层采样源：OS4 玻璃底栏 / OS3 悬浮液态玻璃底栏都从这里采样。
    // 内部检查 RuntimeShader 能力（API < 33 返回 null，界面自动退回不透明表面）。
    val needBackdrop = settings.os4Ui
    val backdrop = rememberBlurBackdrop(enableBlur = needBackdrop)
    // —— 全应用唯一的「内容采样层」（OS4 玻璃卡片 / 玻璃底栏的采样源）——
    // 记录的只有「背景图 + scrim」（见 AppBackground 的 backdrop 参数）：卡片与底栏都在这层**之外**，
    // 所以采样到的是身下的壁纸，而不是自己（自采样会让面板边缘出现自身模糊）。
    // 没有自定义背景 / API<33 / 画不了 RuntimeShader 时这里是 null：
    // 卡片走 glassPanel 的不透明兜底、底栏继续用上面那份页面记录层，与改动前完全一致。
    val hasCustomBackground = !settings.customBackgroundUri.isNullOrBlank()
    // 「玻璃叠背景」开关：崩溃自愈会把它置 false（见 GlassCrashRecovery）。
    // 关掉时这里恒为 null —— 记录层根本不建，卡片与底栏回到改动前的不透明外观。
    val glassOverBackground = settings.glassOverBackground
    val glassBackdrop = rememberBlurBackdrop(
        enableBlur = needBackdrop && hasCustomBackground && glassOverBackground,
    )
    // 真机排障：开启自定义背景时打一行（tag = glass），一次说清四件事 ——
    // glBackdrop（记录层建没建起来）/ runtimeShader（这台机器能不能编 shader）/
    // api / glassOverBackground（开关状态，含被崩溃自愈关掉的情况）。
    LaunchedEffect(glassBackdrop, hasCustomBackground, needBackdrop, glassOverBackground) {
        if (hasCustomBackground) {
            GlassDiagnostics.logStartup(
                glBackdrop = glassBackdrop,
                runtimeShader = isRuntimeShaderAvailable(),
                api = Build.VERSION.SDK_INT,
                glassOverBackground = glassOverBackground,
            )
        }
    }


    // 与 KSU 一致：主界面没有独立顶栏，全页一个颜色。
    // 页面标题由各页面内部自绘，状态栏 inset 直接下发给页面。
    //
    // 整棵主界面包在 [AppBackgroundHost] 里：有自定义背景时它是「图 + 主题色 scrim」，
    // 没有时就是原来那层纯色（见该 Composable 的注释）。下面这一大块的缩进**保持原样**，
    // 故意不做逐行重排——否则一次改动会在 diff 里变成几百行纯空白变更。
    AppBackgroundHost(
        uri = settings.customBackgroundUri,
        scrimAlpha = settings.backgroundScrim,
        // 记录层：由 AppBackground 挂在「背景图 + scrim」那一层上，再经 LocalGlassBackdrop 下发给卡片
        backdrop = glassBackdrop,
        // 「玻璃叠背景」开关（卡片半透明 / 底栏玻璃都由它统管，崩溃自愈会关掉它）
        overBackgroundEnabled = glassOverBackground,
    ) {
    Scaffold(
        // 有自定义背景时这层整页底色让开（否则它会把背景图整块盖住）；
        // 没有自定义背景时还是主题 background —— 与改动前逐像素一致。
        containerColor = if (LocalHasCustomBackground.current) {
            Color.Transparent
        } else {
            MiuixTheme.colorScheme.background
        },
        // inset 由各页面自己的 PageScaffold 消费；这里只把底栏高度传给页面，
        // 否则底栏高度会叠加系统导航条高度，页面底部多出一截空白。
        contentWindowInsets = WindowInsets(0),
        // 操作结果统一走官方 Snackbar；AppDialog 只留给需要用户确认的高风险操作
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 刷写成功后提供非打断式的重启入口：
        // 不用模态弹窗强制用户做选择，想重启就点，不想就继续操作。
        floatingActionButton = {
            // 功能页覆盖层铺满整屏，FAB 会浮在它上面：功能页打开时不放 FAB
            if (flashState.step == FlashStep.Done && !overlayOpen) {
                FloatingActionButton(
                    onClick = { viewModel.reboot() },
                    modifier = Modifier.padding(end = 4.dp, bottom = 4.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                        contentDescription = stringResource(R.string.action_reboot_now),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        },
        bottomBar = {
            // 功能页打开时**隐藏底栏**（含打开 / 关闭动画期间）。
            //
            // 改动前是整块摘掉（槽位置空 → Scaffold 的 bottom padding 归零，功能页因此用满整屏）。
            // 现在交给官方动画：OS4 走 GlassNavigationBar 的 visible（内部是 GlassMotion.navShowHide()
            // 弹簧，底栏缩放着退场、槽位仍在）；OS3 的 NavigationBar 没有 visible 形参，仍按改动前摘掉。
            // 槽位保留后 bottom padding 不再归零，所以下面的 bottomPadding 在覆盖层打开时改用
            // 「只有导航条 inset」——功能页照样用满整屏（开关见 UseOfficialNavBarVisibility）。
            if (UseOfficialNavBarVisibility || !overlayOpen) {
                BottomNavBar(
                    items = navItems,
                    selectedIndex = bottomBarSelectedIndex,
                    // 有自定义背景时用那条唯一的记录层（背景图 + scrim），玻璃胶囊才透得出背景；
                    // 没有背景时 glassBackdrop 为 null，仍然是改动前那份页面记录层。
                    backdrop = glassBackdrop ?: backdrop,
                    // 底栏下标与页面下标一一对应：0 主页 / 1 功能 / 2 设置
                    onSelect = { index -> selectTab(MainTabs.pageForBarIndex(index)) },
                    visible = !overlayOpen,
                )
            }
        },
    ) { padding ->
        // 无顶栏（KSU 范式）：顶部内边距 = 状态栏高度，直接下发给各页面消费；
        // 底部内边距来自 Scaffold（底栏高度）。
        val topPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            .let { inset -> if (inset != 0.dp) inset + 8.dp else inset }
        // 底栏槽位现在常驻（覆盖层打开时只是隐藏），所以 padding 的底边始终是底栏高度；
        // 覆盖层打开时功能页仍按「只有导航条 inset」留白，页面内容照样用满整屏（与改动前一致）。
        val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomPadding = if (overlayOpen) {
            navBarInset
        } else {
            maxOf(padding.calculateBottomPadding(), navBarInset)
        }

        // 覆盖层的转场进度：打开时 0→1，关闭时 1→0（返回手势与反向 spring 都写进这一个值）
        val overlayEntry = seamless.entry(overlayPage)
        // 真正用来画的那份记录：内容比记录晚一帧才被摘掉，晚的这帧用「最后一次记录」兜底
        // （见 SeamlessNavigationState.lastDrawn 的注释），否则这一帧会画出未裁剪的整页。
        val overlayFrameEntry = overlayEntry ?: seamless.lastDrawn(overlayPage)
        val overlayProgress = when {
            overlayEntry != null -> overlayEntry.progress.value
            overlayOpen -> 1f
            else -> 0f
        }
        // 预测性返回：有源行时由外层的 SeamlessPredictiveBack 驱动「缩回源行」，
        // 其余情况（一镜到底关闭 / 这一页没有源行）由 FeatureWindow 的动量手势驱动「缩小 + 位移」。
        // 两者互斥但互补：不管有没有无缝记录，打开功能页都有跟手返回动画，谁也不会取消谁。
        val overlayMomentumBackEnabled =
            settings.predictiveBackEnabled && overlayEntry == null && !overlayClosing
        // 下层（主页 / 设置）被压住时的样子：模糊 12dp→0、缩放 -0.09→1。
        // 模糊值取参考源码的 baseCoveredBlur（12f），缩放是覆盖层常见的 0.09。
        //
        // 有无缝记录时下层**同帧吃同一条 progress**：animateFloatAsState 即使 animationSpec = snap()
        // 也要晚一帧才落地，于是「overlayProgress 已经是 0」的那一帧下层还停在 0.998 倍 /
        // 0.24dp 模糊上；覆盖层一摘、真正的 1.0 / 0dp 露出来，就是一帧突变。
        // 没有无缝记录（普通滑入 / 滑出）时仍走 252ms 过渡。
        val coveredByOverlay = overlayOpen && overlayEntry == null
        val baseCoveredBlurAnimated by animateFloatAsState(
            targetValue = if (coveredByOverlay) 12f else 0f,
            // 官方 token：fadeIn() = tween(80ms, LinearEasing)、fadeOut() = tween(150ms, LinearEasing)
            // （javap 核对）。与改动前的 tween(252, FastOutSlowInEasing) 差异明显：打开时模糊 80ms 就到位
            // （覆盖层自己还要滑 252ms），关闭时 150ms 线性。
            // BaseCoveredBlurLegacyDurationMs > 0 可退回原时长。
            animationSpec = when {
                BaseCoveredBlurLegacyDurationMs > 0 ->
                    tween(BaseCoveredBlurLegacyDurationMs, easing = FastOutSlowInEasing)
                coveredByOverlay -> GlassMotion.fadeIn()
                else -> GlassMotion.fadeOut()
            },
            label = "baseCoveredBlur",
        )
        val baseCoveredBlur = if (overlayEntry != null) 12f * overlayProgress else baseCoveredBlurAnimated
        // 下层**只模糊、不缩小**（与 HyperChanger 1.2.2 的 baseCoveredBlur 一致）。
        // 之前是「缩到 0.91 + 模糊 12dp」：缩下去之后内容边界离屏幕边缘还有 4.5%，
        // 那一圈直边就是用户看到的「明显长方形」——模糊是糊在内容上的，边界却是硬的。
        // 改成整屏模糊后，能看到的唯一边界是设备圆角（物理边框），界面上不再有直角/直边；

        // 被覆盖时下层收成「设备圆角」的圆角矩形（圆角 0 → 设备圆角，与覆盖进度同步）。
        // 只缩小 + 模糊、不裁圆角，屏幕上看到的就是一个直角长方形——这正是「功能页背景虚化
        // 是个明显长方形」的来源；HyperChanger 用 RoundedCorner 把整屏内容裁成设备圆角，
        // 这里照做（低版本拿不到设备圆角时回落 28dp，见 rememberDeviceCornerPx）。
        val deviceCornerPx = rememberDeviceCornerPx()
        val baseCornerProgress = if (overlayOpen) overlayProgress.coerceIn(0f, 1f) else 0f

        Box(
            Modifier
                .fillMaxSize()
                // 重启弹窗打开时对页面内容做高斯模糊（HyperChanger 弹窗背景效果）
                .blur(if (showReboot) 14.dp else 0.dp),
        ) {
            // ———— 下层：底栏页（主页 / 功能 / 设置） ————
            // 覆盖层打开期间这一层照样在组合里：当前页的 LazyColumn 与滚动位置都不会丢，
            // 关闭时露出来的还是刚才那一屏，而不是重新建出来的页面。
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.miuixLayerBackdrop(backdrop) else Modifier)
                    .then(
                        if (baseCornerProgress > .001f && deviceCornerPx > 0f) {
                            // 被覆盖时下层收成「设备圆角」的圆角矩形：官方 clip 修饰符，
                            // 半径直接取设备圆角（不再手工换算 scale）。
                            Modifier.clip(RoundedCornerShape(deviceCornerPx * baseCornerProgress))
                        } else {
                            Modifier
                        },
                    )
                    .blur(baseCoveredBlur.dp),
            ) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = { tabContentTransform(forward = targetState >= initialState) },
                    label = "tabNavigation",
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    // 页面切换时旧页模糊淡出（API 31+ 生效，低版本自动忽略）
                    val navigatingForward = page >= previousTab
                    val navigationBlurRadius by transition.animateFloat(
                        // 与 tab 滑动同一条官方曲线（SinOutEasing）；时长保持 520ms 不变。
                        transitionSpec = { tween(520, easing = SinOutEasing) },
                        label = "tabNavigationBlur",
                    ) { state ->
                        if (navigatingForward) {
                            if (state == EnterExitState.PostExit) 12f else 0f
                        } else {
                            if (state == EnterExitState.PreEnter) 12f else 0f
                        }
                    }
                    Box(Modifier.fillMaxSize().blur(navigationBlurRadius.dp)) {
                        // 刷写过程中拦截音量键，避免误触改变音量或触发硬件组合键
                        if (running) {
                            KeyEventBlocker { it.key == Key.VolumeDown || it.key == Key.VolumeUp }
                        }
                        when (page) {
                            MainTabs.HOME -> HomeScreen(
                                rootState = rootState,
                                bootloader = bootloaderInfo,
                                partitionCount = partitions.size,
                                hasRustEngine = hasRustEngine,
                                appVersion = appVersion,
                                hwSummary = hwProbe.report?.summary(),
                                topPadding = topPadding,
                                bottomPadding = bottomPadding,
                                topBarActions = {
                                    // 重启菜单入口（KernelSU 范式：系统 / Recovery / Bootloader / Edl）
                                    // 弹窗本体渲染在 MainScreen 顶层（全屏层级），不在顶栏 Row 内
                                    GlassIconButton(onClick = { showReboot = true }) {
                                        RebootIcon(
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                },
                            )

                            // 功能页：原主页「快捷操作」的五个入口，从底栏第二项进入。
                            // 每个入口都在 FeaturesScreen 里登记了一镜到底的源行，所以
                            // 「从哪一行长出来、又缩回哪一行」与原来从主页进入时完全一致。
                            MainTabs.FEATURES -> FeaturesScreen(
                                bottomPadding = bottomPadding,
                                // 开关关闭时连源行录制都省掉（rememberSeamlessRow 收到 null 直接不录）
                                seamless = if (settings.seamlessAnimation) seamless else null,
                                onOpenPartitions = { openFeature(1) },
                                onOpenKernel = { openFeature(2) },
                                onOpenFastboot = { openFeature(3) },
                                onOpenTerminal = { openFeature(4) },
                                onOpenRomQuery = { openFeature(5) },
                                // 7 = 开发者选项（从设置页搬过来的那一页）
                                onOpenDeveloperOptions = { openFeature(7) },
                                // 8 = 临时 Root（可选高级功能，默认不跑，每次都要二次确认）
                                onOpenTempRoot = { openFeature(8) },
                                // 9 = RAM/ROM 厂商（只读探测）
                                onOpenHwProbe = { openFeature(9) },
                            )

                            else -> SettingsScreen(
                                settings = settings,
                                topPadding = topPadding,
                                bottomPadding = bottomPadding,
                                onChange = { transform -> settingsStore.update(transform) },
                                onOpenAbout = { showAbout = true },
                                // 日志页注册成 6 号功能页：与分区 / ROM 查询一样从覆盖层进出
                                onOpenLog = { openFeature(6) },
                                // 写入结果（如「已应用自定义背景」）用顶层的 Snackbar 报，设置页自己不再挂一套宿主
                                onMessage = { text -> scope.launch { snackbarHostState.showSnackbar(text) } },
                                // 「检查更新」入口：摘要显示当前版本号，点击手动检查（启动时另有一次静默检查）
                                appVersion = appVersion,
                                onCheckUpdate = { startUpdateCheck() },
                            )
                        }
                    }
                }
            }

            // 这里原本是「底栏副本」（覆盖层期间在 base 里补画一份底栏）。已经删掉：
            // 副本与真底栏做不到逐像素一致（实例状态 / 玻璃采样源 / Scaffold contentPadding
            // 都会在交接那一帧变化），而底栏现在只有一个常驻实例、画在覆盖层之上（见 bottomBar 槽），
            // 交接本身不存在了，也就不需要副本。

            // ———— 上层：功能页覆盖层（分区 / AK3 内核 / USB 刷写 / 终端） ————
            // 与参考一致：进出场都用 AnimatedVisibility 叠在上层；有无缝记录时进入 / 退出都不再叠
            // 第二段动画——那一页正由 SeamlessPageFrame 从行矩形长成整屏、或缩回源行。
            AnimatedVisibility(
                visible = overlayOpen,
                enter = if (overlayEntry != null) EnterTransition.None else overlayEnter,
                exit = if (overlayExitSeamless) ExitTransition.None else overlayExit,
                label = "featureOverlay",
            ) {
                Box(Modifier.fillMaxSize()) {
                    // 兜底层：铺满整屏、吞掉没被页面消费的点按，避免点功能页空白处时穿透到下层
                    // 主页的快捷行。它放在页面内容**之下**，页面里的按钮 / 列表照常先吃事件。
                    //
                    // 关闭开始（overlayClosing）就把它整块摘掉：它是无条件 consume 的，
                    // 只要还在组合里就吃掉整屏的 down / move / up。之前它一直留到 spring 落定
                    // （约 0.95s）——这就是「返回主页后头约 1 秒滑动、点击都没反应」的直接原因。
                    if (!overlayClosing) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent().changes.forEach { it.consume() }
                                        }
                                    }
                                },
                        )
                    }
                    SeamlessPageFrame(overlayFrameEntry) {
                        when (overlayPage) {
                            1 -> FeatureWindow(
                                onDismiss = { closeFeature(1) },
                                // 有源行时返回先缩回那一行（SeamlessPredictiveBack），
                                // 这里不再叠一层动量缩放，避免两套手势互相取消
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                // 关闭收尾期间返回处理器一律不注册：页面已经在退场，
                                // 再收一次返回会把 closeFeature 重跑一遍（spring 被重启 → 又多一帧）
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                // 「分区」页：刷写 / 备份两个分段共用这一份 partitions 与已选分区
                                PartitionScreen(
                                    onBack = { closeFeature(1) },
                                    partitions = partitions,
                                    partitionsLoading = partitionsLoading,
                                    onReloadPartitions = {
                                        reloadRequested = true
                                        viewModel.loadPartitions()
                                    },
                                    bottomPadding = bottomPadding,
                                    onCopyLog = {
                                        scope.launch { snackbarHostState.showSnackbar(logCopiedText) }
                                    },
                                    flashState = flashState,
                                    log = log,
                                    running = running,
                                    selectedPartition = partitionName,
                                    onSelectPartition = { selected -> partitionName = selected },
                                    imageUri = partitionUri,
                                    imageInfo = partitionInfo,
                                    onPickImage = { pickFor("partition") },
                                    verifyAfterFlash = verifyAfterFlash,
                                    onVerifyChange = { verifyAfterFlash = it },
                                    onRequestFlash = {
                                        requestFlash(partitionName.trim(), partitionUri, partitionInfo)
                                    },
                                    backupState = backupState,
                                    backupSelection = backupSelection,
                                    onToggleBackupPartition = { partition ->
                                        backupSelection = if (backupSelection.contains(partition)) {
                                            backupSelection - partition
                                        } else {
                                            backupSelection + partition
                                        }
                                    },
                                    onSelectAllPartitions = { backupSelection = partitions.toSet() },
                                    onClearBackupSelection = { backupSelection = emptySet() },
                                    onStartBackup = {
                                        viewModel.clearBackupState()
                                        viewModel.startBackup(backupSelection.toList())
                                    },
                                    onCancelBackup = { viewModel.cancelBackup() },
                                    onCopyBackupPath = {
                                        val path = backupState.result?.displayPath
                                        if (!path.isNullOrEmpty()) {
                                            val clipboard =
                                                context.getSystemService(ClipboardManager::class.java)
                                            clipboard?.setPrimaryClip(
                                                ClipData.newPlainText("backup-path", path),
                                            )
                                            scope.launch {
                                                snackbarHostState.showSnackbar(backupPathCopiedText)
                                            }
                                        }
                                    },
                                    onOpenBackupFolder = {
                                        openBackupFolder(backupState.result?.displayPath)
                                    },
                                )
                            }

                            2 -> FeatureWindow(
                                onDismiss = { closeFeature(2) },
                                // 没有源行（或一镜到底关闭）时由 FeatureWindow 的动量手势跟手缩放 / 位移
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                // 关闭收尾期间返回处理器一律不注册：页面已经在退场，
                                // 再收一次返回会把 closeFeature 重跑一遍（spring 被重启 → 又多一帧）
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                // 这一页只做 AK3：没有 img 选择、也没有直接写分区的入口
                                Ak3KernelScreen(
                                    onBack = { closeFeature(2) },
                                    log = log,
                                    running = running,
                                    flashState = flashState,
                                    bottomPadding = bottomPadding,
                                    archiveInfo = ak3Info,
                                    rejected = ak3Rejected,
                                    ak3Failure = ak3Failure,
                                    ak3Notice = ak3FailureMessage,
                                    onPickArchive = { ak3Picker.launch(Ak3MimeTypes) },
                                    onRequestFlash = {
                                        val uri = ak3Uri
                                        if (uri != null && !ak3Rejected) viewModel.flashAk3Package(uri)
                                    },
                                    onCopyLog = {
                                        scope.launch { snackbarHostState.showSnackbar(logCopiedText) }
                                    },
                                )
                            }

                            3 -> FeatureWindow(
                                onDismiss = { closeFeature(3) },
                                // 同上：动量手势与无缝手势互补，不会互相取消
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                // 关闭收尾期间返回处理器一律不注册：页面已经在退场，
                                // 再收一次返回会把 closeFeature 重跑一遍（spring 被重启 → 又多一帧）
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                FastbootScreen(
                                    onBack = { closeFeature(3) },
                                    onPickImage = { pickFor("fastboot") },
                                    imageUri = fastbootUri,
                                    imageName = fastbootInfo?.name,
                                    // 底栏现在常驻且画在覆盖层之上：页面自己要让出底栏那块高度
                                    bottomPadding = bottomPadding,
                                    // —— 刷机脚本（v2.4）——
                                    scriptState = scriptState,
                                    onPickScript = { scriptPicker.launch(arrayOf("*/*")) },
                                    onRunScript = { viewModel.runScript() },
                                    onRunGenerated = { viewModel.runScript() },
                                    onClearScriptLog = { viewModel.clearScriptLog() },
                                    onPickImageDirectory = { scriptDirPicker.launch(null) },
                                    onToggleSkipMi = {
                                        viewModel.updateScriptOptions { it.copy(skipMiImages = !it.skipMiImages) }
                                    },
                                    onToggleEraseData = {
                                        viewModel.updateScriptOptions { it.copy(eraseData = !it.eraseData) }
                                    },
                                    onSlotChange = { slot ->
                                        viewModel.updateScriptOptions { it.copy(slot = slot) }
                                    },
                                    onToggleReboot = {
                                        viewModel.updateScriptOptions { it.copy(reboot = !it.reboot) }
                                    },
                                    onTargetChange = { target ->
                                        viewModel.updateScriptOptions { it.copy(target = target) }
                                    },
                                    onGenerateScript = { viewModel.generateScript() },
                                )
                            }

                            5 -> FeatureWindow(
                                onDismiss = { closeFeature(5) },
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                RomQueryScreen(
                                    form = romForm,
                                    state = romState,
                                    devices = romDevices,
                                    deviceTableSource = romDeviceTable,
                                    onBack = { closeFeature(5) },
                                    onQuery = { romQueryViewModel.query() },
                                    onCodeNameChange = { romQueryViewModel.updateCodeName(it) },
                                    onSelectDevice = { romQueryViewModel.selectDevice(it) },
                                    onRegionChange = { romQueryViewModel.updateRegion(it) },
                                    onCarrierChange = { romQueryViewModel.updateCarrier(it) },
                                    onAndroidChange = { romQueryViewModel.updateAndroidVersion(it) },
                                    onSystemVersionChange = { romQueryViewModel.updateSystemVersion(it) },
                                    onMessage = { text ->
                                        scope.launch { snackbarHostState.showSnackbar(text) }
                                    },
                                    bottomPadding = bottomPadding,
                                    // —— 小米账号登录态（上游 LoginViewModel + LoginDialog）——
                                    // 弹窗本体不在这一页里：由 MainScreen 的根层渲染（见「页面根层的对话框」），
                                    // 这里只拿入口回调和登录态。
                                    loginState = romLoginState,
                                    notice = romNotice,
                                    onClearNotice = { romQueryViewModel.clearNotice() },
                                    onOpenLogin = { romQueryViewModel.openLoginDialog() },
                                    onLogout = { romQueryViewModel.logout() },
                                    // —— 本机信息 / 查询历史（移植自 Updater-KMP）——
                                    history = romHistory,
                                    onFillCurrentDevice = { romQueryViewModel.fillCurrentDevice() },
                                    onSelectHistory = { romQueryViewModel.selectHistory(it) },
                                    onClearHistory = { romQueryViewModel.clearHistory() },
                                    otaMeta = romOtaMeta,
                                    xms = romXms,
                                    onRetryXms = { romQueryViewModel.retryXms() },
                                    )
                            }

                            // 6 = 日志页（设置页「查看日志」进来）：走同一套功能页覆盖层，
                            // 所以返回手势 / 预测性返回 / 一镜到底规则与其它功能页完全一致。
                            6 -> FeatureWindow(
                                onDismiss = { closeFeature(6) },
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                LogScreen(
                                    level = LogLevel.fromId(settings.logLevel),
                                    onLevelChange = { level ->
                                        settingsStore.update { it.copy(logLevel = level.id) }
                                    },
                                    onBack = { closeFeature(6) },
                                    onMessage = { text ->
                                        scope.launch { snackbarHostState.showSnackbar(text) }
                                    },
                                    bottomPadding = bottomPadding,
                                )
                            }

                            // 7 = 开发者选项（从设置页搬过来的那一页）：同样走功能页覆盖层，
                            // 所以返回手势 / 预测性返回 / 一镜到底规则与其它功能页完全一致。
                            7 -> FeatureWindow(
                                onDismiss = { closeFeature(7) },
                                // 没有源行时（一镜到底关闭）由动量手势跟手缩放 / 位移
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                // 关闭收尾期间不注册返回处理器（与其它功能页同一套规则）
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                DeveloperOptionsScreen(
                                    onBack = { closeFeature(7) },
                                    // 三个开关要 root 才能写：把启动时检测到的 root 状态透传下去，
                                    // 没授权时整块禁用（但当前值照常显示，读不需要 root）。
                                    rootAvailable = rootState == com.machrui.devicestool.flash.RootUiState.Granted,
                                    bottomPadding = bottomPadding,
                                    onMessage = { text ->
                                        scope.launch { snackbarHostState.showSnackbar(text) }
                                    },
                                )
                            }

                            // 8 = 临时 Root（可选高级功能）：与其它功能页同一套覆盖层 /
                            // 预测性返回 / 一镜到底规则。页内不自动执行任何东西，
                            // 失败结论只留在这一页，不参与刷写门禁（见 TempRootScreen 注释）。
                            8 -> FeatureWindow(
                                onDismiss = { closeFeature(8) },
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                TempRootScreen(
                                    onBack = { closeFeature(8) },
                                    bottomPadding = bottomPadding,
                                    onMessage = { text ->
                                        scope.launch { snackbarHostState.showSnackbar(text) }
                                    },
                                )
                            }

                            // 9 = RAM/ROM 厂商（只读探测）：与其它功能页同一套覆盖层 /
                            // 预测性返回 / 一镜到底规则。页内不做任何探测，只读仓库里的报告。
                            9 -> FeatureWindow(
                                onDismiss = { closeFeature(9) },
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                HwProbeScreen(
                                    report = hwProbe.report,
                                    loading = hwProbe.loading,
                                    error = hwProbe.error,
                                    onRefresh = {
                                        scope.launch { HwProbeRepository.refresh(hwAppContext) }
                                    },
                                    onBack = { closeFeature(9) },
                                    onMessage = { text ->
                                        scope.launch { snackbarHostState.showSnackbar(text) }
                                    },
                                    bottomPadding = bottomPadding,
                                )
                            }

                            else -> FeatureWindow(
                                onDismiss = { closeFeature(4) },
                                // 同上：动量手势与无缝手势互补，不会互相取消
                                predictiveBackEnabled = overlayMomentumBackEnabled,
                                // 关闭收尾期间返回处理器一律不注册：页面已经在退场，
                                // 再收一次返回会把 closeFeature 重跑一遍（spring 被重启 → 又多一帧）
                                backEnabled = !overlayClosing,
                                predictiveBackMaxProgress = predictiveBackMaxProgress,
                            ) {
                                TerminalScreen(
                                    onBack = { closeFeature(4) },
                                    // 无 root 也能用终端：true 时才经 su 执行，否则走普通 shell
                                    rootAvailable = rootState == com.machrui.devicestool.flash.RootUiState.Granted,
                                    topPadding = topPadding,
                                    // 这里只给「键盘不可见时」的底栏留白。
                                    // 键盘到底占了多少、要不要再补 ime，**只由 TerminalScreen 内部
                                    // 一个判据决定**（那一层同时能看到 ime inset 与窗口缩小量）；
                                    // 外层再用 WindowInsets.ime 判一次，两处判据一旦不一致
                                    // （典型：ROM 不报 ime，只是把窗口缩小），外层以为键盘不可见、
                                    // 把底栏高度当留白加上去，键盘上方就凭空多出一条固定空白。
                                    bottomPadding = bottomPadding,
                                )
                            }
                        }
                    }
                    // 手势 handler 必须注册在内容之后：返回分发按「后注册者优先」，本层才拿得到进度
                    SeamlessPredictiveBack(
                        entry = overlayEntry,
                        // 收尾期间不再接手势：这一页正在缩回去，再预测一次会打断 spring
                        enabled = settings.predictiveBackEnabled && overlayOpen && !overlayClosing,
                        maxProgress = predictiveBackMaxProgress,
                        onBack = { closeFeature(overlayPage) },
                    )
                }
            }
        }

        // —— 页面根层的对话框 ——
        // 官方弹窗（OS4 GlassDialog / OS3 WindowDialog）由 **Scaffold 的 popupHost** 承载：
        // 这组必须写在 Scaffold 的 content 里，否则弹层没有宿主、屏幕上不出现任何东西。
        // popupHost 又是 Scaffold 里最高的一层（最先测量、最后绘制），弹窗照样盖住底栏。
        // backdrop 交给官方玻璃弹窗采样页面记录层，弹窗才不会采样到自己的蒙层。
        CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
            pendingConfirm?.let { pending ->
                ConfirmFlashDialog(
                    pending = pending,
                    verifyAfterFlash = verifyAfterFlash,
                    onConfirm = {
                        pendingConfirm = null
                        viewModel.flashImageToPartition(
                            partition = pending.partition,
                            uri = pending.uri,
                            verifyAfterFlash = verifyAfterFlash,
                        )
                    },
                    onCancel = { pendingConfirm = null },
                )
            }

            if (running) {
                FlashingProgressDialog(step = flashState.step)
            }

            // 检查更新：有新版本 → 版本 + changelog +「下载并安装」/「取消」；下载中 → 确定值进度
            when (val update = updateState) {
                // 有新版本但 release 里没有 .apk 资产：说清原因并给 Releases 页地址，
                // 而不是给一个点不动的「下载并安装」
                is UpdateUiState.Available -> if (update.release.apkUrl == null) {
                    UpdateMessageDialog(
                        title = stringResource(R.string.update_available_title),
                        message = stringResource(R.string.update_no_apk) + "\n" + update.release.pageUrl,
                        onDismiss = { updateState = UpdateUiState.Idle },
                    )
                } else {
                    UpdateNotesDialog(
                        release = update.release,
                        onDismiss = { updateState = UpdateUiState.Idle },
                        onDownload = { startUpdateDownload(update.release) },
                    )
                }
                is UpdateUiState.Downloading -> UpdateProgressDialog(
                    release = update.release,
                    progress = update.progress,
                    onCancel = {
                        ApkUpdater.cancel()
                        updateState = UpdateUiState.Idle
                    },
                )
                else -> Unit
            }

            if (updateMessageTitleRes != 0) {
                UpdateMessageDialog(
                    title = stringResource(updateMessageTitleRes),
                    message = updateMessageBody,
                    onDismiss = { updateMessageTitleRes = 0 },
                )
            }

            // 重启玻璃弹窗（KernelSU 范式）：全屏层级，backdrop 采样主界面内容
            if (showReboot) {
                RebootDialog(
                    onDismiss = { showReboot = false },
                    onReboot = { reason -> viewModel.rebootTo(reason) },
                )
            }

            // ROM 查询页的小米账号登录弹窗：由 Scaffold 的 popupHost 承载，与 ConfirmFlashDialog /
            // RebootDialog 同一层级，盖得住底栏与功能页覆盖层。
            if (romLoginUi.showDialog) {
                RomLoginDialog(
                    login = romLoginUi,
                    onDismiss = { romQueryViewModel.dismissLoginDialog() },
                    onAccountChange = { romQueryViewModel.updateLoginAccount(it) },
                    onPasswordChange = { romQueryViewModel.updateLoginPassword(it) },
                    onGlobalChange = { romQueryViewModel.updateLoginGlobal(it) },
                    onSavePasswordChange = { romQueryViewModel.updateLoginSavePassword(it) },
                    onSubmit = { romQueryViewModel.submitLogin() },
                    onSelectTwoFactor = { romQueryViewModel.selectTwoFactor(it) },
                    onTicketChange = { romQueryViewModel.updateTicket(it) },
                    onSubmitTicket = { romQueryViewModel.submitTicket() },
                    // 两步验证阶段「返回账号密码」：只切阶段，不清已输入的账号密码
                    onBackToCredentials = { romQueryViewModel.backToCredentials() },
                )
            }
        }
    }
    }


    // 覆盖页（关于 / USB 线刷）：HyperChanger 页面导航转场（滑动 + 淡入淡出 + 缩放），
    // 叠加同样的动量预测性返回手势变换。
    OverlayPage(
        visible = showAbout,
        onDismiss = { showAbout = false },
        predictiveBackEnabled = settings.predictiveBackEnabled,
        predictiveBackMaxProgress = predictiveBackMaxProgress,
    ) {
        AboutScreen(onBack = { showAbout = false })
    }

}

/**
 * 主界面的「背景宿主」：有自定义背景时铺「图 + 主题色 scrim」，否则就是原来那层纯色。
 *
 * **只负责画背景**，不再往内容子树里塞一份改过的配色。
 *
 * 以前的写法是 `MiuixTheme(colors = baseScheme.copy(background = alpha 0, surface = 0.88))`，
 * 把内容子树的 Colors 换掉来实现「页面透出背景」。副作用有两个（用户反馈的就是这两条）：
 *
 *  1. miuix 的 Colors 重载不携带 ColorSchemeMode，于是 `MiuixTheme.isDynamicColor`
 *     （动态取色判定）退回静态调色板 —— HomeScreen 的状态卡不再跟 Monet 的
 *     secondaryContainer / errorContainer 走，动态取色等于失效；
 *  2. surface 被压到 0.88，玻璃卡片 / 底栏的主色整体变暗，柔光玻璃材质看起来「脏」。
 *
 * 现在改成只往下传一个布尔信号 [LocalHasCustomBackground]：页面自己决定「那层不透明底要不要画」
 * （见 [com.machrui.devicestool.ui.util.PageScaffold]、
 * [com.machrui.devicestool.ui.util.FeatureWindow] 与本文件里根 Scaffold 的容器色）。
 * 配色一份都不换，动态取色与卡片表面恢复原样；玻璃材质画在内容之上，本来就与背景无关。
 *
 * 关闭自定义背景时 `LocalHasCustomBackground = false`：所有页面照旧画自己的主题色底，
 * 与改动前逐像素一致。
 *
 * @param uri 设置里的背景图 uri；null / 空串 = 不启用
 * @param scrimAlpha 背景遮挡强度（设置里的「背景遮挡强度」，0f..0.95f）
 */
@Composable
internal fun AppBackgroundHost(
    uri: String?,
    scrimAlpha: Float,
    backdrop: LayerBackdrop? = null,
    overBackgroundEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val enabled = !uri.isNullOrBlank()
    AppBackground(
        enabled = enabled,
        uri = uri,
        scrimAlpha = scrimAlpha,
        // 唯一的记录层挂在「背景图 + scrim」上（见 AppBackground）
        backdrop = backdrop,
    ) {
        // 两个 CompositionLocal：
        //  - LocalHasCustomBackground：只传「有没有自定义背景」这一个信号，**不换 Colors**
        //    （配色含 Monet 判定保持 DevicesToolTheme 原样，页面自己把不透明底让开）；
        //  - LocalGlassBackdrop：那份真实记录层，AppCard 与底栏玻璃从这里采样。
        CompositionLocalProvider(
            LocalHasCustomBackground provides enabled,
            LocalGlassBackdrop provides backdrop,
            // 「玻璃叠背景」开关：AppCard（半透明卡面）与底栏都读它；崩溃自愈会把它置 false
            LocalGlassOverBackground provides overBackgroundEnabled,
        ) {
            content()
        }
    }
}

/**
 * 覆盖层没有无缝记录时的进出场。
 *
 * 位移照旧（进入滑入 1/7 幅、退出滑出 1/3 幅，时长 252 / 207ms）——这是设计决定，官方没有对应 token；
 * 淡入淡出与缩放换成官方 [GlassMotion] token（javap 核对 miuix-glass 0.9.5-rc04）：
 *  - fadeIn()  = tween(80ms, LinearEasing)      fadeOut()  = tween(150ms, LinearEasing)
 *  - scaleIn() = spring(dampingRatio 0.6,  stiffness (2π/0.35)² ≈ 322)
 *  - scaleOut()= spring(dampingRatio 0.75, stiffness (2π/0.2)²  ≈ 987)
 * 有无缝记录时这两段都不播——SeamlessPageFrame 已经在做「行 → 页」的连续形变。
 */
private val overlayEnter: EnterTransition =
    slideInHorizontally(
        animationSpec = tween(OverlaySlideInMs, easing = SinOutEasing),
        initialOffsetX = { it / 7 },
    ) + fadeIn(animationSpec = GlassMotion.fadeIn()) + scaleIn(
        animationSpec = GlassMotion.scaleIn(),
        initialScale = .985f,
    )

private val overlayExit: ExitTransition =
    slideOutHorizontally(
        animationSpec = tween(OverlaySlideOutMs, easing = SinOutEasing),
        targetOffsetX = { it / 3 },
    ) + fadeOut(animationSpec = GlassMotion.fadeOut()) + scaleOut(
        animationSpec = GlassMotion.scaleOut(),
        targetScale = .975f,
    )

/**
 * tab 切换的转场：方向感知滑动 + 淡入淡出 + 轻微缩放。
 *
 * 滑动位移与时长保留（1/7 幅、1/3 幅；前进 560 / 460ms、回退 520 / 420ms），曲线换成官方 [SinOutEasing]；
 * 淡入淡出 / 缩放换成官方 [GlassMotion] token（常量见 [overlayEnter] 的注释）。
 *
 * @param forward true 表示切到更靠后的 tab（新页从右侧滑入，旧页向左退出）；
 *   false 表示回退。
 */
private fun tabContentTransform(forward: Boolean): ContentTransform =
    if (forward) {
        (slideInHorizontally(
            animationSpec = tween(TabSlideInMs, easing = SinOutEasing),
            initialOffsetX = { it / 7 },
        ) + fadeIn(animationSpec = GlassMotion.fadeIn()) + scaleIn(
            animationSpec = GlassMotion.scaleIn(),
            initialScale = .985f,
        )) togetherWith (slideOutHorizontally(
            animationSpec = tween(TabSlideOutMs, easing = SinOutEasing),
            targetOffsetX = { -it / 3 },
        ) + fadeOut(animationSpec = GlassMotion.fadeOut()) + scaleOut(
            animationSpec = GlassMotion.scaleOut(),
            targetScale = .975f,
        ))
    } else {
        (slideInHorizontally(
            animationSpec = tween(TabBackSlideInMs, easing = SinOutEasing),
            initialOffsetX = { -it / 3 },
        ) + fadeIn(animationSpec = GlassMotion.fadeIn()) + scaleIn(
            animationSpec = GlassMotion.scaleIn(),
            initialScale = .975f,
        )) togetherWith (slideOutHorizontally(
            animationSpec = tween(TabBackSlideOutMs, easing = SinOutEasing),
            targetOffsetX = { it / 7 },
        ) + fadeOut(animationSpec = GlassMotion.fadeOut()) + scaleOut(
            animationSpec = GlassMotion.scaleOut(),
            targetScale = .985f,
        ))
    }

/**
 * 全屏覆盖页转场（HyperChanger 页面导航范式）：
 * 打开 = 从右滑入（1/7 幅）+ 淡入 + 缩放；关闭 = 反向滑出。
 * 参数与 tab 转场 / OOBE 转场一致，保证全局动效统一。
 *
 * 这里用 [AnimatedVisibility] 而不是 AnimatedContent：后者关闭时目标分支只有空内容，
 * 容器尺寸被动画到 0，退场实际画的是一个空 composable——看起来就是硬切。
 * AnimatedVisibility 在退场期间继续持有原内容，滑出 + 淡出才能真正播完。
 *
 * 返回手势叠加 HyperChanger 的动量预测性返回：手势进行中页面跟手缩放 / 位移 / 收圆角。
 * 注意 handler 的注册位置——覆盖页自己（AboutScreen）内部也有一个 BackHandler，
 * 返回分发按「后注册者优先」，所以手势 handler 必须排在 content 之后注册才能拿到进度。
 */
@Composable
private fun OverlayPage(
    visible: Boolean,
    onDismiss: () -> Unit,
    predictiveBackEnabled: Boolean = true,
    predictiveBackMaxProgress: Float = 1f,
    content: @Composable () -> Unit,
) {
    val backState = remember { MomentumBackState() }
    AnimatedVisibility(
        visible = visible,
        // 与 tab 转场同一套官方 token：位移 / 时长保留（560 / 420ms，曲线换 SinOutEasing），
        // 淡入淡出与缩放交给 GlassMotion。
        enter = slideInHorizontally(
            animationSpec = tween(TabSlideInMs, easing = SinOutEasing),
            initialOffsetX = { it / 7 },
        ) + fadeIn(animationSpec = GlassMotion.fadeIn()) + scaleIn(
            animationSpec = GlassMotion.scaleIn(),
            initialScale = .985f,
        ),
        exit = slideOutHorizontally(
            animationSpec = tween(TabBackSlideOutMs, easing = SinOutEasing),
            targetOffsetX = { it / 7 },
        ) + fadeOut(animationSpec = GlassMotion.fadeOut()) + scaleOut(
            animationSpec = GlassMotion.scaleOut(),
            targetScale = .985f,
        ),
        label = "overlayPage",
    ) {
        Box(Modifier.fillMaxSize().momentumBackTransform(backState)) {
            content()
        }
        // 注册在 content 之后：后注册的返回回调优先级更高，本层才能拿到手势进度。
        MomentumPredictiveBackEffect(
            state = backState,
            enabled = visible && predictiveBackEnabled,
            maxProgress = predictiveBackMaxProgress,
            onBack = onDismiss,
        )
    }
}

/** 分节小标签。 */
@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 4.dp),
    )
}

/** 刷写日志控制台：固定高度、等宽字体，自动跟随最新输出。 */
@Composable
internal fun FlashLog(
    log: String,
    running: Boolean,
    step: FlashStep,
    error: FlashError?,
    onCopyLog: () -> Unit = {},
) {
    val logScrollState = rememberScrollState()
    val context = LocalContext.current

    // 有新输出时自动滚到底部，避免用户手动追日志
    LaunchedEffect(log) {
        if (log.isNotEmpty()) {
            logScrollState.animateScrollTo(logScrollState.maxValue)
        }
    }

    AppCard(modifier = Modifier.nextCard()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            // 运行中：官方「不定长」LinearProgressIndicator 细条，替代原来的小号转圈
            if (running) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    progress = null,
                    height = 3.dp,
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.log_title),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    modifier = Modifier.weight(1f),
                )
                // 复制日志：写入系统剪贴板后由调用方弹 Snackbar 确认
                if (log.isNotBlank()) {
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("flash-log", log))
                            onCopyLog()
                        },
                        minHeight = 26.dp,
                        minWidth = 26.dp,
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                            contentDescription = stringResource(R.string.action_copy_log),
                            modifier = Modifier.size(16.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))

            if (error != null) {
                Text(
                    text = stringResource(error.messageRes()),
                    color = MiuixTheme.colorScheme.error,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
            }

            Text(
                text = if (log.isBlank()) stringResource(R.string.log_empty) else log,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(logScrollState),
            )

            if (step == FlashStep.Done) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.flash_done),
                    color = MiuixTheme.colorScheme.primary,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

/** 将 [FlashError] 映射到本地化文案资源。 */
private fun FlashError.messageRes(): Int = when (this) {
    // 用「说清原因 + 下一步怎么做」的文案，而不是一句「没有 root」
    FlashError.NO_ROOT -> R.string.flash_blocked_no_root
    FlashError.BOOTLOADER_LOCKED -> R.string.flash_blocked_bootloader_locked
    FlashError.IMAGE_OPEN_FAILED -> R.string.error_image_open_failed
    FlashError.FLASH_FAILED -> R.string.error_flash_failed
    FlashError.VERIFY_FAILED -> R.string.error_verify_failed
    FlashError.REBOOT_FAILED -> R.string.error_reboot_failed
}

/**
 * 刷写二次确认对话框。
 *
 * 展示本次刷写的目标分区、镜像与高风险警告；必须点击「确认刷写」才会真正执行。
 * 「取消」、点击对话框外部、按返回键（均由 [OverlayDialog] 的 onDismissRequest 处理）都会放弃本次操作。
 */
@Composable
private fun ConfirmFlashDialog(
    pending: PendingFlash,
    verifyAfterFlash: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AppDialog(
        show = true,
        title = stringResource(R.string.confirm_flash_title),
        onDismissRequest = onCancel,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = stringResource(R.string.section_target),
                    color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                )
                Text(
                    text = pending.partition,
                    color = MiuixTheme.colorScheme.onSurfaceContainer,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = stringResource(R.string.section_image),
                    color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                )
                Text(
                    text = imageLabel(pending.imageInfo, emptyRes = R.string.image_selected),
                    color = MiuixTheme.colorScheme.onSurfaceContainer,
                )
            }
            if (verifyAfterFlash) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = stringResource(R.string.verify_after_flash),
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                    Text(
                        text = "✓",
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.confirm_flash_warning),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.error,
            )

            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(R.string.action_confirm_flash))
                }
            }
        }
    }
}

/** 拼装镜像展示文案（文件名 · 大小）。 */
@Composable
private fun imageLabel(info: ImageInfo?, emptyRes: Int = R.string.image_none): String {
    if (info == null) return stringResource(emptyRes)
    val size = info.readableSize
    return when {
        info.name.isNotEmpty() && size != null -> "${info.name} · $size"
        info.name.isNotEmpty() -> info.name
        size != null -> size
        else -> stringResource(R.string.image_selected)
    }
}


/** 刷写/校验进行中的进度对话框（不可关闭）。 */
@Composable
private fun FlashingProgressDialog(step: FlashStep) {
    val verifying = step == FlashStep.Verifying
    AppDialog(
        show = true,
        title = stringResource(
            if (verifying) R.string.flash_verifying_title else R.string.flash_running_title,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // FlashUiState 只有阶段（step）没有百分比，因此用官方的「不定长」重载：
            // LinearProgressIndicator(progress = null, ...)
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                progress = null,
                height = 4.dp,
            )
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(
                    if (verifying) R.string.flash_verifying_desc else R.string.flash_running_desc,
                ),
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

/**
 * 底部导航栏：OS4 用 miuix-glass 的玻璃胶囊导航栏，OS3 用 miuix 标准 [NavigationBar]。
 *
 * 玻璃胶囊不铺满整行，而是按「每标签 84dp + 两侧 8dp」定宽后居中——
 * 铺满时每个标签会被拉宽，和 MIUIX 示例里的手感不同。
 */
@Composable
private fun BottomNavBar(
    items: List<NavEntry>,
    selectedIndex: Int,
    backdrop: LayerBackdrop?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** false = 覆盖层打开：OS4 走官方 navShowHide 动画隐藏，OS3 直接不组合（改动前的行为）。 */
    visible: Boolean = true,
) {
    if (!LocalOs4Ui.current) {
        // OS3 的 NavigationBar 没有 visible 形参：保持改动前的「整块摘掉」。
        if (!visible) return
        NavigationBar(modifier = modifier) {
            items.forEachIndexed { index, entry ->
                NavigationBarItem(
                    selected = selectedIndex == index,
                    onClick = { onSelect(index) },
                    icon = entry.icon,
                    label = stringResource(entry.label),
                )
            }
        }
        return
    }
    val labels = items.map { stringResource(it.label) }
    val glassItems = remember(items, labels) {
        items.mapIndexed { index, entry ->
            GlassNavigationItem(icon = entry.icon, label = labels[index])
        }
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        GlassNavigationBar(
            items = glassItems,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            backdrop = backdrop,
            modifier = Modifier.width((items.size * 84).dp + 16.dp),
            style = GlassDefaults.style(isInDarkTheme()),
            // 官方显隐：内部用 GlassMotion.navShowHide() 弹簧驱动 showScale（javap 核对）。
            visible = visible,
        )
    }
}




