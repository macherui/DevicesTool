package com.mahcrui.devicestool.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mahcrui.devicestool.R
import com.mahcrui.devicestool.flash.DeveloperKeys
import com.mahcrui.devicestool.flash.DeveloperOptionsState
import com.mahcrui.devicestool.flash.DeveloperSettings
import com.mahcrui.devicestool.flash.SwitchOutcome
import com.mahcrui.devicestool.flash.SwitchSnapshot
import com.mahcrui.devicestool.flash.readDeveloperOptions
import com.mahcrui.devicestool.ui.component.GroupCard
import com.mahcrui.devicestool.ui.component.SettingRow
import com.mahcrui.devicestool.ui.component.SettingsRowPadding
import com.mahcrui.devicestool.ui.component.SettingsText
import com.mahcrui.devicestool.ui.util.PageScaffold
import com.mahcrui.devicestool.ui.util.pageColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 开发者选项页（从设置页搬到「功能」页的独立一页）。
 *
 * 内容与搬来之前**逐行相同**：开发者选项 / USB 调试 / 无线调试三个官方开关 + 重启 adbd，
 * 无 root 时整块开关禁用并在卡片顶部提示。只换宿主页面（原来是设置页底部的一张卡，
 * 现在是覆盖层里的一整页），读写 / 读回校验 / 回弹逻辑一行未改。
 *
 * @param onBack 关闭本页（回到「功能」页那一行）
 * @param rootAvailable 是否已授予 root：没有时开关禁用，但当前值照常显示（读不需要 root）
 * @param onMessage 用 Snackbar 报一条结果（写入成功 / 失败原因 / 需要 root）
 * @param devSettingsOverride 开发者选项的实现（单测注入假执行器用）；null = 生产，内部自己建
 */
@Composable
fun DeveloperOptionsScreen(
    onBack: () -> Unit = {},
    rootAvailable: Boolean = false,
    onMessage: (String) -> Unit = {},
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    devSettingsOverride: DeveloperSettings? = null,
) {
    // ———— 开发者选项：用 root 强制打开系统开关（settings put）————
    // 读：进入页面时读一次真实值。普通应用身份能读到就先用它，读不到再走 su（DeveloperSettings.read
    //     会把两条通道都试过）——所以**没有 root 也能显示当前状态**，只有写入才真的需要 root。
    // 写：必须 root，写完立刻读回校验；校验不过就说明这次写入没落地（ROM 只读 / 被屏蔽），
    //     开关回弹到真实值，并用 Snackbar 说明具体原因。
    // rootAvailable 套一层 rememberUpdatedState：它可能在本次组合之后才从「检测中」变成「已授权」，
    // 直接捕获参数会让 DeveloperSettings 永远看着旧的 false。
    val devRoot by rememberUpdatedState(rootAvailable)
    // 生产路径内部建一个；单测注入带假执行器的实例时，页面逻辑完全同一套
    val productionDevSettings = remember { DeveloperSettings(rootAvailable = { devRoot }) }
    val devSettings = devSettingsOverride ?: productionDevSettings
    val devScope = rememberCoroutineScope()
    var devOptions by remember { mutableStateOf(DeveloperOptionsState()) }
    var devBusy by remember { mutableStateOf(false) }

    // 带占位符的结果文案在协程里用 Context.getString(id, 参数) 填参：
    // stringResource 必须在组合期就把参数定下来，而参数（真正写下去的 key、命令输出）要等命令跑完才知道。
    // 注意不要写成裸的 stringResource(R.string.dev_write_* )——占位符会原样显示在 Snackbar 里，
    // StringPlaceholderAuditTest 也正是挡这个的。
    val devContext = LocalContext.current

    LaunchedEffect(Unit) {
        // 进页面读一次三个开关的真实值。**不枚举 settings 表、不做任何 key 探测**：
        // 三个 key 是固定的 AOSP 全局项，读 3 次 settings get 就够（写入后也只重新读这 3 个）。
        devOptions = withContext(Dispatchers.IO) { readDeveloperOptions(devSettings) }
    }

    /**
     * 把一次写入的结果报给用户；失败文案里带的是命令原样输出，够定位。
     *
     * @param okRes 成功文案的资源 id
     * @param okArg 成功文案的参数（真正写下去的那个 key，如 global/adb_enabled）
     */
    fun reportDevOutcome(outcome: SwitchOutcome, okRes: Int, okArg: String = "") {
        when (outcome) {
            is SwitchOutcome.Ok -> onMessage(devContext.getString(okRes, okArg))
            is SwitchOutcome.NeedsRoot -> onMessage(devContext.getString(R.string.dev_write_needs_root))
            is SwitchOutcome.Failed -> onMessage(devContext.getString(R.string.dev_write_failed, outcome.message))
        }
    }

    /**
     * 三个开关共用的写入流程：先把开关乐观拨到目标值（跟手）→ 后台写 + 读回校验 →
     * 用**真实读回值**覆盖本地状态。失败时这一步就是「回弹」，不需要额外的还原逻辑。
     */
    fun runDevToggle(
        desired: Boolean,
        setLocal: (DeveloperOptionsState, Boolean) -> DeveloperOptionsState,
        action: () -> SwitchOutcome,
    ) {
        if (devBusy) return
        devBusy = true
        devOptions = setLocal(devOptions, desired)
        devScope.launch {
            val outcome = withContext(Dispatchers.IO) { action() }
            devOptions = withContext(Dispatchers.IO) { readDeveloperOptions(devSettings) }
            devBusy = false
            // 成功文案带上真正写下去的那个 key（如 global/adb_enabled）
            val written = (outcome as? SwitchOutcome.Ok)?.key?.qualified.orEmpty()
            reportDevOutcome(outcome, R.string.dev_write_ok, written)
        }
    }

    PageScaffold(
        title = stringResource(R.string.section_developer),
        subtitle = stringResource(R.string.dev_screen_subtitle),
        // 顶栏返回箭头回到「功能」页（与其它功能页一致）
        onBack = onBack,
        extraBottomPadding = bottomPadding,
    ) {
        pageColumn {
            // 三个官方开关（开发者选项 / USB 调试 / 无线调试）+ 一个「重启 adbd」，一共四行。
            // 没有 root 时整块卡片照常显示（状态读得到），
            // 只是开关禁用、卡片顶部多一行「需要 root 权限才能修改」。
            GroupCard {
                if (!rootAvailable) {
                    Text(
                        text = stringResource(R.string.dev_root_required),
                        style = SettingsText.summary(),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(SettingsRowPadding),
                    )
                }
                DevSwitchRow(
                    title = stringResource(R.string.dev_options_toggle),
                    summary = stringResource(R.string.dev_switch_summary),
                    checked = devOptions.development.checked,
                    enabled = rootAvailable && !devBusy,
                    valueText = devValueText(devOptions.development.raw),
                    onCheckedChange = { desired ->
                        runDevToggle(
                            desired = desired,
                            setLocal = { state, on ->
                                state.copy(development = SwitchSnapshot(if (on) "1" else "0", on))
                            },
                            action = { devSettings.setEnabled(DeveloperKeys.developmentSettings, desired) },
                        )
                    },
                )
                DevSwitchRow(
                    title = stringResource(R.string.dev_usb_debugging_toggle),
                    summary = stringResource(R.string.dev_switch_summary),
                    checked = devOptions.usbDebugging.checked,
                    enabled = rootAvailable && !devBusy,
                    valueText = devValueText(devOptions.usbDebugging.raw),
                    onCheckedChange = { desired ->
                        runDevToggle(
                            desired = desired,
                            setLocal = { state, on ->
                                state.copy(usbDebugging = SwitchSnapshot(if (on) "1" else "0", on))
                            },
                            action = { devSettings.setEnabled(DeveloperKeys.usbDebugging, desired) },
                        )
                    },
                )
                // 无线调试（adb_wifi_enabled，global）：真机上确实存在，读写与 USB 调试完全同一套流程
                DevSwitchRow(
                    title = stringResource(R.string.dev_wifi_debugging_toggle),
                    summary = stringResource(R.string.dev_wifi_debugging_summary),
                    checked = devOptions.wifiDebugging.checked,
                    enabled = rootAvailable && !devBusy,
                    valueText = devValueText(devOptions.wifiDebugging.raw),
                    onCheckedChange = { desired ->
                        runDevToggle(
                            desired = desired,
                            setLocal = { state, on ->
                                state.copy(wifiDebugging = SwitchSnapshot(if (on) "1" else "0", on))
                            },
                            action = { devSettings.setEnabled(DeveloperKeys.wifiDebugging, desired) },
                        )
                    },
                )
                // 改了 adb_enabled 之后，部分 ROM 的 adbd 不会自己重读，需要重启一次才真的生效
                SettingRow(
                    title = stringResource(R.string.dev_restart_adbd),
                    summary = stringResource(R.string.dev_restart_adbd_summary),
                    enabled = rootAvailable && !devBusy,
                    onClick = {
                        if (!devBusy) {
                            devBusy = true
                            devScope.launch {
                                val outcome = withContext(Dispatchers.IO) { devSettings.restartAdbd() }
                                devBusy = false
                                reportDevOutcome(outcome, R.string.dev_restart_adbd_ok)
                            }
                        }
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * 开发者选项里的一行开关：官方 [SwitchPreference] + 下面一行「当前真实值」小字。
 *
 * 值那一行不是装饰：写入被 ROM 静默丢掉、或者没有 root 时，开关会回弹，
 * 这一行就是「系统里现在到底是什么」的唯一凭据（也方便和 `adb shell settings get` 对照）。
 */
@Composable
private fun DevSwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    valueText: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SwitchPreference(
            checked = checked,
            onCheckedChange = onCheckedChange,
            title = title,
            summary = summary,
            enabled = enabled,
            insideMargin = SettingsRowPadding,
        )
        // 整行禁用（无 root）时这几行也跟着变淡，否则「标题灰、读数黑」看起来像两套状态
        val valueAlpha = if (enabled) 1f else 0.45f
        Text(
            text = stringResource(R.string.dev_current_value, valueText),
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = valueAlpha),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp),
        )
        Spacer(Modifier.height(10.dp))
    }
}

/** 「当前真实值」的展示文本：1 / 0 / 未知。 */
@Composable
private fun devValueText(raw: String?): String = when (raw) {
    "1" -> "1"
    "0" -> "0"
    else -> stringResource(R.string.dev_value_unknown)
}
