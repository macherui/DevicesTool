package com.machrui.devicestool.ui.screen

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.machrui.devicestool.R
import com.machrui.devicestool.adbwireless.PairingPromptState
import com.machrui.devicestool.adbwireless.WirelessAdbChannelBlock
import com.machrui.devicestool.adbwireless.WirelessAdbEndpoint
import com.machrui.devicestool.adbwireless.WirelessAdbProcessHost
import com.machrui.devicestool.adbwireless.WirelessAdbSession
import com.machrui.devicestool.adbwireless.WirelessAdbState
import com.machrui.devicestool.adbwireless.WirelessPairingService
import com.machrui.devicestool.adbwireless.WirelessTempRootFactory
import com.machrui.devicestool.adbwireless.isConnected
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.temproot.AndroidDeviceFacts
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ExecutionChannel
import com.machrui.devicestool.temproot.ModeBlocker
import com.machrui.devicestool.temproot.ModeInputs
import com.machrui.devicestool.temproot.PrerequisiteCheck
import com.machrui.devicestool.temproot.PrerequisiteKind
import com.machrui.devicestool.temproot.ShizukuBridge
import com.machrui.devicestool.temproot.ShizukuStatus
import com.machrui.devicestool.temproot.TempRootChainSource
import com.machrui.devicestool.temproot.TempRootChannelDecision
import com.machrui.devicestool.temproot.TempRootChannelFactory
import com.machrui.devicestool.temproot.TempRootChannelPolicy
import com.machrui.devicestool.temproot.TempRootEntry
import com.machrui.devicestool.temproot.TempRootFailureReason
import com.machrui.devicestool.temproot.TempRootImportResult
import com.machrui.devicestool.temproot.TempRootLog
import com.machrui.devicestool.temproot.TempRootMatch
import com.machrui.devicestool.temproot.TempRootMode
import com.machrui.devicestool.temproot.TempRootModes
import com.machrui.devicestool.temproot.TempRootPackImporter
import com.machrui.devicestool.temproot.TempRootPackIssue
import com.machrui.devicestool.temproot.TempRootPackManifest
import com.machrui.devicestool.temproot.TempRootPacks
import com.machrui.devicestool.temproot.TempRootPrefsPackStore
import com.machrui.devicestool.temproot.TempRootPrerequisites
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootReadiness
import com.machrui.devicestool.temproot.TempRootRunner
import com.machrui.devicestool.temproot.TempRootRunnerFactory
import com.machrui.devicestool.temproot.TempRootSession
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.TempRootStream
import com.machrui.devicestool.temproot.TempRootVerdict
import com.machrui.devicestool.temproot.payload.PayloadEntry
import com.machrui.devicestool.temproot.payload.PayloadIndex
import com.machrui.devicestool.temproot.payload.PayloadLibrary
import com.machrui.devicestool.temproot.payload.PayloadLibraryStore
import com.machrui.devicestool.temproot.payload.PayloadMatch
import com.machrui.devicestool.temproot.payload.PayloadMatcher
import com.machrui.devicestool.temproot.payload.PayloadPackFormat
import com.machrui.devicestool.temproot.payload.PayloadPackImportResult
import com.machrui.devicestool.temproot.payload.PayloadChannels
import com.machrui.devicestool.temproot.payload.PayloadLaunch
import com.machrui.devicestool.ui.component.InfoRow
import com.machrui.devicestool.ui.component.SettingsText
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.LocalAppDialogDismiss
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「临时 Root」→ **提权工作台**（功能页 8 号，工具组）。
 *
 * ## 结构（对齐月虹提权助手的核心 UX）
 *
 * 月虹把「Root 管理器」与「提权模式」放在**同一个工作台**里选，页面只渲染当前模式需要的东西
 * （`assistant/.../ui/ModeSelectionScreen.kt`、`manager/.../ui/features/workbench/PrivilegeWorkbenchScreen.kt`）。
 * 本页照这个结构做：
 *
 * ```
 * 风险卡（可折叠）
 * 提权模式：[已 root] [无线调试] [Shizuku] [外部载荷包]      ← 不可用的模式禁用 + 具体原因
 * 当前模式的卡：前置条件检查 → 设备/链路匹配 → 操作按钮 → 日志
 * ```
 *
 * 四个模式与执行身份一一对应（见 [TempRootMode]）：
 *  - **已 root**：`su -c`（uid 0），跑链路包；
 *  - **无线调试**：adb over TLS（uid 2000），Android 11+，跑链路包；
 *  - **Shizuku**：binder 借 shell 域，跑链路包；
 *  - **外部载荷包**：导入的 `.so` 载荷，靠 root / Shizuku 身份执行（见 [PayloadLaunch]）。
 *
 * ## 三道门禁（一条都没少）
 *
 *  1. **profile 匹配**：模式卡里的「兼容性」一栏，不匹配就禁用按钮并写清原因；
 *  2. **二次确认**：官方 [AppDialog] 列出风险与后果；
 *  3. **运行前复核**：[TempRootRunner.execute] / [PayloadExecutor][com.machrui.devicestool.temproot.payload.PayloadExecutor]
 *     开头都会重跑一遍事实核对（内核 / 机型 / 包 sha256 / 载荷 sha256）。
 *
 * ## 三条硬约束
 *
 *  1. **绝不自动运行**：进页面只读设备事实 + 做匹配（纯读），不执行任何二进制；
 *  2. **失败不接刷写**：本页与刷写流程完全解耦；
 *  3. **不采集、不上传**：只读 uname / build id / 机型 / 平台 + 执行输出，全部留在本机。
 *
 * ## 载荷：不内置、不复制
 *
 * 载荷库只扫描用户导入的 `.dtpack`（`filesDir/temproot/payloads/`）。APK 里**没有**任何
 * 第三方提权二进制，也没有从月虹仓库复制过一行代码（许可证限制见 SECURITY.md）。
 *
 * @param onBack 关闭本页
 * @param bottomPadding 底栏留白（由 MainScreen 下发）
 * @param onMessage Snackbar 提示
 * @param factsOverride 单测 / 截图注入的设备事实
 * @param runnerOverride 单测注入的执行器
 * @param packsOverride 单测 / 截图注入的链路包清单
 * @param payloadsOverride 单测 / 截图注入的载荷索引
 * @param initialMode 初始模式（单测 / 截图固定用；null = 按可用性自动选）
 * @param sdkIntOverride 单测注入的系统 API 级别
 */
@Composable
fun TempRootScreen(
    onBack: () -> Unit = {},
    bottomPadding: Dp = 0.dp,
    onMessage: (String) -> Unit = {},
    factsOverride: DeviceFacts? = null,
    runnerOverride: TempRootRunner? = null,
    packsOverride: List<TempRootPackManifest>? = null,
    payloadsOverride: PayloadIndex? = null,
    initialMode: TempRootMode? = null,
    sdkIntOverride: Int? = null,
) {
    val context = LocalContext.current
    val facts = factsOverride ?: remember { AndroidDeviceFacts.read() }
    val match = remember(facts) { TempRootProfiles.match(facts) }
    val sdkInt = sdkIntOverride ?: Build.VERSION.SDK_INT

    val session = remember { TempRootSession() }
    var state by remember { mutableStateOf<TempRootState>(TempRootState.Idle) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmVisible by remember { mutableStateOf(false) }
    var payloadConfirmVisible by remember { mutableStateOf(false) }
    var packNotice by remember { mutableStateOf<String?>(null) }
    var payloadNotice by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<TempRootChainSource?>(null) }
    var riskExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // ———— 执行身份 ————
    fun readShizukuStatus(): ShizukuStatus = ShizukuBridge.status(
        context = context,
        binderAvailable = ShizukuBridge.isBinderAvailable(),
        permissionGranted = ShizukuBridge.hasPermission(),
    )

    var shizukuStatus by remember { mutableStateOf<ShizukuStatus>(ShizukuStatus.NotInstalled) }
    var allowInApp by remember { mutableStateOf(false) }
    var rootAvailable by remember { mutableStateOf(false) }

    fun refreshIdentity() {
        scope.launch {
            val probe = withContext(Dispatchers.IO) {
                readShizukuStatus() to TempRootVerdict.isRoot(AndroidDeviceFacts.suId())
            }
            shizukuStatus = probe.first
            rootAvailable = probe.second
        }
    }
    LaunchedEffect(Unit) { refreshIdentity() }

    // ———— 链路包清单 ————
    val packStore = remember {
        TempRootPacks(
            TempRootPrefsPackStore(
                context.getSharedPreferences(PACKS_PREFS, Context.MODE_PRIVATE),
            ),
        )
    }
    val importer = remember { TempRootPackImporter(context, packStore, TempRootRunnerFactory.packRoot(context)) }
    var packs by remember { mutableStateOf(packsOverride ?: packStore.list()) }

    // ———— 载荷库（v2.9）————
    val payloadStore = remember { PayloadLibraryStore(context) }
    var payloadIndex by remember { mutableStateOf(payloadsOverride ?: PayloadLibrary.empty()) }
    var selectedPayloadId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(payloadStore) {
        if (payloadsOverride == null) {
            payloadIndex = withContext(Dispatchers.IO) { payloadStore.scan() }
        }
    }
    val payloadMatch = remember(payloadIndex, facts) { PayloadMatcher.match(payloadIndex, facts) }
    val selectedPayload = remember(selectedPayloadId, payloadMatch, payloadIndex) {
        selectedPayloadId?.let { payloadIndex.find(it) } ?: payloadMatch.entryOrNull
    }

    // ———— 日志 ————
    val logChannel = remember { Channel<String>(Channel.UNLIMITED) }
    LaunchedEffect(logChannel) {
        for (line in logChannel) {
            logLines = TempRootLog.append(logLines, line)
            AppLog.info(TempRootLog.TAG, line)
        }
    }

    fun push(line: String) {
        logChannel.trySend(line)
    }

    fun copyText(text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("temproot", text))
        onMessage(context.getString(R.string.temproot_copied))
    }

    // ———— 无线调试（会话只在进程内；配对码不落盘）————
    val wireless = remember { WirelessAdbSession(context) }
    var wirelessState by remember { mutableStateOf<WirelessAdbState>(WirelessAdbState.NotPaired) }
    var pairingPrompt by remember { mutableStateOf<PairingPromptState>(PairingPromptState.Idle) }
    var codeDialogVisible by remember { mutableStateOf(false) }
    var notificationsEnabled by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    LaunchedEffect(wireless) {
        wireless.logSink = { line -> push(line) }
        wireless.state.collect { wirelessState = it }
    }
    LaunchedEffect(Unit) {
        WirelessPairingService.prompt.collect { prompt ->
            pairingPrompt = prompt
            if (prompt !is PairingPromptState.AwaitingCode) codeDialogVisible = false
        }
    }
    DisposableEffect(Unit) {
        onDispose { wireless.logSink = null }
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationsEnabled = granted }
    LaunchedEffect(Unit) { WirelessPairingService.ensureChannel(context) }

    fun requestPairing(address: String) {
        val endpoint = WirelessAdbEndpoint.parse(address).getOrElse { error ->
            onMessage(error.message.orEmpty())
            return
        }
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        WirelessPairingService.start(context, endpoint.port)
        push(
            TempRootLog.line(
                TempRootStream.App,
                "已发配对通知（端口 " + endpoint.port + "）：浮层别关，点通知回来填 6 位配对码",
            ),
        )
    }

    fun submitPairingCode(code: String) {
        val port = when (val current = pairingPrompt) {
            is PairingPromptState.AwaitingCode -> current.port
            is PairingPromptState.Pairing -> current.port
            else -> null
        }
        codeDialogVisible = false
        if (port == null) {
            WirelessPairingService.cancel(context)
            return
        }
        WirelessPairingService.markCodeSubmitted(context)
        scope.launch {
            val result = wireless.pair(WirelessAdbEndpoint.loopback(port).authority, code)
            when (result) {
                is WirelessAdbState.Paired -> WirelessPairingService.finish(context, ok = true)
                is WirelessAdbState.Failed ->
                    WirelessPairingService.finish(context, ok = false, detail = result.detail)

                else -> WirelessPairingService.finish(context, ok = false, detail = "")
            }
        }
    }

    fun cancelPairing() {
        codeDialogVisible = false
        WirelessPairingService.cancel(context)
    }

    DisposableEffect(Unit) {
        val offPermission = ShizukuBridge.observePermission { _, _ -> refreshIdentity() }
        val offBinder = ShizukuBridge.observeBinder { refreshIdentity() }
        onDispose {
            offPermission()
            offBinder()
        }
    }

    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        if (lifecycleOwner == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshIdentity()
                notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                if (pairingPrompt is PairingPromptState.AwaitingCode) codeDialogVisible = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestShizuku() {
        if (!ShizukuBridge.requestPermission()) {
            onMessage(context.getString(R.string.temproot_shizuku_start_hint))
            refreshIdentity()
        }
    }

    fun openShizuku() {
        val launch = context.packageManager.getLaunchIntentForPackage(ShizukuBridge.MANAGER_PACKAGE)
        if (launch != null) {
            if (context !is Activity) launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(launch) }.isSuccess) return
        }
        val store = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=" + ShizukuBridge.MANAGER_PACKAGE),
        )
        if (context !is Activity) store.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(store) }.isSuccess) return
        onMessage(
            context.getString(
                if (ShizukuBridge.isInstalled(context)) {
                    R.string.temproot_shizuku_start_hint
                } else {
                    R.string.temproot_shizuku_install_hint
                },
            ),
        )
    }

    /** 当前生效的链路来源。 */
    fun effectiveSource(): TempRootChainSource? {
        val entry = match.entryOrNull ?: return null
        val chosen = selected
        if (chosen != null && chosen.fits(entry)) return chosen
        return (TempRootPacks.readiness(entry, packs) as? TempRootReadiness.Ready)?.source
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            push(TempRootLog.line(TempRootStream.App, "==== 导入链路包 ===="))
            val result = withContext(Dispatchers.IO) { importer.import(uri) }
            when (result) {
                is TempRootImportResult.Ok -> {
                    packs = packStore.list()
                    packNotice = null
                    push(
                        TempRootLog.line(
                            TempRootStream.App,
                            "已导入 " + result.manifest.family + "（" + result.manifest.displayName + "）" +
                                " · exploit sha256=" + result.manifest.sha256.take(12),
                        ),
                    )
                    onMessage(context.getString(R.string.temproot_pack_import_ok))
                }

                is TempRootImportResult.Rejected -> {
                    val detail = context.getString(packIssueText(result.issue)) +
                        "（" + result.issue.name + "）" +
                        (if (result.detail.isNotBlank()) " · " + result.detail else "")
                    packNotice = detail
                    push(TempRootLog.line(TempRootStream.App, "导入失败：" + detail))
                }
            }
        }
    }

    fun deletePack(family: String) {
        scope.launch {
            val removed = withContext(Dispatchers.IO) { importer.delete(family) }
            packs = packStore.list()
            if (selected is TempRootChainSource.Imported &&
                (selected as TempRootChainSource.Imported).manifest.family == family
            ) {
                selected = null
            }
            push(TempRootLog.line(TempRootStream.App, "删除链路包 " + family + "：" + removed))
            onMessage(context.getString(R.string.temproot_pack_delete_ok))
        }
    }

    // ———— 载荷包导入 / 删除（v2.9）————
    val payloadImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            push(TempRootLog.line(TempRootStream.App, "==== 导入载荷包 ===="))
            val result = withContext(Dispatchers.IO) { payloadStore.import(context, uri) }
            when (result) {
                is PayloadPackImportResult.Ok -> {
                    payloadIndex = withContext(Dispatchers.IO) { payloadStore.scan() }
                    payloadNotice = null
                    push(
                        TempRootLog.line(
                            TempRootStream.App,
                            "已导入载荷包 " + result.packId + "（" + result.label + "） · " +
                                result.fileCount + " 个文件 / " + PayloadEntry.formatSize(result.totalBytes),
                        ),
                    )
                    onMessage(context.getString(R.string.temproot_payload_import_ok))
                }

                is PayloadPackImportResult.Rejected -> {
                    val detail = result.issue.label + "（" + result.issue.name + "）" +
                        (if (result.detail.isNotBlank()) " · " + result.detail else "")
                    payloadNotice = detail
                    push(TempRootLog.line(TempRootStream.App, "载荷包被拒绝：" + detail))
                }
            }
        }
    }

    fun deletePayloadPack(packId: String) {
        scope.launch {
            val removed = withContext(Dispatchers.IO) { payloadStore.delete(packId) }
            payloadIndex = withContext(Dispatchers.IO) { payloadStore.scan() }
            if (selectedPayloadId != null && payloadIndex.find(selectedPayloadId!!) == null) {
                selectedPayloadId = null
            }
            push(TempRootLog.line(TempRootStream.App, "删除载荷包 " + packId + "：" + removed))
            onMessage(context.getString(R.string.temproot_payload_delete_ok))
        }
    }

    // ———— 模式 ————
    val modeInputs = ModeInputs(
        rootAvailable = rootAvailable,
        sdkInt = sdkInt,
        shizuku = shizukuStatus,
        payloadCount = payloadIndex.size,
    )
    var mode by remember {
        mutableStateOf(initialMode ?: TempRootModes.defaultMode(modeInputs))
    }
    // 自动选中的模式一旦变得不可用（例如 root 被撤销），就退回到当前可用的第一个
    LaunchedEffect(rootAvailable, shizukuStatus, sdkInt, payloadIndex.size) {
        if (initialMode == null && !TempRootModes.availability(mode, modeInputs).isEnabled) {
            mode = TempRootModes.defaultMode(modeInputs)
        }
    }

    fun startRun() {
        if (state.isBusy) return
        val entry = match.entryOrNull
        val source = effectiveSource()
        scope.launch {
            if (!session.beginCheck()) return@launch
            state = session.state
            push(TempRootLog.line(TempRootStream.App, "==== 检查设备兼容性 ===="))
            if (entry == null) {
                session.fail(TempRootFailureReason.UnsupportedProfile, match.code)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "不支持：" + match.code + "，已拒绝执行"))
                return@launch
            }
            if (source == null) {
                session.fail(TempRootFailureReason.PackMissing, entry.family.id)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "没有可用的链路包：" + entry.family.id + "（请先导入）"))
                return@launch
            }
            val (fresh, freshRoot) = withContext(Dispatchers.IO) {
                readShizukuStatus() to TempRootVerdict.isRoot(AndroidDeviceFacts.suId())
            }
            shizukuStatus = fresh
            rootAvailable = freshRoot
            val decision = TempRootChannelPolicy.decide(
                profileSupported = true,
                shizuku = fresh,
                allowInAppFallback = allowInApp,
                rootAvailable = freshRoot,
            )
            val wirelessHost = if (wirelessState.isConnected) WirelessAdbProcessHost(wireless) else null
            val channel = decision.channelOrNull
            if (wirelessHost == null && (!decision.isAllowed || channel == null)) {
                val rejected = decision as? TempRootChannelDecision.Rejected
                val reason = rejected?.reason ?: TempRootFailureReason.ShizukuUnavailable
                val detail = rejected?.detail.orEmpty()
                session.fail(reason, detail)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "通道不可用：" + detail + "，已拒绝执行"))
                return@launch
            }
            if (!session.beginRun(entry.id)) return@launch
            state = session.state
            push(
                TempRootLog.line(
                    TempRootStream.App,
                    "==== 开始执行 " + entry.id + "（" + source.display + "） · 模式=" + mode.logTag +
                        " · 通道=" + (if (wirelessHost != null) "无线调试" else channel!!.logTag) + " ====",
                ),
            )
            val outcome = withContext(Dispatchers.IO) {
                val runner = runnerOverride
                    ?: wirelessHost?.let { WirelessTempRootFactory.create(context, it) }
                    ?: TempRootChannelFactory.create(context, channel!!)
                runner.execute(entry, source) { stream, text -> push(TempRootLog.line(stream, text)) }
            }
            when (outcome) {
                is TempRootState.Succeeded -> session.succeed(outcome.rootIdLine)
                is TempRootState.Failed -> session.fail(outcome.reason, outcome.detail)
                else -> Unit
            }
            state = session.state
            val tail = when (val current = state) {
                is TempRootState.Succeeded -> "成功：uid=0（临时 root，重启失效）"
                is TempRootState.Failed -> "失败：" + current.reason.name
                else -> "结束"
            }
            push(TempRootLog.line(TempRootStream.App, "==== 结束 · " + tail + " ===="))
        }
    }

    /** 载荷执行（v2.9）：只认 root / Shizuku 身份。 */
    fun startPayloadRun() {
        if (state.isBusy) return
        val entry = selectedPayload ?: return
        val channel = when {
            rootAvailable -> ExecutionChannel.Root
            shizukuStatus.isAuthorized -> ExecutionChannel.Shizuku
            else -> null
        }
        scope.launch {
            if (!session.beginCheck()) return@launch
            state = session.state
            push(TempRootLog.line(TempRootStream.App, "==== 检查载荷 ===="))
            if (channel == null || !PayloadChannels.supports(channel)) {
                session.fail(TempRootFailureReason.RootUnavailable, "载荷需要 root 或 Shizuku 身份")
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "没有可用的执行身份：载荷需要 root 或 Shizuku"))
                return@launch
            }
            val bytes = withContext(Dispatchers.IO) { payloadStore.read(entry) }
            if (bytes == null) {
                session.fail(TempRootFailureReason.MissingAsset, entry.source.fileName)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "读不到载荷文件：" + entry.source.fileName))
                return@launch
            }
            if (!session.beginRun(entry.id)) return@launch
            state = session.state
            val stageDir = withContext(Dispatchers.IO) {
                PayloadLibraryStore.stageDir(context, entry.id).also { it.mkdirs() }
            }
            val outcome = withContext(Dispatchers.IO) {
                PayloadChannels.executor(channel) { AndroidDeviceFacts.suId() }
                    .execute(entry, bytes, stageDir) { stream, text -> push(TempRootLog.line(stream, text)) }
            }
            when (outcome) {
                is TempRootState.Succeeded -> session.succeed(outcome.rootIdLine)
                is TempRootState.Failed -> session.fail(outcome.reason, outcome.detail)
                else -> Unit
            }
            state = session.state
            val tail = when (val current = state) {
                is TempRootState.Succeeded -> "成功：uid=0（临时 root，重启失效）"
                is TempRootState.Failed -> "失败：" + current.reason.name
                else -> "结束"
            }
            push(TempRootLog.line(TempRootStream.App, "==== 结束 · " + tail + " ===="))
        }
    }

    TempRootPage(
        facts = facts,
        match = match,
        state = state,
        logLines = logLines,
        confirmVisible = confirmVisible,
        onStartClick = { if (!state.isBusy) confirmVisible = true },
        onConfirmStart = {
            confirmVisible = false
            startRun()
        },
        onDismissConfirm = { confirmVisible = false },
        onCopyLog = { copyText(TempRootLog.toText(logLines)) },
        onBack = onBack,
        bottomPadding = bottomPadding,
        packs = packs,
        selected = effectiveSource(),
        packNotice = packNotice,
        onImportClick = {
            packNotice = null
            runCatching {
                importPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            }
        },
        onSelectSource = { source -> selected = source },
        onDeletePack = { family -> deletePack(family) },
        shizukuStatus = shizukuStatus,
        allowInAppFallback = allowInApp,
        onAllowInAppFallbackChange = { allowInApp = it },
        onRequestShizukuPermission = { requestShizuku() },
        onOpenShizuku = { openShizuku() },
        onRefreshShizuku = { refreshIdentity() },
        rootAvailable = rootAvailable,
        wirelessState = wirelessState,
        pairingPrompt = pairingPrompt,
        notificationsEnabled = notificationsEnabled,
        codeDialogVisible = codeDialogVisible,
        onWirelessRequestPairing = { address -> requestPairing(address) },
        onSubmitPairingCode = { code -> submitPairingCode(code) },
        onCancelPairing = { cancelPairing() },
        onOpenCodeDialog = { codeDialogVisible = true },
        onDismissCodeDialog = { codeDialogVisible = false },
        onWirelessConnect = { address -> scope.launch { wireless.connect(address) } },
        onWirelessDisconnect = { wireless.disconnect() },
        mode = mode,
        onModeChange = { next -> mode = next },
        sdkInt = sdkInt,
        payloadIndex = payloadIndex,
        payloadMatch = payloadMatch,
        selectedPayload = selectedPayload,
        onSelectPayload = { id -> selectedPayloadId = id },
        onImportPayloadClick = {
            payloadNotice = null
            runCatching {
                payloadImportPicker.launch(
                    arrayOf("application/zip", "application/octet-stream", "*/*"),
                )
            }
        },
        onDeletePayloadPack = { packId -> deletePayloadPack(packId) },
        payloadNotice = payloadNotice,
        payloadConfirmVisible = payloadConfirmVisible,
        onRunPayloadClick = { if (!state.isBusy) payloadConfirmVisible = true },
        onConfirmRunPayload = {
            payloadConfirmVisible = false
            startPayloadRun()
        },
        onDismissPayloadConfirm = { payloadConfirmVisible = false },
        riskExpanded = riskExpanded,
        onToggleRisk = { riskExpanded = !riskExpanded },
        payloadPackIds = remember(payloadIndex) {
            payloadIndex.entries
                .filter { it.source.kind == com.machrui.devicestool.temproot.payload.PayloadSourceKind.ImportedPack }
                .map { it.source.label }
                .distinct()
        },
    )
}

/** SharedPreferences 文件名（链路包清单）。 */
private const val PACKS_PREFS: String = "temproot_packs"

/** 「执行通道」区块的测试标记（截图用例按它裁图，别改字符串）。 */
internal const val CHANNEL_CARD_TAG: String = "temproot-channel-card"

/** 模式选择卡的测试标记（v2.9）。 */
internal const val MODE_CARD_TAG: String = "temproot-mode-card"

/** 载荷库卡的测试标记（v2.9）。 */
internal const val PAYLOAD_CARD_TAG: String = "temproot-payload-card"

/** 用户选的来源是否适用于当前命中的 entry。 */
private fun TempRootChainSource.fits(entry: TempRootEntry): Boolean = when (this) {
    TempRootChainSource.Builtin -> entry.isBuiltin
    is TempRootChainSource.Imported -> manifest.family == entry.family.id
}

/**
 * 工作台本体（**纯展示**：所有输入都由参数给，方便截图 / 单测固定状态）。
 *
 * 生产入口用 [TempRootScreen]；单测 / 截图用这个（不需要真机、也不会执行任何东西）。
 */
@Composable
fun TempRootPage(
    facts: DeviceFacts,
    match: TempRootMatch,
    state: TempRootState,
    logLines: List<String>,
    confirmVisible: Boolean,
    onStartClick: () -> Unit,
    onConfirmStart: () -> Unit,
    onDismissConfirm: () -> Unit,
    onCopyLog: () -> Unit,
    onBack: () -> Unit = {},
    bottomPadding: Dp = 0.dp,
    packs: List<TempRootPackManifest> = emptyList(),
    selected: TempRootChainSource? = null,
    packNotice: String? = null,
    onImportClick: () -> Unit = {},
    onSelectSource: (TempRootChainSource) -> Unit = {},
    onDeletePack: (String) -> Unit = {},
    shizukuStatus: ShizukuStatus = ShizukuStatus.NotInstalled,
    allowInAppFallback: Boolean = false,
    onAllowInAppFallbackChange: (Boolean) -> Unit = {},
    onRequestShizukuPermission: () -> Unit = {},
    onOpenShizuku: () -> Unit = {},
    onRefreshShizuku: () -> Unit = {},
    rootAvailable: Boolean = false,
    wirelessState: WirelessAdbState = WirelessAdbState.NotPaired,
    pairingPrompt: PairingPromptState = PairingPromptState.Idle,
    notificationsEnabled: Boolean = true,
    codeDialogVisible: Boolean = false,
    onWirelessRequestPairing: (String) -> Unit = {},
    onSubmitPairingCode: (String) -> Unit = {},
    onCancelPairing: () -> Unit = {},
    onOpenCodeDialog: () -> Unit = {},
    onDismissCodeDialog: () -> Unit = {},
    onWirelessConnect: (String) -> Unit = {},
    onWirelessDisconnect: () -> Unit = {},
    // ———— v2.9（未发布）：工作台 ————
    mode: TempRootMode = TempRootMode.Root,
    onModeChange: (TempRootMode) -> Unit = {},
    sdkInt: Int = 0,
    payloadIndex: PayloadIndex = PayloadLibrary.empty(),
    payloadMatch: PayloadMatch = PayloadMatch.NoPayload,
    selectedPayload: PayloadEntry? = null,
    onSelectPayload: (String) -> Unit = {},
    onImportPayloadClick: () -> Unit = {},
    onDeletePayloadPack: (String) -> Unit = {},
    payloadNotice: String? = null,
    payloadPackIds: List<String> = emptyList(),
    payloadConfirmVisible: Boolean = false,
    onRunPayloadClick: () -> Unit = {},
    onConfirmRunPayload: () -> Unit = {},
    onDismissPayloadConfirm: () -> Unit = {},
    riskExpanded: Boolean = false,
    onToggleRisk: () -> Unit = {},
) {
    val entry = match.entryOrNull
    val readiness = entry?.let { TempRootPacks.readiness(it, packs) }
    val canRun = readiness is TempRootReadiness.Ready
    val gate = TempRootChannelPolicy.decide(
        profileSupported = entry != null,
        shizuku = shizukuStatus,
        allowInAppFallback = allowInAppFallback,
        rootAvailable = rootAvailable,
    )
    val inputs = ModeInputs(
        rootAvailable = rootAvailable,
        sdkInt = sdkInt,
        shizuku = shizukuStatus,
        payloadCount = payloadIndex.size,
    )
    val availability = TempRootModes.availability(mode, inputs)
    val prereqChecks = TempRootPrerequisites.checks(mode, facts, inputs, payloadMatch)
    val logScroll = rememberScrollState()
    LaunchedEffect(logLines.size) {
        if (logLines.isNotEmpty()) logScroll.animateScrollTo(logScroll.maxValue)
    }

    PageScaffold(
        title = stringResource(R.string.temproot_title),
        subtitle = stringResource(R.string.temproot_subtitle),
        extraBottomPadding = bottomPadding,
        onBack = onBack,
    ) {
        pageColumn {
            // ———— 1. 风险卡（置顶、可折叠）————
            RiskCard(expanded = riskExpanded, onToggle = onToggleRisk)

            // ———— 2. 模式选择（工作台的核心 UX：同一处选模式，页面只显示它的控件）————
            SmallTitle(text = stringResource(R.string.temproot_mode_section))
            AppCard(modifier = Modifier.nextCard().testTag(MODE_CARD_TAG)) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.temproot_mode_switch_hint),
                        style = SettingsText.summary(),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(8.dp))
                    // 卡片式选择器（不是页签）：四个模式并排做页签时，英文标签会被截成
                    // 「Wirele…」「Paylo…」；改成竖排卡片后名称能写全，而且每张卡直接带
                    // 「可用性 + 不可用的具体原因」，选择与判定在同一处（月虹的工作台也是这个路子）。
                    TempRootModes.all(inputs).forEach { item ->
                        ModeCardRow(
                            availability = item,
                            selected = item.mode == mode,
                            onSelect = { onModeChange(item.mode) },
                        )
                    }
                }
            }

            // ———— 3. 当前模式的卡：前置条件 → 匹配 → 通道 → 操作 ————
            if (mode.isPayloadMode) {
                PayloadModeSection(
                    facts = facts,
                    inputs = inputs,
                    checks = prereqChecks,
                    availability = availability,
                    payloadIndex = payloadIndex,
                    payloadMatch = payloadMatch,
                    selectedPayload = selectedPayload,
                    payloadPackIds = payloadPackIds,
                    payloadNotice = payloadNotice,
                    state = state,
                    rootAvailable = rootAvailable,
                    shizukuStatus = shizukuStatus,
                    onSelectPayload = onSelectPayload,
                    onImportClick = onImportPayloadClick,
                    onDeletePayloadPack = onDeletePayloadPack,
                    onRunClick = onRunPayloadClick,
                    runEnabled = availability.isEnabled && selectedPayload != null &&
                        !state.isBusy && (rootAvailable || shizukuStatus.isAuthorized),
                )
            } else {
                ChainModeSection(
                    mode = mode,
                    facts = facts,
                    match = match,
                    entry = entry,
                    readiness = readiness,
                    canRun = canRun,
                    gate = gate,
                    state = state,
                    checks = prereqChecks,
                    availability = availability,
                    packs = packs,
                    selected = selected,
                    packNotice = packNotice,
                    shizukuStatus = shizukuStatus,
                    allowInAppFallback = allowInAppFallback,
                    rootAvailable = rootAvailable,
                    wirelessState = wirelessState,
                    pairingPrompt = pairingPrompt,
                    notificationsEnabled = notificationsEnabled,
                    codeDialogVisible = codeDialogVisible,
                    onStartClick = onStartClick,
                    onImportClick = onImportClick,
                    onSelectSource = onSelectSource,
                    onDeletePack = onDeletePack,
                    onAllowInAppFallbackChange = onAllowInAppFallbackChange,
                    onRequestShizukuPermission = onRequestShizukuPermission,
                    onOpenShizuku = onOpenShizuku,
                    onRefreshShizuku = onRefreshShizuku,
                    onWirelessRequestPairing = onWirelessRequestPairing,
                    onSubmitPairingCode = onSubmitPairingCode,
                    onCancelPairing = onCancelPairing,
                    onOpenCodeDialog = onOpenCodeDialog,
                    onDismissCodeDialog = onDismissCodeDialog,
                    onWirelessConnect = onWirelessConnect,
                    onWirelessDisconnect = onWirelessDisconnect,
                )
            }

            // ———— 4. 日志（当前模式的一张卡）————
            LogCard(logLines = logLines, scroll = logScroll, onCopyLog = onCopyLog)

            // ———— 5. 说明（只对链路包模式有意义）————
            if (!mode.isPayloadMode) {
                AppCard(modifier = Modifier.nextCard()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.temproot_shell_note_title),
                            style = SettingsText.title(),
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.temproot_shell_note),
                            style = SettingsText.summary(),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    // ———— 二次确认（链路）————
    ConfirmDialog(
        show = confirmVisible,
        title = stringResource(R.string.temproot_confirm_title),
        summary = stringResource(R.string.temproot_confirm_summary),
        risks = listOf(
            R.string.temproot_confirm_risk_1,
            R.string.temproot_confirm_risk_2,
            R.string.temproot_confirm_risk_3,
            R.string.temproot_confirm_risk_4,
            R.string.temproot_confirm_risk_5,
        ),
        onConfirm = onConfirmStart,
        onDismiss = onDismissConfirm,
    )

    // ———— 二次确认（外部载荷）————
    ConfirmDialog(
        show = payloadConfirmVisible,
        title = stringResource(R.string.temproot_confirm_payload_title),
        summary = stringResource(R.string.temproot_confirm_payload_summary),
        risks = listOf(
            R.string.temproot_confirm_payload_risk_1,
            R.string.temproot_confirm_payload_risk_2,
            R.string.temproot_confirm_payload_risk_3,
        ),
        onConfirm = onConfirmRunPayload,
        onDismiss = onDismissPayloadConfirm,
    )
}

/** 风险卡：标题常驻，详情可折叠（合规说明也在里面）。 */
@Composable
private fun RiskCard(expanded: Boolean, onToggle: () -> Unit) {
    Card(
        modifier = Modifier.firstCard(),
        colors = CardDefaults.defaultColors(
            color = MiuixTheme.colorScheme.errorContainer,
            contentColor = MiuixTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggle() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.temproot_risk_title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(
                        if (expanded) R.string.temproot_risk_collapse else R.string.temproot_risk_expand,
                    ),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(6.dp))
            if (expanded) {
                Text(
                    text = stringResource(R.string.temproot_risk_body),
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.temproot_compliance),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                )
            } else {
                Text(
                    text = stringResource(R.string.temproot_risk_summary_short),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

/** 前置条件检查表：内核范围 / 系统版本 / ABI / 页大小 / 需要的东西。 */
@Composable
private fun PrerequisitesBlock(checks: List<PrerequisiteCheck>) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.temproot_prereq_title),
                style = SettingsText.title(),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = stringResource(
                    if (TempRootPrerequisites.allSatisfied(checks)) {
                        R.string.temproot_prereq_ok
                    } else {
                        R.string.temproot_prereq_fail
                    },
                ),
                style = SettingsText.title(),
                color = if (TempRootPrerequisites.allSatisfied(checks)) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.error
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        checks.forEach { check ->
            // 用 InfoRow（标签一行、取值一行）而不是并排两列：内核串很长，
            // 并排会把它压成两行并盖住下一条检查。
            InfoRow(
                label = stringResource(prerequisiteLabel(check.kind, check.requirement)) +
                    if (check.satisfied) "" else " · " + stringResource(R.string.temproot_prereq_fail),
                value = check.actual +
                    "   (" + stringResource(R.string.temproot_expected) + ": " + check.requirement + ")",
            )
        }
    }
}

/** 链路包模式（已 root / 无线调试 / Shizuku）的卡：前置条件 → 匹配 → 包 → 通道 → 操作。 */
@Composable
private fun ChainModeSection(
    mode: TempRootMode,
    facts: DeviceFacts,
    match: TempRootMatch,
    entry: TempRootEntry?,
    readiness: TempRootReadiness?,
    canRun: Boolean,
    gate: TempRootChannelDecision,
    state: TempRootState,
    checks: List<PrerequisiteCheck>,
    availability: com.machrui.devicestool.temproot.ModeAvailability,
    packs: List<TempRootPackManifest>,
    selected: TempRootChainSource?,
    packNotice: String?,
    shizukuStatus: ShizukuStatus,
    allowInAppFallback: Boolean,
    rootAvailable: Boolean,
    wirelessState: WirelessAdbState,
    pairingPrompt: PairingPromptState,
    notificationsEnabled: Boolean,
    codeDialogVisible: Boolean,
    onStartClick: () -> Unit,
    onImportClick: () -> Unit,
    onSelectSource: (TempRootChainSource) -> Unit,
    onDeletePack: (String) -> Unit,
    onAllowInAppFallbackChange: (Boolean) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onRefreshShizuku: () -> Unit,
    onWirelessRequestPairing: (String) -> Unit,
    onSubmitPairingCode: (String) -> Unit,
    onCancelPairing: () -> Unit,
    onOpenCodeDialog: () -> Unit,
    onDismissCodeDialog: () -> Unit,
    onWirelessConnect: (String) -> Unit,
    onWirelessDisconnect: () -> Unit,
) {
    AppCard(modifier = Modifier.nextCard()) {
        PrerequisitesBlock(checks)
        Divider()
        // —— 设备事实 ——
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            InfoRow(stringResource(R.string.temproot_label_kernel), facts.kernelRelease.ifBlank { "—" })
            InfoRow(stringResource(R.string.temproot_label_build), facts.buildId.ifBlank { "—" })
            InfoRow(stringResource(R.string.temproot_label_device), facts.productDevice.ifBlank { "—" })
            InfoRow(stringResource(R.string.temproot_label_platform), facts.boardPlatform.ifBlank { "—" })
            InfoRow(
                stringResource(R.string.temproot_label_env),
                "page=" + facts.pageSize + " · abi=" + facts.abi.ifBlank { "—" },
            )
            InfoRow(stringResource(R.string.temproot_label_family), entry?.family?.label ?: stringResource(R.string.temproot_family_none))
            InfoRow(stringResource(R.string.temproot_label_entry), entry?.label ?: "—")
            InfoRow(stringResource(R.string.temproot_label_domain), entry?.domain?.label ?: "—")
        }
        Divider()
        // —— 匹配结论 ——
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.temproot_label_match),
                    style = SettingsText.title(),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(
                        if (entry != null) R.string.temproot_match_supported else R.string.temproot_match_unsupported,
                    ),
                    style = SettingsText.title(),
                    color = if (entry != null) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (entry != null) entry.label else matchReasonText(match),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            matchDetails(match).forEach { line ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = line,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Divider()
        // —— 链路包 ——
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.temproot_pack_hint),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            if (entry != null && entry.isBuiltin) {
                PackRow(
                    title = stringResource(R.string.temproot_pack_builtin_title),
                    meta = stringResource(R.string.temproot_pack_builtin_summary),
                    inUse = selected == TempRootChainSource.Builtin,
                    onUse = { onSelectSource(TempRootChainSource.Builtin) },
                )
            }
            if (packs.isEmpty()) {
                Text(
                    text = stringResource(R.string.temproot_pack_none),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                packs.forEach { manifest ->
                    PackRow(
                        title = manifest.family + " · " + manifest.displayName,
                        meta = packMeta(manifest),
                        inUse = selected == TempRootChainSource.Imported(manifest),
                        missingKsu = manifest.missingKsuFiles,
                        onUse = { onSelectSource(TempRootChainSource.Imported(manifest)) },
                        onDelete = { onDeletePack(manifest.family) },
                        deleteLabel = stringResource(R.string.temproot_pack_delete),
                        useLabel = stringResource(R.string.temproot_pack_use),
                    )
                }
            }
            if (packNotice != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.temproot_pack_rejected) + "：" + packNotice,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onImportClick,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(R.string.temproot_pack_import), fontSize = 14.sp)
            }
        }
        Divider()
        // —— 当前模式的通道 ——
        Column(Modifier.fillMaxWidth().testTag(CHANNEL_CARD_TAG).padding(16.dp)) {
            when (mode) {
                TempRootMode.Root -> RootChannelBlock(
                    rootAvailable = rootAvailable,
                    shizukuStatus = shizukuStatus,
                    onRequestShizukuPermission = onRequestShizukuPermission,
                )

                TempRootMode.Shizuku -> ShizukuChannelBlock(
                    shizukuStatus = shizukuStatus,
                    allowInAppFallback = allowInAppFallback,
                    onAllowInAppFallbackChange = onAllowInAppFallbackChange,
                    onRequestShizukuPermission = onRequestShizukuPermission,
                    onOpenShizuku = onOpenShizuku,
                    onRefreshShizuku = onRefreshShizuku,
                )

                TempRootMode.Wireless -> WirelessBlock(
                    state = wirelessState,
                    prompt = pairingPrompt,
                    notificationsEnabled = notificationsEnabled,
                    codeDialogVisible = codeDialogVisible,
                    onRequestPairing = onWirelessRequestPairing,
                    onSubmitPairingCode = onSubmitPairingCode,
                    onCancelPairing = onCancelPairing,
                    onOpenCodeDialog = onOpenCodeDialog,
                    onDismissCodeDialog = onDismissCodeDialog,
                    onConnect = onWirelessConnect,
                    onDisconnect = onWirelessDisconnect,
                )

                TempRootMode.ExternalPayload -> Unit
            }
        }
        Divider()
        // —— 操作 ——
        Column(Modifier.padding(16.dp)) {
            if (!availability.isEnabled) {
                Text(
                    text = stringResource(blockerText(availability.blocker)),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
            }
            Button(
                onClick = onStartClick,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                enabled = canRun && (gate.isAllowed || wirelessState.isConnected) &&
                    !state.isBusy && availability.isEnabled,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(R.string.temproot_action_start), fontSize = 16.sp)
            }
            if (!canRun) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when (readiness) {
                        is TempRootReadiness.NeedsPack -> stringResource(R.string.temproot_pack_needs_pack)
                        is TempRootReadiness.SourceOnly -> stringResource(R.string.temproot_pack_source_only)
                        else -> stringResource(R.string.temproot_unsupported_hint)
                    },
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stateText(state),
                style = SettingsText.summary(),
                color = when (state) {
                    is TempRootState.Succeeded -> MiuixTheme.colorScheme.primary
                    is TempRootState.Failed -> MiuixTheme.colorScheme.error
                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
            if (state is TempRootState.Failed && state.detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.detail,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 已 root 模式的通道块：su 状态 + 需要 Shizuku 时的提示。 */
@Composable
private fun RootChannelBlock(
    rootAvailable: Boolean,
    shizukuStatus: ShizukuStatus,
    onRequestShizukuPermission: () -> Unit,
) {
    InfoRow(
        label = stringResource(R.string.temproot_root_state),
        value = stringResource(
            if (rootAvailable) R.string.temproot_root_detected else R.string.temproot_root_absent,
        ),
    )
    InfoRow(
        label = stringResource(R.string.temproot_channel_value),
        value = if (rootAvailable) {
            stringResource(R.string.temproot_channel_root)
        } else {
            stringResource(R.string.temproot_channel_not_ready)
        },
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(
            if (rootAvailable) R.string.temproot_channel_root_hint else R.string.temproot_mode_blocker_no_root,
        ),
        style = SettingsText.summary(),
        color = if (rootAvailable) {
            MiuixTheme.colorScheme.primary
        } else {
            MiuixTheme.colorScheme.error
        },
    )
    if (rootAvailable) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.temproot_shizuku_optional),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    } else if (!shizukuStatus.isAuthorized) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.temproot_shizuku_hint),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        TextButton(
            text = stringResource(R.string.temproot_shizuku_grant),
            onClick = onRequestShizukuPermission,
        )
    }
}

/** Shizuku 模式的通道块。 */
@Composable
private fun ShizukuChannelBlock(
    shizukuStatus: ShizukuStatus,
    allowInAppFallback: Boolean,
    onAllowInAppFallbackChange: (Boolean) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onRefreshShizuku: () -> Unit,
) {
    InfoRow(
        label = stringResource(R.string.temproot_shizuku_state),
        value = stringResource(shizukuStatusText(shizukuStatus)),
    )
    InfoRow(
        label = stringResource(R.string.temproot_channel_value),
        value = stringResource(
            when {
                shizukuStatus.isAuthorized -> R.string.temproot_channel_shizuku
                allowInAppFallback -> R.string.temproot_channel_inapp
                else -> R.string.temproot_channel_not_ready
            },
        ),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.temproot_shizuku_hint),
        style = SettingsText.summary(),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
    val hintRes = when (shizukuStatus) {
        is ShizukuStatus.NotInstalled -> R.string.temproot_shizuku_install_hint
        is ShizukuStatus.NotRunning -> R.string.temproot_shizuku_start_hint
        is ShizukuStatus.PermissionDenied -> R.string.temproot_shizuku_denied_hint
        is ShizukuStatus.Authorized -> null
    }
    if (hintRes != null) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(hintRes),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (shizukuStatus.isAuthorized || shizukuStatus is ShizukuStatus.NotInstalled) {
            TextButton(text = stringResource(R.string.temproot_shizuku_open), onClick = onOpenShizuku)
        } else {
            TextButton(text = stringResource(R.string.temproot_shizuku_grant), onClick = onRequestShizukuPermission)
        }
        Spacer(Modifier.weight(1f))
        TextButton(text = stringResource(R.string.temproot_shizuku_refresh), onClick = onRefreshShizuku)
    }
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onAllowInAppFallbackChange(!allowInAppFallback) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (allowInAppFallback) "☑" else "☐",
            fontSize = 16.sp,
            color = if (allowInAppFallback) {
                MiuixTheme.colorScheme.primary
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.temproot_channel_allow_inapp),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 无线调试模式的通道块（实现全在 adbwireless/，这里只接一行调用）。 */
@Composable
private fun WirelessBlock(
    state: WirelessAdbState,
    prompt: PairingPromptState,
    notificationsEnabled: Boolean,
    codeDialogVisible: Boolean,
    onRequestPairing: (String) -> Unit,
    onSubmitPairingCode: (String) -> Unit,
    onCancelPairing: () -> Unit,
    onOpenCodeDialog: () -> Unit,
    onDismissCodeDialog: () -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
) {
    WirelessAdbChannelBlock(
        state = state,
        prompt = prompt,
        notificationsEnabled = notificationsEnabled,
        codeDialogVisible = codeDialogVisible,
        onRequestPairing = onRequestPairing,
        onSubmitPairingCode = onSubmitPairingCode,
        onCancelPairing = onCancelPairing,
        onOpenCodeDialog = onOpenCodeDialog,
        onDismissCodeDialog = onDismissCodeDialog,
        onConnect = onConnect,
        onDisconnect = onDisconnect,
    )
}

/** 外部载荷包模式的卡：前置条件 → 载荷库 → 选中的载荷 → 操作。 */
@Composable
private fun PayloadModeSection(
    facts: DeviceFacts,
    inputs: ModeInputs,
    checks: List<PrerequisiteCheck>,
    availability: com.machrui.devicestool.temproot.ModeAvailability,
    payloadIndex: PayloadIndex,
    payloadMatch: PayloadMatch,
    selectedPayload: PayloadEntry?,
    payloadPackIds: List<String>,
    payloadNotice: String?,
    state: TempRootState,
    rootAvailable: Boolean,
    shizukuStatus: ShizukuStatus,
    onSelectPayload: (String) -> Unit,
    onImportClick: () -> Unit,
    onDeletePayloadPack: (String) -> Unit,
    onRunClick: () -> Unit,
    runEnabled: Boolean,
) {
    AppCard(modifier = Modifier.nextCard().testTag(PAYLOAD_CARD_TAG)) {
        PrerequisitesBlock(checks)
        Divider()
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.temproot_payload_section),
                    style = SettingsText.title(),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = payloadIndex.size.toString(),
                    style = SettingsText.title(),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.temproot_payload_hint),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))

            // 匹配结论 + 具体原因
            PayloadMatchRow(payloadMatch)
            Spacer(Modifier.height(8.dp))

            if (payloadIndex.isEmpty) {
                Text(
                    text = stringResource(R.string.temproot_payload_none),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                payloadIndex.entries.forEach { item ->
                    PayloadEntryRow(
                        entry = item,
                        matched = payloadMatch.entryOrNull?.id == item.id,
                        selected = selectedPayload?.id == item.id,
                        onSelect = { onSelectPayload(item.id) },
                    )
                }
            }
            if (payloadIndex.rejections.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.temproot_payload_rejected),
                    style = SettingsText.title(),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                payloadIndex.rejections.take(6).forEach { rejection ->
                    Text(
                        text = rejection.display,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            if (payloadNotice != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = payloadNotice,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            if (payloadPackIds.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.temproot_payload_imported),
                    style = SettingsText.title(),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                payloadPackIds.forEach { label ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.weight(1f))
                                val packId = label.substringAfterLast(" · ")
                        TextButton(
                            text = stringResource(R.string.temproot_payload_delete),
                            onClick = { onDeletePayloadPack(packId) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onImportClick,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(R.string.temproot_payload_import), fontSize = 14.sp)
            }
        }
        Divider()
        // 选中的载荷：调用方式 + 命令（按参考实现的方式装载）
        Column(Modifier.padding(16.dp)) {
            InfoRow(
                label = stringResource(R.string.temproot_payload_identity),
                value = when {
                    rootAvailable -> stringResource(R.string.temproot_channel_root)
                    shizukuStatus.isAuthorized -> stringResource(R.string.temproot_channel_shizuku)
                    else -> stringResource(R.string.temproot_channel_not_ready)
                },
            )
            if (selectedPayload != null) {
                InfoRow(stringResource(R.string.temproot_payload_kind), selectedPayload.kind.label)
                InfoRow(stringResource(R.string.temproot_payload_kernel), selectedPayload.hintDisplay)
                InfoRow(
                    stringResource(R.string.temproot_payload_size),
                    PayloadEntry.formatSize(selectedPayload.size),
                )
                InfoRow(
                    stringResource(R.string.temproot_payload_cve),
                    selectedPayload.cve.ifBlank { stringResource(R.string.temproot_payload_cve_unknown) },
                )
                InfoRow(
                    stringResource(R.string.temproot_payload_command),
                    PayloadLaunch.plan(selectedPayload, PayloadLaunch.REMOTE_DESTINATION).commandLine
                        .ifBlank { selectedPayload.command },
                )
                Text(
                    text = stringResource(R.string.temproot_payload_sha256) + ": " + selectedPayload.sha256,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (!rootAvailable && !shizukuStatus.isAuthorized) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.temproot_payload_wireless_unsupported),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
            }
            if (!availability.isEnabled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(blockerText(availability.blocker)),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onRunClick,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                enabled = runEnabled,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(R.string.temproot_payload_run), fontSize = 16.sp)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stateText(state),
                style = SettingsText.summary(),
                color = when (state) {
                    is TempRootState.Succeeded -> MiuixTheme.colorScheme.primary
                    is TempRootState.Failed -> MiuixTheme.colorScheme.error
                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
            if (state is TempRootState.Failed && state.detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.detail,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 载荷匹配结论 + 不匹配时的具体原因。 */
@Composable
private fun PayloadMatchRow(match: PayloadMatch) {
    val matched = match.entryOrNull
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.temproot_label_match),
            style = SettingsText.title(),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = stringResource(
                if (matched != null) R.string.temproot_payload_match_ok else R.string.temproot_payload_match_none,
            ),
            style = SettingsText.title(),
            color = if (matched != null) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error,
        )
    }
    Text(
        text = if (matched != null) matched.deviceDisplay + " · " + matched.detailDisplay else payloadMatchReason(match),
        style = SettingsText.summary(),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
    payloadMatchDetails(match).forEach { line ->
        Text(
            text = line,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 一条载荷：名字 / 内核提示 / 体积 / 是否匹配。 */
@Composable
private fun PayloadEntryRow(
    entry: PayloadEntry,
    matched: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable { onSelect() }.padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = entry.deviceDisplay,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (matched || selected) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurface
                },
            )
            Spacer(Modifier.weight(1f))
            if (matched) {
                Text(
                    text = stringResource(R.string.temproot_payload_match_ok),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
            } else if (selected) {
                Text(
                    text = stringResource(R.string.temproot_pack_in_use),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Text(
            text = entry.detailDisplay + " · " + entry.source.fileName,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 载荷卡底部的日志。 */
@Composable
private fun LogCard(logLines: List<String>, scroll: androidx.compose.foundation.ScrollState, onCopyLog: () -> Unit) {
    SmallTitle(text = stringResource(R.string.temproot_section_log))
    AppCard(modifier = Modifier.nextCard()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.temproot_log_hint),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    text = stringResource(R.string.temproot_action_copy),
                    onClick = onCopyLog,
                    enabled = logLines.isNotEmpty(),
                )
            }
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 260.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (logLines.isEmpty()) {
                    Text(
                        text = stringResource(R.string.temproot_log_empty),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    logLines.forEach { line ->
                        Text(
                            text = line,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when {
                                line.startsWith("[" + TempRootStream.Stderr.label + "]") ->
                                    MiuixTheme.colorScheme.error

                                line.startsWith("[" + TempRootStream.App.label + "]") ->
                                    MiuixTheme.colorScheme.onSurface

                                else -> MiuixTheme.colorScheme.onSurfaceContainerVariant
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 二次确认弹窗（官方 AppDialog）。 */
@Composable
private fun ConfirmDialog(
    show: Boolean,
    title: String,
    summary: String,
    risks: List<Int>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        val dismiss = LocalAppDialogDismiss.current
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            risks.forEach { res ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(text = "•", fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(res),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(R.string.temproot_confirm_action), fontSize = 14.sp)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    text = stringResource(R.string.temproot_confirm_cancel),
                    onClick = { dismiss?.invoke() ?: onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 卡片内的 1px 分隔线（用极淡的底色，不引入 Divider 组件的额外间距）。 */
@Composable
private fun Divider() {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .padding(horizontal = 16.dp),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f)),
        )
    }
}

/** 模式 → 文案资源。 */
private fun modeLabel(mode: TempRootMode): Int = when (mode) {
    TempRootMode.Root -> R.string.temproot_mode_root
    TempRootMode.Wireless -> R.string.temproot_mode_wireless
    TempRootMode.Shizuku -> R.string.temproot_mode_shizuku
    TempRootMode.ExternalPayload -> R.string.temproot_mode_payload
}


/** 一张「模式卡」：○/● + 全名 + 可用性或不可用原因，点击切换。 */
@Composable
private fun ModeCardRow(
    availability: com.machrui.devicestool.temproot.ModeAvailability,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (selected) "●" else "○",
            fontSize = 14.sp,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(modeLabel(availability.mode)),
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = if (availability.isEnabled) {
                    stringResource(R.string.temproot_prereq_ok)
                } else {
                    stringResource(blockerText(availability.blocker))
                },
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = if (availability.isEnabled) {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                } else {
                    MiuixTheme.colorScheme.error
                },
            )
        }
    }
}

/** 模式不可用原因 → 文案资源。 */
private fun blockerText(blocker: ModeBlocker): Int = when (blocker) {
    ModeBlocker.None -> R.string.temproot_prereq_ok
    ModeBlocker.NoRoot -> R.string.temproot_mode_blocker_no_root
    ModeBlocker.AndroidTooOld -> R.string.temproot_mode_blocker_android
    ModeBlocker.ShizukuNotInstalled -> R.string.temproot_mode_blocker_shizuku_missing
    ModeBlocker.ShizukuNotRunning -> R.string.temproot_mode_blocker_shizuku_not_running
    ModeBlocker.ShizukuDenied -> R.string.temproot_mode_blocker_shizuku_denied
    ModeBlocker.PayloadLibraryEmpty -> R.string.temproot_mode_blocker_payload_empty
    ModeBlocker.NoExecutionIdentity -> R.string.temproot_mode_blocker_no_identity
}

/** 前置条件 → 标签资源（「需要的东西」按具体依赖再细分）。 */
private fun prerequisiteLabel(kind: PrerequisiteKind, requirement: String): Int = when (kind) {
    PrerequisiteKind.Kernel -> R.string.temproot_prereq_kernel
    PrerequisiteKind.System -> R.string.temproot_prereq_system
    PrerequisiteKind.Abi -> R.string.temproot_prereq_abi
    PrerequisiteKind.PageSize -> R.string.temproot_prereq_page
    PrerequisiteKind.Tool -> when (requirement) {
        "su" -> R.string.temproot_tool_su
        "shizuku" -> R.string.temproot_tool_shizuku
        "wireless-pairing" -> R.string.temproot_tool_wireless
        "payload" -> R.string.temproot_tool_payload
        else -> R.string.temproot_tool_identity
    }
}

/** 载荷不匹配的原因。 */
@Composable
private fun payloadMatchReason(match: PayloadMatch): String = when (match) {
    is PayloadMatch.Matched -> match.entry.deviceDisplay
    is PayloadMatch.DeviceMismatch -> stringResource(R.string.temproot_payload_reason_device)
    is PayloadMatch.KernelMismatch -> stringResource(R.string.temproot_payload_reason_kernel)
    is PayloadMatch.AbiMismatch -> stringResource(R.string.temproot_payload_reason_abi)
    PayloadMatch.NoPayload -> stringResource(R.string.temproot_payload_reason_empty)
}

/** 载荷不匹配的期望 / 实际。 */
@Composable
private fun payloadMatchDetails(match: PayloadMatch): List<String> {
    val expected = stringResource(R.string.temproot_payload_expected)
    val actual = stringResource(R.string.temproot_payload_actual)
    return when (match) {
        is PayloadMatch.Matched -> emptyList()
        is PayloadMatch.DeviceMismatch ->
            listOf(expected + ": " + match.expected.joinToString(", "), actual + ": " + match.actual)

        is PayloadMatch.KernelMismatch -> listOf(
            expected + ": " + match.expected.joinToString(", "),
            actual + ": " + match.actual,
        )

        is PayloadMatch.AbiMismatch ->
            listOf(expected + ": " + match.expected.joinToString(", "), actual + ": " + match.actual)

        PayloadMatch.NoPayload -> emptyList()
    }
}

/** 一条链路包（内置或已导入）。 */
@Composable
private fun PackRow(
    title: String,
    meta: String,
    inUse: Boolean,
    onUse: () -> Unit,
    missingKsu: Boolean = false,
    onDelete: (() -> Unit)? = null,
    deleteLabel: String = "",
    useLabel: String = "",
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            if (inUse) {
                Text(
                    text = stringResource(R.string.temproot_pack_in_use),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
            } else {
                TextButton(text = useLabel.ifBlank { "Use" }, onClick = onUse)
            }
        }
        Text(
            text = meta,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (missingKsu) {
            Text(
                text = stringResource(R.string.temproot_pack_missing_module),
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.error,
            )
        }
        if (onDelete != null) {
            TextButton(text = deleteLabel, onClick = onDelete)
        }
    }
}

/** 已导入包的元信息行：体积 / 导入时间 / 内核后缀 / KSU 变体。 */
private fun packMeta(manifest: TempRootPackManifest): String {
    val time = if (manifest.importedAt > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(manifest.importedAt))
    } else {
        "—"
    }
    val parts = mutableListOf<String>()
    parts += formatSize(manifest.sizeBytes)
    parts += time
    if (manifest.kernelSuffix.isNotBlank()) parts += manifest.kernelSuffix
    if (!manifest.ksudVariant.isNullOrBlank()) parts += "ksu=" + manifest.ksudVariant
    if (!manifest.hasModule) parts += "no .ko"
    if (!manifest.hasKsud) parts += "no ksud"
    return parts.joinToString(" · ")
}

/** 字节 → 人类可读（清单里报体积用）。 */
private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> bytes.toString() + " B"
}

/** 匹配结论 → 一行文案。 */
@Composable
private fun matchReasonText(match: TempRootMatch): String = when (match) {
    is TempRootMatch.Supported -> match.entry.label
    is TempRootMatch.KernelMismatch -> stringResource(R.string.temproot_reason_kernel_mismatch)
    is TempRootMatch.DeviceMismatch -> stringResource(R.string.temproot_reason_device_mismatch)
    is TempRootMatch.PageSizeMismatch -> stringResource(R.string.temproot_reason_page_size)
    is TempRootMatch.AbiMismatch -> stringResource(R.string.temproot_reason_abi)
    is TempRootMatch.KnownIncompatibleBuild -> stringResource(R.string.temproot_reason_known_incompatible)
    is TempRootMatch.EmptyKernel -> stringResource(R.string.temproot_reason_empty_kernel)
}

/** 匹配结论 → 补充行（期望 / 实际 / 该族机型 / 已知不兼容说明）。 */
@Composable
private fun matchDetails(match: TempRootMatch): List<String> {
    val expected = stringResource(R.string.temproot_expected)
    val actual = stringResource(R.string.temproot_actual)
    val devices = stringResource(R.string.temproot_devices)
    return when (match) {
        is TempRootMatch.Supported -> emptyList()
        is TempRootMatch.KernelMismatch ->
            listOf(expected + ": " + match.expected.joinToString(", "), actual + ": " + match.actual)

        is TempRootMatch.DeviceMismatch ->
            listOf(devices + ": " + match.expected.joinToString(", "), actual + ": " + match.actual)

        is TempRootMatch.PageSizeMismatch ->
            listOf(expected + ": " + match.expected, actual + ": " + match.actual)

        is TempRootMatch.AbiMismatch ->
            listOf(expected + ": " + match.expected, actual + ": " + match.actual)

        is TempRootMatch.KnownIncompatibleBuild ->
            listOf(match.family.id + " · " + match.matched, match.note)

        is TempRootMatch.EmptyKernel -> emptyList()
    }
}

/** 链路包校验失败原因 → 文案。 */
private fun packIssueText(issue: TempRootPackIssue): Int = when (issue) {
    TempRootPackIssue.NotAnArchive -> R.string.temproot_issue_archive
    TempRootPackIssue.ManifestMissing,
    TempRootPackIssue.ManifestUnreadable,
    TempRootPackIssue.ManifestInvalid,
    -> R.string.temproot_issue_manifest

    TempRootPackIssue.UnknownFamily -> R.string.temproot_issue_family
    TempRootPackIssue.KernelSuffixInvalid -> R.string.temproot_issue_kernel
    TempRootPackIssue.PageSizeUnsupported,
    TempRootPackIssue.AbiUnsupported,
    TempRootPackIssue.EntryDomainUnsupported,
    -> R.string.temproot_issue_env

    TempRootPackIssue.ExploitMissing,
    TempRootPackIssue.ExploitNotElf,
    TempRootPackIssue.ExploitNotElf64,
    TempRootPackIssue.ExploitNotAarch64,
    -> R.string.temproot_issue_exploit

    TempRootPackIssue.PathTraversal,
    TempRootPackIssue.SymlinkRejected,
    -> R.string.temproot_issue_path

    TempRootPackIssue.TooLarge,
    TempRootPackIssue.EntryTooLarge,
    TempRootPackIssue.TooManyEntries,
    -> R.string.temproot_issue_size

    TempRootPackIssue.ChecksumMismatch,
    TempRootPackIssue.ChecksumMissingFile,
    -> R.string.temproot_issue_checksum

    TempRootPackIssue.UnexpectedFile,
    TempRootPackIssue.DuplicateEntry,
    -> R.string.temproot_issue_format

    TempRootPackIssue.IoError -> R.string.temproot_issue_io
}

/** 失败原因 → 文案。 */
private fun failureText(reason: TempRootFailureReason): Int = when (reason) {
    TempRootFailureReason.UnsupportedProfile -> R.string.temproot_fail_unsupported
    TempRootFailureReason.MissingAsset -> R.string.temproot_fail_missing_asset
    TempRootFailureReason.StageFailed -> R.string.temproot_fail_stage
    TempRootFailureReason.ProcessStartFailed -> R.string.temproot_fail_process
    TempRootFailureReason.Timeout -> R.string.temproot_fail_timeout
    TempRootFailureReason.PrecheckRefused -> R.string.temproot_fail_precheck
    TempRootFailureReason.NonZeroExit -> R.string.temproot_fail_exit
    TempRootFailureReason.RootNotGranted -> R.string.temproot_fail_root
    TempRootFailureReason.ShellDomainRequired -> R.string.temproot_fail_shell
    TempRootFailureReason.AlreadyRooted -> R.string.temproot_fail_already_root
    TempRootFailureReason.PackMissing -> R.string.temproot_fail_pack_missing
    TempRootFailureReason.PackInvalid -> R.string.temproot_fail_pack_invalid
    TempRootFailureReason.PackChanged -> R.string.temproot_fail_pack_changed
    TempRootFailureReason.ShizukuUnavailable -> R.string.temproot_fail_shizuku
    TempRootFailureReason.RootUnavailable -> R.string.temproot_fail_root_unavailable
}

/** Shizuku 状态 → 文案。 */
private fun shizukuStatusText(status: ShizukuStatus): Int = when (status) {
    is ShizukuStatus.NotInstalled -> R.string.temproot_shizuku_not_installed
    is ShizukuStatus.NotRunning -> R.string.temproot_shizuku_not_running
    is ShizukuStatus.PermissionDenied -> R.string.temproot_shizuku_denied
    is ShizukuStatus.Authorized -> R.string.temproot_shizuku_authorized
}

/** 状态 → 一行结论。 */
@Composable
private fun stateText(state: TempRootState): String = when (state) {
    is TempRootState.Idle -> stringResource(R.string.temproot_state_idle)
    is TempRootState.Checking -> stringResource(R.string.temproot_state_checking)
    is TempRootState.Running -> stringResource(R.string.temproot_state_running)
    is TempRootState.Succeeded -> stringResource(R.string.temproot_state_succeeded)
    is TempRootState.Failed -> stringResource(failureText(state.reason))
}
