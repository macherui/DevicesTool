package com.machrui.devicestool.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.util.AppDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference

/** 重启目标：标签文案 + 传给引擎的重启原因。 */
private val REBOOT_OPTIONS = listOf(
    R.string.reboot_system to "",
    R.string.reboot_recovery to "recovery",
    R.string.reboot_bootloader to "bootloader",
    R.string.reboot_edl to "edl",
)

/**
 * 重启弹窗：外壳是官方 [AppDialog]（OS4 玻璃对话框 / OS3 窗口对话框），
 * 选项用官方 [ArrowPreference]，不再自绘玻璃面板与阴影。
 */
/** 顶栏的重启入口图标（官方图标集，替代原先自绘的矢量）。 */
@Composable
fun RebootIcon(tint: Color, modifier: Modifier = Modifier) {
    Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
        contentDescription = null,
        tint = tint,
        modifier = modifier,
    )
}

@Composable
fun RebootDialog(
    onDismiss: () -> Unit,
    onReboot: (String) -> Unit,
) {
    AppDialog(
        show = true,
        title = stringResource(R.string.reboot_title),
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth()) {
            REBOOT_OPTIONS.forEach { (labelRes, reason) ->
                ArrowPreference(
                    title = stringResource(labelRes),
                    onClick = {
                        onDismiss()
                        onReboot(reason)
                    },
                )
            }
        }
    }
}
