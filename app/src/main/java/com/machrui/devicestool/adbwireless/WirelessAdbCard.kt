package com.machrui.devicestool.adbwireless

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
 * 显示的四态与 [WirelessAdbState] 一一对应（未配对 / 已配对 / 已连接 / 失败），
 * 所有按钮的可用性由状态派生（见 [WirelessAdbState.isBusy] 等），不在 UI 里另存布尔量。
 *
 * @param state 当前状态（页面从 [WirelessAdbSession.state] 订阅）
 * @param discovering 是否正在 mDNS 自动发现端口
 * @param discoveredPort 自动发现到的端口（用于回填输入框）
 * @param onPair (配对地址, 6 位配对码)
 * @param onConnect (连接地址)
 * @param onDiscover (true = 找配对端口, false = 找连接端口)
 */
@Composable
fun WirelessAdbChannelBlock(
    state: WirelessAdbState,
    discovering: Boolean = false,
    discoveredPort: Int? = null,
    onPair: (String, String) -> Unit = { _, _ -> },
    onConnect: (String) -> Unit = {},
    onDisconnect: () -> Unit = {},
    onDiscover: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val pairAddress = rememberTextFieldState("")
    val pairCode = rememberTextFieldState("")
    val connectAddress = rememberTextFieldState("")

    // 自动发现到的端口回填到两个输入框（用户仍可手改）
    LaunchedEffect(discoveredPort) {
        val port = discoveredPort ?: return@LaunchedEffect
        val text = WirelessAdbEndpoint.LOOPBACK + ":" + port
        pairAddress.setTextAndPlaceCursorAtEnd(text)
        connectAddress.setTextAndPlaceCursorAtEnd(text)
    }

    val busy = state.isBusy
    var lastPairAddress by remember { mutableStateOf("") }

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

        Spacer(Modifier.height(8.dp))
        TextField(
            state = pairAddress,
            lineLimits = TextFieldLineLimits.SingleLine,
            enabled = !busy,
            label = stringResource(R.string.adbwireless_pair_address),
            useLabelAsPlaceholder = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            state = pairCode,
            lineLimits = TextFieldLineLimits.SingleLine,
            enabled = !busy,
            label = stringResource(R.string.adbwireless_pair_code),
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
                enabled = !busy,
                onClick = {
                    val address = pairAddress.text.toString()
                    lastPairAddress = address
                    onPair(address, pairCode.text.toString())
                },
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                text = stringResource(
                    if (discovering) R.string.adbwireless_discovering else R.string.adbwireless_discover,
                ),
                enabled = !discovering,
                onClick = { onDiscover(true) },
            )
        }

        Spacer(Modifier.height(6.dp))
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
            Spacer(Modifier.weight(1f))
            TextButton(
                text = stringResource(
                    if (discovering) R.string.adbwireless_discovering else R.string.adbwireless_discover,
                ),
                enabled = !discovering,
                onClick = { onDiscover(false) },
            )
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
