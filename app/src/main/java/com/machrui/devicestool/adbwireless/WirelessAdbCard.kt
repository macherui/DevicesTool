package com.machrui.devicestool.adbwireless

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.component.InfoRow
import com.machrui.devicestool.ui.component.RowDivider
import com.machrui.devicestool.ui.component.SettingsText
import com.machrui.devicestool.ui.util.AppBottomSheet
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.LocalAppDialogDismiss
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「执行通道」卡里的**第三个选项**：无线调试（免装 Shizuku）。
 *
 * 为什么做成一个独立 composable 而不是塞进 TempRootScreen 的 UI 里：
 *  - 页面那个文件已经很长（1400+ 行），且此刻另一个通道（root）正在改它；
 *    把整块逻辑收在自己的包里，接入点只是页面里**一行调用**，冲突面最小；
 *  - 截图 / 单测可以直接渲染这个块，不需要构造整个页面。
 *
 * ## 配对不再「就地填码」（v2.8 改法）
 *
 * 系统的「使用配对码配对设备」是一张系统浮层，浮层关掉配对端口就没了。所以：
 * 点「配对」只做一件事 —— 校验端口、发通知（见 [WirelessPairingService]），
 * **配对码输入框放到通知里**：用户抄完码，下拉通知栏点那条通知回到本应用，
 * 页面识别到 [PairingPromptState.AwaitingCode] 才把这个弹框打开。
 *
 * 端口仍然**手填**（也保留手工改连接端口）：不再做 mDNS 自动扫描 / 发现。
 *
 * @param state 当前无线调试状态（页面从 [WirelessAdbSession.state] 订阅）
 * @param prompt 通知式配对的状态（页面从 [WirelessPairingService.prompt] 订阅）
 * @param notificationsEnabled 通知是否可用（API 33+ 未授权 POST_NOTIFICATIONS 时为 false，
 *   此时只能点下面的「输入配对码」按钮，页面会额外给一句说明）
 * @param codeDialogVisible 配对码弹框是否打开（由页面控制：ON_RESUME 时打开）
 * @param onRequestPairing (配对地址) —— 只发通知，不弹框
 * @param onSubmitPairingCode (6 位配对码)
 * @param onCancelPairing 取消本次配对（撤通知）
 * @param onOpenCodeDialog 用户主动点「输入配对码」
 * @param onDismissCodeDialog 关掉弹框
 * @param onConnect (连接地址)
 */
@Composable
fun WirelessAdbChannelBlock(
    state: WirelessAdbState,
    prompt: PairingPromptState = PairingPromptState.Idle,
    notificationsEnabled: Boolean = true,
    codeDialogVisible: Boolean = false,
    onRequestPairing: (String) -> Unit = {},
    onSubmitPairingCode: (String) -> Unit = {},
    onCancelPairing: () -> Unit = {},
    onOpenCodeDialog: () -> Unit = {},
    onDismissCodeDialog: () -> Unit = {},
    onConnect: (String) -> Unit = {},
    onDisconnect: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val pairAddress = rememberTextFieldState("")
    val connectAddress = rememberTextFieldState("")

    val busy = state.isBusy
    val waitingCode = prompt is PairingPromptState.AwaitingCode

    Column(modifier = modifier.testTag(WIRELESS_ADB_BLOCK_TAG)) {
        Spacer(Modifier.height(8.dp))
        RowDivider()
        Spacer(Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.adbwireless_title),
            style = SettingsText.title(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.adbwireless_guide),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))

        InfoRow(
            label = stringResource(R.string.adbwireless_state),
            value = stringResource(wirelessStateText(state)),
        )
        val connected = state as? WirelessAdbState.Connected
        InfoRow(
            label = stringResource(R.string.adbwireless_identity),
            value = connected?.identity ?: stringResource(R.string.adbwireless_identity_pending),
        )

        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.adbwireless_proof_title),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        // 证明行用等宽字：uid=2000(shell) 是这条通道唯一的"我确实拿到 shell"的证据
        Text(
            text = connected?.identity ?: "—",
            style = SettingsText.summary().copy(
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                fontSize = 12.sp,
            ),
            color = if (connected != null) {
                MiuixTheme.colorScheme.primary
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
        )

        // ———— 1. 配对：手填配对端口 → 发通知 ————
        Spacer(Modifier.height(8.dp))
        TextField(
            state = pairAddress,
            lineLimits = TextFieldLineLimits.SingleLine,
            enabled = !busy && !waitingCode,
            label = stringResource(R.string.adbwireless_pair_address),
            useLabelAsPlaceholder = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(
                text = stringResource(
                    if (state is WirelessAdbState.Pairing) {
                        R.string.adbwireless_pairing
                    } else {
                        R.string.adbwireless_pair
                    },
                ),
                enabled = !busy && !waitingCode,
                onClick = { onRequestPairing(pairAddress.text.toString()) },
            )
            Spacer(Modifier.weight(1f))
            // 通知式配对的显式入口：通知被关掉、或用户懒得上通知栏时走这里
            if (waitingCode) {
                TextButton(
                    text = stringResource(R.string.adbwireless_code_dialog_open),
                    onClick = onOpenCodeDialog,
                )
            }
        }

        // 通知已发 → 明确告诉用户"浮层别关，去通知栏点一下"
        if (waitingCode) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.adbwireless_pair_hint_notification),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.primary,
            )
            if (!notificationsEnabled) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.adbwireless_notifications_disabled),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
            }
        }

        // ———— 2. 连接（端口同样手填，不再自动扫描）————
        Spacer(Modifier.height(8.dp))
        TextField(
            state = connectAddress,
            lineLimits = TextFieldLineLimits.SingleLine,
            enabled = !busy,
            label = stringResource(R.string.adbwireless_connect_address),
            useLabelAsPlaceholder = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (state is WirelessAdbState.Connected) {
                TextButton(
                    text = stringResource(R.string.adbwireless_disconnect),
                    onClick = onDisconnect,
                )
            } else {
                TextButton(
                    text = stringResource(
                        if (state is WirelessAdbState.Connecting) {
                            R.string.adbwireless_connecting
                        } else {
                            R.string.adbwireless_connect
                        },
                    ),
                    enabled = !busy,
                    onClick = { onConnect(connectAddress.text.toString()) },
                )
            }
        }

        if (state is WirelessAdbState.Failed) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(wirelessErrorText(state.error)),
                style = SettingsText.summary(),
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.error,
            )
            if (state.detail.isNotBlank()) {
                Text(
                    text = WirelessAdbRedaction.redactPairingLine(state.detail),
                    style = SettingsText.summary().copy(fontSize = 11.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        if (state is WirelessAdbState.Connected) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.adbwireless_connected_hint),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.primary,
            )
        } else {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.adbwireless_start_hint),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.adbwireless_privacy),
            style = SettingsText.summary().copy(fontSize = 11.sp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(bottom = 2.dp),
        )
    }

    // ———— 配对码输入框（通知点回来 / 主动点「输入配对码」时打开）————
    if (codeDialogVisible) {
        PairingCodeDialog(
            port = (prompt as? PairingPromptState.AwaitingCode)?.port,
            onConfirm = onSubmitPairingCode,
            onCancel = { onDismissCodeDialog() },
        )
    }
}

/**
 * 配对码输入弹层（官方 [AppBottomSheet]，从底部展开）。
 *
 * 只做三件事：收 6 位码、确认、取消；校验仍在 [WirelessAdbPairingCode]（纯 JVM 单测覆盖），
 * 这里不重复实现一遍规则（否则两处规则迟早会不一致）。
 */
@Composable
private fun PairingCodeDialog(
    port: Int?,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val code = rememberTextFieldState("")
    AppBottomSheet(
        show = true,
        title = stringResource(R.string.adbwireless_code_dialog_title),
        summary = if (port != null) {
            stringResource(R.string.adbwireless_code_dialog_summary, port)
        } else {
            stringResource(R.string.adbwireless_code_dialog_summary_noport)
        },
        onDismissRequest = onCancel,
        modifier = Modifier.testTag(WIRELESS_ADB_CODE_DIALOG_TAG),
    ) {
        // 「取消」走官方弹层的关闭请求：先播退场动画，播完才回调 onCancel（与模式弹层同一套）。
        // 改动前这个 dismiss 是在弹层**外面**读的（恒为 null），「取消」直接调 onCancel → 页面整块摘掉弹层。
        val dismiss = LocalAppDialogDismiss.current
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            TextField(
                state = code,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.adbwireless_pair_code),
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onConfirm(code.text.toString()) },
                modifier = Modifier.fillMaxWidth().height(44.dp),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(R.string.adbwireless_code_dialog_confirm), fontSize = 14.sp)
            }
            TextButton(
                text = stringResource(R.string.adbwireless_code_dialog_cancel),
                onClick = { dismiss?.invoke() ?: onCancel() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 状态 → 文案。 */
internal fun wirelessStateText(state: WirelessAdbState): Int = when (state) {
    is WirelessAdbState.NotPaired -> R.string.adbwireless_state_not_paired
    is WirelessAdbState.Pairing -> R.string.adbwireless_state_pairing
    is WirelessAdbState.Paired -> R.string.adbwireless_state_paired
    is WirelessAdbState.Connecting -> R.string.adbwireless_state_connecting
    is WirelessAdbState.Connected -> R.string.adbwireless_state_connected
    is WirelessAdbState.Failed -> R.string.adbwireless_state_failed
}

/** 错误分类 → 文案（每一类都给具体原因，不用"未知错误"糊过去）。 */
internal fun wirelessErrorText(error: WirelessAdbError): Int = when (error) {
    WirelessAdbError.AddressMissing -> R.string.adbwireless_error_address_missing
    WirelessAdbError.AddressMalformed -> R.string.adbwireless_error_address_malformed
    WirelessAdbError.PortOutOfRange -> R.string.adbwireless_error_port_out_of_range
    WirelessAdbError.PairingCodeMalformed -> R.string.adbwireless_error_pairing_code_malformed
    WirelessAdbError.UnsupportedAndroid -> R.string.adbwireless_error_unsupported_android
    WirelessAdbError.AbiUnsupported -> R.string.adbwireless_error_abi_unsupported
    WirelessAdbError.NativeUnavailable -> R.string.adbwireless_error_native_unavailable
    WirelessAdbError.TlsExporterUnavailable -> R.string.adbwireless_error_tls_exporter
    WirelessAdbError.KeystoreFailed -> R.string.adbwireless_error_keystore
    WirelessAdbError.PortUnreachable -> R.string.adbwireless_error_port_unreachable
    WirelessAdbError.PairingCodeRejected -> R.string.adbwireless_error_pairing_code_rejected
    WirelessAdbError.PairingRefused -> R.string.adbwireless_error_pairing_refused
    WirelessAdbError.TlsFailed -> R.string.adbwireless_error_tls_failed
    WirelessAdbError.AuthRejected -> R.string.adbwireless_error_auth_rejected
    WirelessAdbError.ShellUnavailable -> R.string.adbwireless_error_shell
    WirelessAdbError.SelinuxDenied -> R.string.adbwireless_error_selinux
    WirelessAdbError.Timeout -> R.string.adbwireless_error_timeout
    WirelessAdbError.ConnectionLost -> R.string.adbwireless_error_connection_lost
    WirelessAdbError.Unknown -> R.string.adbwireless_error_unknown
}

/** 块级测试标记（截图用例按它裁图）。 */
const val WIRELESS_ADB_BLOCK_TAG: String = "temproot-wireless-adb-block"

/** 配对码弹框的测试标记（截图用例按它裁图）。 */
const val WIRELESS_ADB_CODE_DIALOG_TAG: String = "temproot-wireless-adb-code-dialog"
