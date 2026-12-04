package com.machrui.devicestool.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.SeamlessNavigationState
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import com.machrui.devicestool.ui.util.rememberSeamlessRow
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 底栏第二项「功能」：原主页「快捷操作」卡里的五个入口，按「刷写 / 工具」两组排布。
 *
 *  - 刷写：分区（刷写 + 备份）/ AK3 内核 / USB 刷写；
 *  - 工具：终端 / ROM 查询 / 开发者选项 / 临时 Root / RAM/ROM 厂商。
 *
 * 五个入口都走功能页覆盖层（MainScreen 的 `when (overlayPage)`），且**每一个都登记成
 * 「一镜到底」的转场源**（[rememberSeamlessRow]）：点下去时那一行原地长成整页，
 * 关掉时又缩回那一行——与原来从主页快捷行进入时的动效完全一致。
 *
 * @param bottomPadding 底栏高度（由 MainScreen 下发）；底栏浮在内容之上，故再多留 16dp
 * @param seamless 一镜到底的转场状态；null = 设置里关掉了无缝动画，行就不登记源
 */
@Composable
fun FeaturesScreen(
    bottomPadding: Dp = 0.dp,
    seamless: SeamlessNavigationState? = null,
    onOpenPartitions: () -> Unit = {},
    onOpenKernel: () -> Unit = {},
    onOpenFastboot: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onOpenRomQuery: () -> Unit = {},
    onOpenDeveloperOptions: () -> Unit = {},
    onOpenTempRoot: () -> Unit = {},
    onOpenHwProbe: () -> Unit = {},
) {
    PageScaffold(
        title = stringResource(R.string.tab_features),
        subtitle = stringResource(R.string.subtitle_features),
        // 悬浮胶囊底栏浮在内容之上：底部多留 16dp，滚到底时最后一行不被压住
        extraBottomPadding = bottomPadding + 16.dp,
    ) {
        pageColumn {
            Spacer(Modifier.height(12.dp))
            // 页面号与 MainScreen 的 `when (overlayPage)` 分支一一对应：
            // 1 分区（刷写 / 备份）/ 2 AK3 内核 / 3 USB 刷写 / 4 终端 / 5 ROM 查询 / 6 日志 /
            // 7 开发者选项 / 8 临时 Root / 9 RAM/ROM 厂商。
            val cardColor = MiuixTheme.colorScheme.surface
            val radius = CardDefaults.CornerRadius

            SmallTitle(text = stringResource(R.string.features_section_flash))
            AppCard(modifier = Modifier.nextCard()) {
                val partitionsRow = rememberSeamlessRow(1, radius, cardColor, seamless, onClick = onOpenPartitions)
                val kernelRow = rememberSeamlessRow(2, radius, cardColor, seamless, onClick = onOpenKernel)
                val fastbootRow = rememberSeamlessRow(3, radius, cardColor, seamless, onClick = onOpenFastboot)
                Box(partitionsRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.tab_partition),
                        summary = stringResource(R.string.subtitle_partition),
                        onClick = partitionsRow.onClick,
                    )
                }
                Box(kernelRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.tab_kernel),
                        summary = stringResource(R.string.subtitle_kernel),
                        onClick = kernelRow.onClick,
                    )
                }
                Box(fastbootRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.tab_fastboot),
                        summary = stringResource(R.string.fastboot_subtitle),
                        onClick = fastbootRow.onClick,
                    )
                }
            }

            SmallTitle(text = stringResource(R.string.features_section_tools))
            AppCard(modifier = Modifier.nextCard()) {
                val terminalRow = rememberSeamlessRow(4, radius, cardColor, seamless, onClick = onOpenTerminal)
                val romQueryRow = rememberSeamlessRow(5, radius, cardColor, seamless, onClick = onOpenRomQuery)
                // 开发者选项：从设置页搬过来的一页（原「开发者选项」卡片整块挪到 7 号功能页），
                // 同样登记成转场源，点下去由这一行放大成整页。
                val developerRow = rememberSeamlessRow(
                    7,
                    radius,
                    cardColor,
                    seamless,
                    onClick = onOpenDeveloperOptions,
                )
                // 临时 Root（可选高级功能）：工具组最后一行，同样登记成转场源
                val tempRootRow = rememberSeamlessRow(
                    8,
                    radius,
                    cardColor,
                    seamless,
                    onClick = onOpenTempRoot,
                )
                Box(terminalRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.tab_terminal),
                        summary = stringResource(R.string.subtitle_terminal),
                        onClick = terminalRow.onClick,
                    )
                }
                Box(romQueryRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.rom_query_title),
                        summary = stringResource(R.string.rom_query_entry_summary),
                        onClick = romQueryRow.onClick,
                    )
                }
                Box(developerRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.section_developer),
                        summary = stringResource(R.string.dev_entry_summary),
                        onClick = developerRow.onClick,
                    )
                }
                // RAM/ROM 厂商（只读探测）：工具组最后一行，同样登记成转场源
                val hwProbeRow = rememberSeamlessRow(
                    9,
                    radius,
                    cardColor,
                    seamless,
                    onClick = onOpenHwProbe,
                )
                Box(tempRootRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.temproot_title),
                        summary = stringResource(R.string.temproot_subtitle),
                        onClick = tempRootRow.onClick,
                    )
                }
                Box(hwProbeRow.modifier) {
                    ArrowPreference(
                        title = stringResource(R.string.hwprobe_title),
                        summary = stringResource(R.string.hwprobe_entry_summary),
                        onClick = hwProbeRow.onClick,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
