package com.machrui.devicestool.ui.screen

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.flash.BootloaderInfo
import com.machrui.devicestool.flash.BootloaderState
import com.machrui.devicestool.flash.RootUiState
import com.machrui.devicestool.hwprobe.HwProbeSummary
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import com.machrui.devicestool.ui.theme.isInDarkTheme

/**
 * 主页：顶部一张状态「英雄卡」，下面按 SmallTitle 分组，只留「设备信息」一组卡片。
 *
 * 原来这里的「快捷操作」卡（分区刷写 / 内核·Dtbo / USB 刷写 / 终端 / ROM 查询）
 * 已经整块搬到新的「功能」页（[FeaturesScreen]）：主页只负责状态与设备信息，
 * 功能入口统一由底栏第二项进入。
 *
 * 版式对齐 HyperMusicCover 的 HomePage：hero 卡 → 分区标题 → 卡片行列，间距统一走
 * [nextCard]（左右 12、下方 12），不再夹杂自定义间距。
 */
@Composable
fun HomeScreen(
    rootState: RootUiState,
    /** Bootloader 解锁状态（无 root 也能读；null = 还没探测完）。 */
    bootloader: BootloaderInfo? = null,
    partitionCount: Int,
    hasRustEngine: Boolean,
    appVersion: String,
    /** RAM/ROM 厂商摘要（两个厂商名都拿不到时为 null，整行不显示）。 */
    hwSummary: HwProbeSummary? = null,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    topBarActions: @Composable RowScope.() -> Unit = {},
) {
    PageScaffold(
        title = stringResource(R.string.app_name),
        subtitle = stringResource(R.string.subtitle_home),
        // 悬浮胶囊底栏浮在内容之上，底部再多留 16dp：滚到底时最后一行能完整落在底栏上方，
        // 不会被压住。
        extraBottomPadding = bottomPadding + 16.dp,
        actions = topBarActions,
    ) {
        pageColumn {
            Spacer(Modifier.height(12.dp))
            StatusCard(
                rootState = rootState,
                bootloader = bootloader,
                appVersion = appVersion,
                hasRustEngine = hasRustEngine,
                modifier = Modifier.nextCard(),
            )

            SmallTitle(text = stringResource(R.string.home_device_info))
            AppCard(modifier = Modifier.nextCard()) {
                InfoRow(stringResource(R.string.info_model), deviceModel())
                InfoRow(
                    stringResource(R.string.info_android),
                    "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                )
                InfoRow(stringResource(R.string.info_kernel), kernelVersion())
                // Bootloader 解锁状态：无 root 也能读，是「能不能刷分区」的前置条件
                InfoRow(stringResource(R.string.info_bootloader), bootloaderText(bootloader))
                InfoRow(stringResource(R.string.info_abi), Build.SUPPORTED_ABIS.joinToString(", "))
                InfoRow(
                    stringResource(R.string.info_partitions),
                    if (partitionCount > 0) {
                        stringResource(R.string.info_partitions_count, partitionCount)
                    } else {
                        stringResource(R.string.info_unknown)
                    },
                )
                // RAM/ROM 厂商摘要：两个厂商名都拿不到时整行不显示
                val hw = hwSummary
                if (hw != null) {
                    InfoRow(
                        stringResource(R.string.info_hw_vendor),
                        stringResource(
                            R.string.hwprobe_summary_ram,
                            hw.ramVendor ?: stringResource(R.string.hwprobe_not_available),
                        ) + " · " + stringResource(
                            R.string.hwprobe_summary_rom,
                            hw.romVendor ?: stringResource(R.string.hwprobe_not_available),
                        ),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 设备信息行：标题 + 取值，上下留白与 miuix 偏好项一致。 */
@Composable
private fun InfoRow(label: String, value: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/**
 * 状态英雄卡 —— 版式与配色逐项照抄 HyperMusicCover 的 HomePage 状态卡
 * （`ui/screen/home/HomePage.kt` 第 213-431 行）。三态共用同一套组件，只换语义色：
 *
 *  - 容器色：已授权走参考的绿（浅色 0xFFDFFAE4 / 暗色 0xFF1A3825 / Monet
 *    secondaryContainer）；未授权与检测失败走参考的红（浅色 0xFFFDE8E8 / 暗色
 *    0xFF3D1C1C / Monet errorContainer）；检测中沿用本项目原来的灰蓝；
 *  - 正文色不写死：参考只传 `CardDefaults.defaultColors(color = …)`，内容色因此是
 *    miuix 的默认值 `colorScheme.onSurfaceContainer`，这里同样不传 contentColor；
 *  - 版式照参考的三层 Box：左上「标题 + 版本」、左下应用名、右下 110dp 大图标
 *    （右下角出血 27dp / 31dp，被卡片圆角裁掉）；
 *  - 圆角与内边距都用 Card 默认值（`CardDefaults.CornerRadius` = 16dp squircle、
 *    `CardDefaults.InsideMargin` = 0）；参考没有显式最小高度，卡片高度由 110dp
 *    的图标撑开，与参考一致；
 *  - 点按只做视觉反馈（[PressFeedbackType.Sink] 下沉），不再重新检测 root。
 */
@Composable
private fun StatusCard(
    rootState: RootUiState,
    bootloader: BootloaderInfo? = null,
    appVersion: String,
    hasRustEngine: Boolean,
    modifier: Modifier = Modifier,
) {
    val dark = isInDarkTheme()
    val dynamic = MiuixTheme.isDynamicColor
    val granted = rootState == RootUiState.Granted
    val problem = rootState == RootUiState.Denied || rootState == RootUiState.Error

    // 容器色：照抄参考 HomePage.kt 237-249 行（Monet 走主题 token，否则手写色值）
    val container = when {
        granted -> when {
            dynamic -> MiuixTheme.colorScheme.secondaryContainer
            dark -> Color(0xFF1A3825)
            else -> Color(0xFFDFFAE4)
        }

        problem -> when {
            dynamic -> MiuixTheme.colorScheme.errorContainer
            dark -> Color(0xFF3D1C1C)
            else -> Color(0xFFFDE8E8)
        }

        // 检测中：参考项目没有这一态，沿用本项目原来的灰蓝
        else -> if (dark) Color(0xFF1B222C) else Color(0xFFE8EDF5)
    }

    // 图标色：照抄参考 250-256 行（Monet 用 primary / error 压到 0.8 透明度）
    val iconTint = when {
        granted -> if (dynamic) {
            MiuixTheme.colorScheme.primary.copy(alpha = 0.8f)
        } else {
            Color(0xFF36D167)
        }

        problem -> if (dynamic) {
            MiuixTheme.colorScheme.error.copy(alpha = 0.8f)
        } else {
            Color(0xFFDC3545)
        }

        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }

    val titleRes = when (rootState) {
        RootUiState.Granted -> R.string.status_working
        RootUiState.Denied -> R.string.status_no_root
        RootUiState.Error -> R.string.root_check_failed_title
        RootUiState.Checking -> R.string.root_checking
    }

    Card(
        // 点按只做视觉反馈：官方 Card 只有 onClick 非空时才走按压动画（Sink 下沉），
        // 所以传空 lambda 而不是 null —— 不再触发 checkRoot / loadPartitions。
        onClick = {},
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = container),
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        Box(Modifier.fillMaxWidth()) {
            // 右下角 110dp 大图标：右下各出血 27dp / 31dp，超出的部分被卡片圆角裁掉
            val iconModifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 27.dp, y = 31.dp)
                .size(110.dp)
            if (granted) {
                // 参考这一态用的是 Icons.Rounded.CheckCircleOutline（圆环 + 对勾）；
                // miuix 符号图标集只有裸勾（MiuixIcons.Symbol.Ok），放大后会变成一个「V」，
                // 所以用 res/drawable/ic_status_ok.xml 自绘同一图形。
                Icon(
                    painter = painterResource(R.drawable.ic_status_ok),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = iconModifier,
                )
            } else {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Lock),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = iconModifier,
                )
            }
            // 左上角：标题 + 版本（无 root 时再多一行「哪些功能还能用」）
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        top = 14.dp,
                        end = 16.dp,
                        // 多出来的说明行要占高度：卡片底部左侧还有一行应用名，
                        // 不给它留位置两者会叠在一起（截图里能直接看到重叠）。
                        bottom = if (granted) 0.dp else 44.dp,
                    ),
            ) {
                Text(
                    text = stringResource(titleRes),
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = stringResource(R.string.status_version, appVersion),
                    style = MiuixTheme.textStyles.body2,
                )
                // 无 root 时说明「哪些还能用、哪些需要 root」——终端 / ROM 查询照常可用
                if (!granted) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.status_no_root_summary),
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // 左下角：应用名（与右下角图标斜对角呼应）
            Text(
                text = stringResource(R.string.app_name),
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 10.dp),
            )
        }
    }
}

private fun deviceModel(): String {
    val brand = Build.BRAND.replaceFirstChar { it.uppercase() }
    val model = Build.MODEL
    return if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model"
}

private fun kernelVersion(): String =
    System.getProperty("os.version").orEmpty().ifEmpty { "unknown" }

/**
 * Bootloader 解锁状态 → 文案（读不到时明确说明「未知」，不假装已解锁）。
 *
 * 属性被 resetprop 类模块伪装时（内核 bootconfig 说已解锁、getprop 说锁定）必须点明
 * 「系统属性被修改」，否则用户会以为这台机器没解锁、不敢刷。
 */
internal fun bootloaderTextRes(info: BootloaderInfo?): Int = when {
    info == null -> R.string.bootloader_unknown
    // 内核 bootconfig 说已解锁、getprop 说锁定：属性被 resetprop 类模块伪装过，必须点明
    info.state == BootloaderState.SpoofedUnlocked -> R.string.bootloader_unlocked_spoofed
    info.state == BootloaderState.Locked && info.spoofed -> R.string.bootloader_locked_spoofed
    info.state == BootloaderState.Locked -> R.string.bootloader_locked
    info.state == BootloaderState.Unlocked -> R.string.bootloader_unlocked
    // 读不到：放行但要说清风险（部分 ROM 隐藏了这些信号）
    else -> R.string.bootloader_unknown_hint
}

@Composable
private fun bootloaderText(info: BootloaderInfo?): String = stringResource(bootloaderTextRes(info))
