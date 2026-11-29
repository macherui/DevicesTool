package com.machrui.devicestool.ui.screen

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.machrui.devicestool.R
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.temproot.AndroidDeviceFacts
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.adbwireless.WirelessAdbChannelBlock
import com.machrui.devicestool.adbwireless.WirelessAdbMdns
import com.machrui.devicestool.adbwireless.WirelessAdbProcessHost
import com.machrui.devicestool.adbwireless.WirelessAdbSession
import com.machrui.devicestool.adbwireless.WirelessAdbState
import com.machrui.devicestool.adbwireless.WirelessTempRootFactory
import com.machrui.devicestool.adbwireless.isConnected
import com.machrui.devicestool.temproot.ExecutionChannel
import com.machrui.devicestool.temproot.ShizukuBridge
import com.machrui.devicestool.temproot.ShizukuInstaller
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
import com.machrui.devicestool.temproot.TempRootPackImporter
import com.machrui.devicestool.temproot.TempRootPackIssue
import com.machrui.devicestool.temproot.TempRootPackManifest
import com.machrui.devicestool.temproot.TempRootPacks
import com.machrui.devicestool.temproot.TempRootPrefsPackStore
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootReadiness
import com.machrui.devicestool.temproot.TempRootRunner
import com.machrui.devicestool.temproot.TempRootRunnerFactory
import com.machrui.devicestool.temproot.TempRootSession
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.TempRootStream
import com.machrui.devicestool.temproot.TempRootVerdict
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
import kotlinx.coroutines.delay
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
 * 「临时 Root」页（功能页 8 号，工具组）。
 *
 * 三条硬约束，代码里逐条落实：
 *  1. **绝不自动运行**：进页面只读设备事实 + 做 profile 比对（纯读），不执行任何二进制；
 *     必须点「开始（需二次确认）」→ 官方 [AppDialog] 二次确认 → 才真的跑；
 *  2. **失败不接刷写**：本页只在自己这一页报告结论，既不读也不改
 *     `FlashingViewModel.flashBlockReason()`，与刷写流程完全解耦；
 *  3. **不采集、不上传**：只读 uname / build id / 机型 / 平台 + 执行输出，全部留在本机
 *     （页面日志 + `AppLog` tag `temproot`）。
 *
 * 三道门禁（与需求逐条对应）：
 *  1. profile 匹配：页面顶部「机型族」那一栏，不匹配就禁用按钮并写清原因；
 *  2. 二次确认：官方 [AppDialog] 列出风险与后果；
 *  3. 运行前复核：[TempRootRunner.execute] 开头重跑一遍 [TempRootProfiles.match]，
 *     选了导入包时再过一遍包复核（内核后缀 / 文件在不在 / sha256 没变）。
 *
 * 执行身份是**普通应用进程**。三条上游链路的入口都在 shell 域（uid 2000）——普通应用没有
 * `/dev/uhid` 与 tracefs 权限，所以直接在应用内跑通常会停在「需要 shell 域」，
 * 页面上会把这条限制写清楚（见说明卡）。
 *
 * @param onBack 关闭本页
 * @param bottomPadding 底栏留白（由 MainScreen 下发）
 * @param onMessage Snackbar 提示（复制成功、导入成功等）
 * @param factsOverride 单测 / 截图注入的设备事实；null = 生产，进入页面时读一次
 * @param runnerOverride 单测注入的执行器；null = 生产，真正点「开始」时才创建
 * @param packsOverride 单测 / 截图注入的已导入包清单；null = 生产，读 SharedPreferences
 */
@Composable
fun TempRootScreen(
    onBack: () -> Unit = {},
    bottomPadding: Dp = 0.dp,
    onMessage: (String) -> Unit = {},
    factsOverride: DeviceFacts? = null,
    runnerOverride: TempRootRunner? = null,
    packsOverride: List<TempRootPackManifest>? = null,
) {
    val context = LocalContext.current
    // 只读设备事实；factsOverride 让截图 / 单测不依赖真机
    val facts = factsOverride ?: remember { AndroidDeviceFacts.read() }
    val match = remember(facts) { TempRootProfiles.match(facts) }

    // 状态机：页面只镜像它的状态（session 自己在协程里转移，单测可直接断言）
    val session = remember { TempRootSession() }
    var state by remember { mutableStateOf<TempRootState>(TempRootState.Idle) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmVisible by remember { mutableStateOf(false) }
    var packNotice by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<TempRootChainSource?>(null) }
    val scope = rememberCoroutineScope()

    // ———— v2.6：Shizuku 执行通道 ————
    // 这里只做「读状态 / 发起授权 / 打开 Shizuku」；命令构造、远端暂存、进程执行都在
    // temproot/TempRootChannel.kt（纯逻辑 + 假 runtime 驱动的单测）。
    fun readShizukuStatus(): ShizukuStatus = ShizukuBridge.status(
        context = context,
        binderAvailable = ShizukuBridge.isBinderAvailable(),
        permissionGranted = ShizukuBridge.hasPermission(),
    )

    // 初值先给「未安装」（fail-closed）：binder 事务不进主线程，状态在 IO 上读回来再刷新。
    var shizukuStatus by remember { mutableStateOf<ShizukuStatus>(ShizukuStatus.NotInstalled) }
    var allowInApp by remember { mutableStateOf(false) }
    // v2.7：设备上是否已有可用的 root（su -c id == uid=0）。有 root 就默认走 Root 通道，不需要 Shizuku。
    var rootAvailable by remember { mutableStateOf(false) }
    // v2.7：内置安装器。installedShizukuVersion = null 表示「设备上没装」，
    // 空串表示「装了但读不到 versionName」，两者在 UI 上要区分开。
    var installedShizukuVersion by remember { mutableStateOf<String?>(null) }
    var shizukuInstallBusy by remember { mutableStateOf(false) }
    var shizukuInstallNotice by remember { mutableStateOf<String?>(null) }

    /** 重新读一次 Shizuku 状态：pingBinder / checkSelfPermission 都是 binder 事务，一律放 IO。 */
    fun refreshShizuku() {
        scope.launch {
            // 一次 IO 往返同时读「Shizuku 状态」「已装版本」「有没有 root」：
            // PackageManager 查询与 su 探测都不该在主线程（su 没被授权时最多等 15s）
            val probe = withContext(Dispatchers.IO) {
                Triple(
                    readShizukuStatus(),
                    ShizukuInstaller.installedVersion(context),
                    TempRootVerdict.isRoot(AndroidDeviceFacts.suId()),
                )
            }
            shizukuStatus = probe.first
            installedShizukuVersion = probe.second
            rootAvailable = probe.third
        }
    }
    LaunchedEffect(Unit) { refreshShizuku() }

    // 链路包清单：生产读 SharedPreferences；注入的清单只用于展示
    val packStore = remember {
        TempRootPacks(
            TempRootPrefsPackStore(
                context.getSharedPreferences(PACKS_PREFS, Context.MODE_PRIVATE),
            ),
        )
    }
    val importer = remember { TempRootPackImporter(context, packStore, TempRootRunnerFactory.packRoot(context)) }
    var packs by remember { mutableStateOf(packsOverride ?: packStore.list()) }

    // 执行输出来自子进程的读流线程：统一经 Channel 回到主线程，再进日志卡 + AppLog。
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

    // ———— v2.8（未发布）：无线调试（免装 Shizuku）————
    // 会话只活在进程内：配对码不落盘、host/port 不进 SharedPreferences（见 adbwireless/WirelessAdbSession）。
    // adb 私钥例外 —— 设备信任的是那把公钥，所以它用 AndroidKeyStore 加密后持久化。
    val wireless = remember { WirelessAdbSession(context) }
    var wirelessState by remember { mutableStateOf<WirelessAdbState>(WirelessAdbState.NotPaired) }
    var wirelessDiscovering by remember { mutableStateOf(false) }
    var wirelessPort by remember { mutableStateOf<Int?>(null) }
    var wirelessMdns by remember { mutableStateOf<WirelessAdbMdns?>(null) }
    LaunchedEffect(wireless) {
        wireless.logSink = { line -> push(line) }
        wireless.state.collect { wirelessState = it }
    }
    DisposableEffect(Unit) {
        onDispose {
            wirelessMdns?.stop()
            wireless.logSink = null
        }
    }

    /**
     * mDNS 自动发现端口（_adb-tls-pairing / _adb-tls-connect）。
     *
     * 找到就停；15 秒没找到也停 —— 一直转圈只会让人以为卡死。
     * mDNS 只是「少抄一次端口」的便利，手填永远可用（配对端口本来就只在弹窗期间存在）。
     */
    fun discoverWirelessPort(pairing: Boolean) {
        wirelessMdns?.stop()
        wirelessMdns = null
        wirelessPort = null
        wirelessDiscovering = true
        val mdns = try {
            WirelessAdbMdns(
                context,
                if (pairing) WirelessAdbMdns.TLS_PAIRING else WirelessAdbMdns.TLS_CONNECT,
            ) { port ->
                if (port > 0) {
                    wirelessPort = port
                    wirelessDiscovering = false
                    wirelessMdns?.stop()
                    wirelessMdns = null
                }
            }
        } catch (t: Throwable) {
            wirelessDiscovering = false
            return
        }
        wirelessMdns = mdns
        runCatching { mdns.start() }
        scope.launch {
            delay(15_000)
            if (wirelessDiscovering) {
                wirelessMdns?.stop()
                wirelessMdns = null
                wirelessDiscovering = false
            }
        }
    }

    // Shizuku 的「授权结果」与「binder 到达」都是系统回调，注册在这里，页面销毁时取消。
    // 回调在主线程，refreshShizuku() 自己会切到 IO 读状态。
    DisposableEffect(Unit) {
        val offPermission = ShizukuBridge.observePermission { _, _ -> refreshShizuku() }
        val offBinder = ShizukuBridge.observeBinder { refreshShizuku() }
        onDispose {
            offPermission()
            offBinder()
        }
    }

    // 从「系统安装器」或「安装未知应用」开关页回到本页时刷新一次：
    // 装完立刻就能看到「已安装 13.6.0」，不用用户再手动点刷新。
    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        if (lifecycleOwner == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshShizuku()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /** 发起授权：Shizuku 用自己的弹窗，结果经 observePermission 回来。 */
    fun requestShizuku() {
        if (!ShizukuBridge.requestPermission()) {
            // binder 断了 / 服务没起来：直接把「先用 ADB 启动」的提示给出来
            onMessage(context.getString(R.string.temproot_shizuku_start_hint))
            refreshShizuku()
        }
    }

    /** 打开 Shizuku：装了直接拉起；没装跳应用商店；都不行就给 ADB 提示。 */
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

    /**
     * v2.7：内置安装器 —— asset → cache → FileProvider → 系统安装器。
     *
     * 顺序是硬的：先导出并校验（2.5 MB，IO 线程），再判「安装未知应用」权限，
     * 最后才交给系统安装器。任一步失败都只在卡片里写一行原因，不弹窗、不循环重试。
     */
    fun installBundledShizuku() {
        if (shizukuInstallBusy) return
        shizukuInstallBusy = true
        shizukuInstallNotice = null
        scope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching { ShizukuInstaller.exportApk(context) }
            }
            shizukuInstallBusy = false
            val apk = exported.getOrNull()
            if (apk == null) {
                val text = context.getString(
                    R.string.temproot_shizuku_install_failed,
                    ShizukuInstaller.describe(exported.exceptionOrNull()),
                )
                shizukuInstallNotice = text
                onMessage(text)
                return@launch
            }
            // 没开「安装未知应用」：先跳系统开关页；用户回到本页时 ON_RESUME 会再刷新一次状态
            if (!ShizukuInstaller.hasInstallPermission(context)) {
                val opened = runCatching {
                    context.startActivity(ShizukuInstaller.unknownSourcesIntent(context))
                }.isSuccess
                val text = context.getString(
                    if (opened) {
                        R.string.temproot_shizuku_install_permission
                    } else {
                        R.string.temproot_shizuku_open_failed
                    },
                )
                shizukuInstallNotice = text
                onMessage(text)
                return@launch
            }
            // ACTION_VIEW 优先，ACTION_INSTALL_PACKAGE 兜底（与 updater/ApkUpdater.kt 同一套）
            val intents = runCatching { ShizukuInstaller.installIntents(context, apk) }.getOrNull()
            var started = false
            if (intents != null) {
                for (intent in intents) {
                    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { context.startActivity(intent) }.isSuccess) {
                        started = true
                        break
                    }
                }
            }
            val text = context.getString(
                if (started) {
                    R.string.temproot_shizuku_install_started
                } else {
                    R.string.temproot_shizuku_open_failed
                },
            )
            shizukuInstallNotice = text
            onMessage(text)
            // 系统安装器接管后立刻刷一次：多数机器上这里仍是「未安装」，
            // 真正变「已安装」是在用户装完回到本页时（ON_RESUME 再刷一次）
            refreshShizuku()
        }
    }

    /** 打开 Shizuku 项目主页（第三方来源说明那一行点它）。 */
    fun openShizukuProject() {
        val intent = ShizukuInstaller.projectIntent()
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isFailure) {
            onMessage(context.getString(R.string.temproot_shizuku_open_failed))
        }
    }

    /** 当前生效的链路来源：用户选的优先，否则按「内置 / 已导入」自动选。 */
    fun effectiveSource(): TempRootChainSource? {
        val entry = match.entryOrNull ?: return null
        val chosen = selected
        if (chosen != null && chosen.fits(entry)) return chosen
        return (TempRootPacks.readiness(entry, packs) as? TempRootReadiness.Ready)?.source
    }

    // 导入：OpenDocument 选 zip / dtpack → 纯 JVM 校验 + 解包（见 TempRootPackImporter）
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

    fun startRun() {
        if (state.isBusy) return
        val entry = match.entryOrNull
        val source = effectiveSource()
        scope.launch {
            if (!session.beginCheck()) return@launch
            state = session.state
            push(TempRootLog.line(TempRootStream.App, "==== 检查设备兼容性 ===="))
            if (entry == null) {
                val reason = match.code
                session.fail(TempRootFailureReason.UnsupportedProfile, reason)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "不支持：" + reason + "，已拒绝执行"))
                return@launch
            }
            if (source == null) {
                session.fail(TempRootFailureReason.PackMissing, entry.family.id)
                state = session.state
                push(
                    TempRootLog.line(
                        TempRootStream.App,
                        "没有可用的链路包：" + entry.family.id + "（请先导入）",
                    ),
                )
                return@launch
            }
            // —— 执行通道门禁（点「开始」时再判一次：进页面到此刻 Shizuku 可能被关掉 / 撤销授权）——
            // 门禁里的两件事都要现读：Shizuku 可能被关掉 / 撤销授权，root 也可能被撤销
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
            // v2.8：无线调试已连接 → 跳过 Shizuku / root 门禁，直接走无线通道
            // （连接时已经用 id 验证过执行身份是 uid=2000(shell)，等价于 Shizuku 的 shell 域）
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
                    "==== 开始执行 " + entry.id + "（" + source.display + "） · 通道=" +
                        (if (wirelessHost != null) "无线调试" else channel!!.logTag) + " ====",
                ),
            )
            val outcome = withContext(Dispatchers.IO) {
                val runner = runnerOverride
                    ?: wirelessHost?.let { WirelessTempRootFactory.create(context, it) }
                    ?: TempRootChannelFactory.create(context, channel!!)
                runner.execute(entry, source) { stream, text ->
                    push(TempRootLog.line(stream, text))
                }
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
        rootAvailable = rootAvailable,
        onAllowInAppFallbackChange = { allowInApp = it },
        onRequestShizukuPermission = { requestShizuku() },
        onOpenShizuku = { openShizuku() },
        onRefreshShizuku = { refreshShizuku() },
        bundledShizukuVersion = ShizukuInstaller.bundledVersion(),
        bundledShizukuSize = ShizukuInstaller.bundledSizeLabel(),
        installedShizukuVersion = installedShizukuVersion,
        shizukuInstallBusy = shizukuInstallBusy,
        shizukuInstallNotice = shizukuInstallNotice,
        onInstallShizuku = { installBundledShizuku() },
        onOpenShizukuProject = { openShizukuProject() },
        wirelessState = wirelessState,
        wirelessDiscovering = wirelessDiscovering,
        wirelessPort = wirelessPort,
        onWirelessPair = { address, code -> scope.launch { wireless.pair(address, code) } },
        onWirelessConnect = { address -> scope.launch { wireless.connect(address) } },
        onWirelessDisconnect = { wireless.disconnect() },
        onWirelessDiscover = { pairing -> discoverWirelessPort(pairing) },
    )
}

/** SharedPreferences 文件名（链路包清单）。 */
private const val PACKS_PREFS: String = "temproot_packs"

/** 用户选的来源是否适用于当前命中的 entry。 */
private fun TempRootChainSource.fits(entry: TempRootEntry): Boolean = when (this) {
    TempRootChainSource.Builtin -> entry.isBuiltin
    is TempRootChainSource.Imported -> manifest.family == entry.family.id
}

/**
 * 页面本体（纯展示：所有输入都由参数给，方便截图测试固定状态）。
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
    // ———— v2.6：Shizuku 执行通道（都在参数表末尾、全部带默认值，截图 / 单测不必传）————
    shizukuStatus: ShizukuStatus = ShizukuStatus.NotInstalled,
    allowInAppFallback: Boolean = false,
    onAllowInAppFallbackChange: (Boolean) -> Unit = {},
    onRequestShizukuPermission: () -> Unit = {},
    onOpenShizuku: () -> Unit = {},
    onRefreshShizuku: () -> Unit = {},
    // ———— v2.7：root 通道（已 root 的设备不需要 Shizuku；默认 false = 老行为）————
    rootAvailable: Boolean = false,
    // ———— v2.7：内置 Shizuku 安装器（同样全部带默认值，截图 / 单测不必传）————
    bundledShizukuVersion: String = ShizukuInstaller.bundledVersion(),
    bundledShizukuSize: String = ShizukuInstaller.bundledSizeLabel(),
    installedShizukuVersion: String? = null,
    shizukuInstallBusy: Boolean = false,
    shizukuInstallNotice: String? = null,
    onInstallShizuku: () -> Unit = {},
    onOpenShizukuProject: () -> Unit = {},
    // ———— v2.8（未发布）：无线调试（免装 Shizuku）通道（全部带默认值，截图 / 单测不必传）————
    wirelessState: WirelessAdbState = WirelessAdbState.NotPaired,
    wirelessDiscovering: Boolean = false,
    wirelessPort: Int? = null,
    onWirelessPair: (String, String) -> Unit = { _, _ -> },
    onWirelessConnect: (String) -> Unit = {},
    onWirelessDisconnect: () -> Unit = {},
    onWirelessDiscover: (Boolean) -> Unit = {},
) {
    val entry = match.entryOrNull
    val readiness = entry?.let { TempRootPacks.readiness(it, packs) }
    val canRun = readiness is TempRootReadiness.Ready
    // 执行通道门禁：profile 命中 && (已有 root → Root｜Shizuku 已授权 → Shizuku｜勾选兜底 → 应用内)
    val gate = TempRootChannelPolicy.decide(
        profileSupported = entry != null,
        shizuku = shizukuStatus,
        allowInAppFallback = allowInAppFallback,
        rootAvailable = rootAvailable,
    )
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
            // ———— 1. 风险卡（显眼、置顶）————
            Card(
                modifier = Modifier.firstCard(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.temproot_risk_title),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(8.dp))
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
                }
            }

            // ———— 2. 设备 / 内核 / 匹配到哪一族 ————
            SmallTitle(text = stringResource(R.string.temproot_section_device))
            AppCard(modifier = Modifier.nextCard()) {
                InfoRow(
                    label = stringResource(R.string.temproot_label_kernel),
                    value = facts.kernelRelease.ifBlank { "—" },
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_build),
                    value = facts.buildId.ifBlank { "—" },
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_device),
                    value = facts.productDevice.ifBlank { "—" },
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_platform),
                    value = facts.boardPlatform.ifBlank { "—" },
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_env),
                    value = "page=" + facts.pageSize + " · abi=" + facts.abi.ifBlank { "—" },
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_family),
                    value = entry?.family?.label ?: stringResource(R.string.temproot_family_none),
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_entry),
                    value = entry?.label ?: "—",
                )
                InfoRow(
                    label = stringResource(R.string.temproot_label_domain),
                    value = entry?.domain?.label ?: "—",
                )

                // 匹配结论：支持 = 主色；不支持 = 错误色 + 具体原因 + 期望 / 实际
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
                                if (entry != null) {
                                    R.string.temproot_match_supported
                                } else {
                                    R.string.temproot_match_unsupported
                                },
                            ),
                            style = SettingsText.title(),
                            color = if (entry != null) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.error
                            },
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
            }

            // ———— 3. 链路包（内置 / 已导入）————
            SmallTitle(text = stringResource(R.string.temproot_section_packs))
            AppCard(modifier = Modifier.nextCard()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.temproot_pack_hint),
                        style = SettingsText.summary(),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(8.dp))

                    // 内置包（只有 pyb110-61821 有）
                    if (entry != null && entry.isBuiltin) {
                        PackRow(
                            title = stringResource(R.string.temproot_pack_builtin_title),
                            meta = stringResource(R.string.temproot_pack_builtin_summary),
                            inUse = selected == TempRootChainSource.Builtin,
                            onUse = { onSelectSource(TempRootChainSource.Builtin) },
                        )
                    }

                    val imported = packs
                    if (imported.isEmpty()) {
                        Text(
                            text = stringResource(R.string.temproot_pack_none),
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    } else {
                        imported.forEach { manifest ->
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
            }

            // ———— 3.5 执行通道（Shizuku）————
            // 三族链路入口都在 shell 域（uid 2000）+ /dev/uhid，应用进程（untrusted_app）拿不到，
            // 所以「应用内」通道只能作为用户显式勾选后的兜底；门禁逻辑在 TempRootChannelPolicy（有单测）。
            SmallTitle(text = stringResource(R.string.temproot_section_channel))
            AppCard(modifier = Modifier.nextCard().testTag(CHANNEL_CARD_TAG)) {
                Column(Modifier.padding(16.dp)) {
                    InfoRow(
                        label = stringResource(R.string.temproot_shizuku_state),
                        value = stringResource(shizukuStatusText(shizukuStatus)),
                    )
                    InfoRow(
                        label = stringResource(R.string.temproot_root_state),
                        value = stringResource(
                            if (rootAvailable) {
                                R.string.temproot_root_detected
                            } else {
                                R.string.temproot_root_absent
                            },
                        ),
                    )
                    InfoRow(
                        label = stringResource(R.string.temproot_channel_value),
                        value = if (wirelessState.isConnected) {
                            // 无线调试已连接、且 id 已验证是 uid=2000：通道就是它，不必等 Shizuku / root
                            stringResource(R.string.adbwireless_title)
                        } else {
                            stringResource(
                                when (gate.channelOrNull) {
                                    ExecutionChannel.Root -> R.string.temproot_channel_root
                                    ExecutionChannel.Shizuku -> R.string.temproot_channel_shizuku
                                    ExecutionChannel.InApp -> R.string.temproot_channel_inapp
                                    null -> R.string.temproot_channel_not_ready
                                },
                            )
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    // 有 root 时第一句就说明白「不需要 Shizuku」；没 root 时才讲 shell 域与 Shizuku
                    Text(
                        text = stringResource(
                            if (rootAvailable) {
                                R.string.temproot_channel_root_hint
                            } else {
                                R.string.temproot_shizuku_hint
                            },
                        ),
                        style = SettingsText.summary(),
                        color = if (rootAvailable) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                    )
                    // 已有 root 时「没装 / 没运行 / 没授权 Shizuku」不再是待处理项，不标红、不催办
                    val hintRes = if (rootAvailable) {
                        null
                    } else {
                        when (shizukuStatus) {
                            is ShizukuStatus.NotInstalled -> R.string.temproot_shizuku_install_hint
                            is ShizukuStatus.NotRunning -> R.string.temproot_shizuku_start_hint
                            is ShizukuStatus.PermissionDenied -> R.string.temproot_shizuku_denied_hint
                            is ShizukuStatus.Authorized -> null
                        }
                    }
                    if (hintRes != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(hintRes),
                            style = SettingsText.summary(),
                            // 能走到这里的只有「未安装 / 未运行 / 未授权」，就是需要处理的状态
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                    // ———— v2.7：内置 Shizuku 安装器 ————
                    // 没装的人不必先去商店 / 网页找包：assets 里就是官方 13.6.0，点一下走系统安装器。
                    // 已经有 root 时整块降级为「可选」：Root 通道根本不碰 Shizuku 的 binder。
                    if (rootAvailable) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.temproot_shizuku_optional),
                            style = SettingsText.summary(),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    ShizukuInstallBlock(
                        bundledVersion = bundledShizukuVersion,
                        bundledSize = bundledShizukuSize,
                        installedVersion = installedShizukuVersion,
                        busy = shizukuInstallBusy,
                        notice = shizukuInstallNotice,
                        onInstall = onInstallShizuku,
                        onOpenProject = onOpenShizukuProject,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 已授权 → 直接「打开 Shizuku」看授权列表；没安装 → 也跳应用商店；
                        // 装了但没运行 / 没授权 → 才是「授权 Shizuku」（Shizuku 会自己弹窗）
                        if (shizukuStatus.isAuthorized || shizukuStatus is ShizukuStatus.NotInstalled) {
                            TextButton(
                                text = stringResource(R.string.temproot_shizuku_open),
                                onClick = onOpenShizuku,
                            )
                        } else {
                            TextButton(
                                text = stringResource(R.string.temproot_shizuku_grant),
                                onClick = onRequestShizukuPermission,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            text = stringResource(R.string.temproot_shizuku_refresh),
                            onClick = onRefreshShizuku,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAllowInAppFallbackChange(!allowInAppFallback) },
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
                    // ———— v2.8（未发布）：无线调试（免装 Shizuku）————
                    // 整块的实现与状态机都在 com.machrui.devicestool.adbwireless；
                    // 这里只是通道卡的第三个入口，接入点保持一行调用。
                    WirelessAdbChannelBlock(
                        state = wirelessState,
                        discovering = wirelessDiscovering,
                        discoveredPort = wirelessPort,
                        onPair = onWirelessPair,
                        onConnect = onWirelessConnect,
                        onDisconnect = onWirelessDisconnect,
                        onDiscover = onWirelessDiscover,
                    )
                    if (!gate.isAllowed && !wirelessState.isConnected) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.temproot_channel_gate),
                            style = SettingsText.summary(),
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                }
            }

            // ———— 4. 操作 ————
            SmallTitle(text = stringResource(R.string.temproot_section_action))
            AppCard(modifier = Modifier.nextCard()) {
                Column(Modifier.padding(16.dp)) {
                    Button(
                        onClick = onStartClick,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        // 无线调试已连接（id 已验证 uid=2000）时也允许开始：走无线通道
                        enabled = canRun && (gate.isAllowed || wirelessState.isConnected) && !state.isBusy,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(stringResource(R.string.temproot_action_start), fontSize = 16.sp)
                    }
                    if (!canRun) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = when (readiness) {
                                is TempRootReadiness.NeedsPack ->
                                    stringResource(R.string.temproot_pack_needs_pack)

                                is TempRootReadiness.SourceOnly ->
                                    stringResource(R.string.temproot_pack_source_only)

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

            // ———— 5. 说明：为什么应用内执行多半停在「需要 shell 域」 ————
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

            // ———— 6. 日志 ————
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
                            .verticalScroll(logScroll),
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
            Spacer(Modifier.height(12.dp))
        }
    }

    // ———— 二次确认：官方 AppDialog（列出风险与后果）————
    AppDialog(
        show = confirmVisible,
        title = stringResource(R.string.temproot_confirm_title),
        summary = stringResource(R.string.temproot_confirm_summary),
        onDismissRequest = onDismissConfirm,
    ) {
        val dismiss = LocalAppDialogDismiss.current
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            listOf(
                R.string.temproot_confirm_risk_1,
                R.string.temproot_confirm_risk_2,
                R.string.temproot_confirm_risk_3,
                R.string.temproot_confirm_risk_4,
                R.string.temproot_confirm_risk_5,
            ).forEach { res ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(
                        text = "•",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.primary,
                    )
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
            // 主按钮整宽单独一行、取消放下面：`我已了解风险，开始` 这类长文案在并排两列里会被截断
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Button(
                    onClick = onConfirmStart,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(R.string.temproot_confirm_action), fontSize = 14.sp)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    text = stringResource(R.string.temproot_confirm_cancel),
                    onClick = { dismiss?.invoke() ?: onDismissConfirm() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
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

/** 「执行通道」卡的测试标记（截图用例按它裁图，别改字符串）。 */
internal const val CHANNEL_CARD_TAG: String = "temproot-channel-card"

/**
 * 内置 Shizuku 安装块（画在「执行通道」卡内部）。
 *
 * 三种呈现：
 *  - 没装：「内置 Shizuku 13.6.0 · 2.5 MB」+「安装 Shizuku」；
 *  - 装了、不比内置旧：「已安装 13.6.0」，不给按钮；
 *  - 装了、比内置旧：「已安装 13.5.0」+「可更新到 13.6.0」+「更新 Shizuku」。
 *
 * 说明行写明第三方来源（Apache-2.0 / Rikka），点它（或下面那行链接）打开项目主页——
 * 本应用只负责把官方包装上去，权限与运行状态都归 Shizuku 自己。
 */
@Composable
private fun ShizukuInstallBlock(
    bundledVersion: String,
    bundledSize: String,
    installedVersion: String?,
    busy: Boolean,
    notice: String?,
    onInstall: () -> Unit,
    onOpenProject: () -> Unit,
) {
    val updateAvailable = ShizukuInstaller.shouldOfferUpdate(installedVersion, bundledVersion)
    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                // 版本与体积在调用点拼成一个参数（资源里只留一个占位符）
                text = stringResource(
                    R.string.temproot_shizuku_bundled,
                    bundledVersion + " · " + bundledSize,
                ),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            // 装了才显示「已安装 x.y.z」：读不到 versionName（少见）时只说「已安装」
            if (installedVersion != null) {
                Text(
                    text = if (installedVersion.isBlank()) {
                        stringResource(R.string.temproot_shizuku_installed)
                    } else {
                        stringResource(R.string.temproot_shizuku_installed_version, installedVersion)
                    },
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (updateAvailable) {
                Text(
                    text = stringResource(R.string.temproot_shizuku_update_available, bundledVersion),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        }
        if (installedVersion == null || updateAvailable) {
            TextButton(
                text = stringResource(
                    if (installedVersion == null) {
                        R.string.temproot_shizuku_install
                    } else {
                        R.string.temproot_shizuku_update
                    },
                ),
                onClick = onInstall,
                enabled = !busy,
            )
        }
    }
    Text(
        text = stringResource(R.string.temproot_shizuku_license),
        style = SettingsText.summary(),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenProject() },
    )
    Text(
        text = ShizukuInstaller.PROJECT_URL,
        style = SettingsText.summary(),
        color = MiuixTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenProject() },
    )
    if (notice != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = notice,
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.primary,
        )
    }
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
