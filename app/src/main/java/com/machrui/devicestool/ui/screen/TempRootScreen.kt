package com.machrui.devicestool.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.temproot.AndroidDeviceFacts
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.TempRootFailureReason
import com.machrui.devicestool.temproot.TempRootLog
import com.machrui.devicestool.temproot.TempRootMatch
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootRunner
import com.machrui.devicestool.temproot.TempRootRunnerFactory
import com.machrui.devicestool.temproot.TempRootSession
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.TempRootStream
import com.machrui.devicestool.temproot.TempRootUnsupportedReason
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
 * 执行身份是**普通应用进程**。利用链的入口在 shell 域（uid 2000）——普通应用没有
 * `/dev/uhid` 与 tracefs 权限，所以直接在应用内跑通常会停在「需要 shell 域」，
 * 页面上会把这条限制写清楚（见 [TempRootPage] 的说明卡）。
 *
 * @param onBack 关闭本页
 * @param bottomPadding 底栏留白（由 MainScreen 下发）
 * @param onMessage Snackbar 提示（复制成功等）
 * @param factsOverride 单测/截图注入的设备事实；null = 生产，进入页面时读一次
 * @param runnerOverride 单测注入的执行器；null = 生产，真正点「开始」时才创建
 */
@Composable
fun TempRootScreen(
    onBack: () -> Unit = {},
    bottomPadding: Dp = 0.dp,
    onMessage: (String) -> Unit = {},
    factsOverride: DeviceFacts? = null,
    runnerOverride: TempRootRunner? = null,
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
    val scope = rememberCoroutineScope()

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

    fun startRun() {
        if (state.isBusy) return
        scope.launch {
            if (!session.beginCheck()) return@launch
            state = session.state
            push(TempRootLog.line(TempRootStream.App, "==== 检查设备兼容性 ===="))
            val supported = match as? TempRootMatch.Supported
            if (supported == null) {
                val reason = (match as TempRootMatch.Unsupported).reason
                session.fail(TempRootFailureReason.UnsupportedProfile, reason.name)
                state = session.state
                push(TempRootLog.line(TempRootStream.App, "不支持：" + reason.name + "，已拒绝执行"))
                return@launch
            }
            if (!session.beginRun(supported.profile.id)) return@launch
            state = session.state
            push(
                TempRootLog.line(
                    TempRootStream.App,
                    "==== 开始执行 " + supported.profile.id + " ====",
                ),
            )
            val outcome = withContext(Dispatchers.IO) {
                val runner = runnerOverride ?: TempRootRunnerFactory.create(context)
                runner.execute(supported.profile) { stream, text ->
                    push(TempRootLog.line(stream, text))
                }
            }
            when (outcome) {
                is TempRootState.Succeeded -> session.succeed(outcome.rootIdLine)
                is TempRootState.Failed -> session.fail(outcome.reason, outcome.detail)
                else -> Unit
            }
            state = session.state
            val tail = when (val s = state) {
                is TempRootState.Succeeded -> "成功：uid=0（临时 root，重启失效）"
                is TempRootState.Failed -> "失败：" + s.reason.name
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
    )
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
) {
    val supported = match as? TempRootMatch.Supported
    val profile = match.profileOrNull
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

            // ———— 2. 设备与兼容性 ————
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
                // 匹配结论：支持 = 主色 + profile 名；不支持 = 错误色 + 具体原因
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
                                if (supported != null) {
                                    R.string.temproot_match_supported
                                } else {
                                    R.string.temproot_match_unsupported
                                },
                            ),
                            style = SettingsText.title(),
                            color = if (supported != null) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.error
                            },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = when (match) {
                            is TempRootMatch.Supported -> match.profile.label
                            is TempRootMatch.Unsupported ->
                                stringResource(unsupportedReasonText(match.reason))
                        },
                        style = SettingsText.summary(),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            // ———— 3. 操作 ————
            SmallTitle(text = stringResource(R.string.temproot_section_action))
            AppCard(modifier = Modifier.nextCard()) {
                Column(Modifier.padding(16.dp)) {
                    Button(
                        onClick = onStartClick,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        enabled = supported != null && !state.isBusy,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(stringResource(R.string.temproot_action_start), fontSize = 16.sp)
                    }
                    if (supported == null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.temproot_unsupported_hint),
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

            // ———— 4. 说明：为什么应用内执行多半停在「需要 shell 域」 ————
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

            // ———— 5. 日志 ————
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

/** 不支持原因 → 文案。 */
private fun unsupportedReasonText(reason: TempRootUnsupportedReason): Int = when (reason) {
    TempRootUnsupportedReason.EmptyKernel -> R.string.temproot_reason_empty_kernel
    TempRootUnsupportedReason.UnknownKernel -> R.string.temproot_reason_unknown_kernel
    TempRootUnsupportedReason.DeviceMismatch -> R.string.temproot_reason_device_mismatch
    TempRootUnsupportedReason.PlatformMismatch -> R.string.temproot_reason_platform_mismatch
    TempRootUnsupportedReason.NoPackagedBinary -> R.string.temproot_reason_no_binary
    TempRootUnsupportedReason.UnsupportedPageSize -> R.string.temproot_reason_page_size
    TempRootUnsupportedReason.UnsupportedAbi -> R.string.temproot_reason_abi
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
