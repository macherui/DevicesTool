package com.machrui.devicestool.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.flash.Ak3Failure
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.flash.ImageInfo
import com.machrui.devicestool.ui.FlashLog
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「AK3 内核」页：只做 AnyKernel3 内核包刷入。
 *
 * 与「分区」页的分工（这次改动明确划开）：
 *  - 裸镜像（boot.img / dtbo.img …）一律走「分区 → 刷写」，本页**不再**提供 img 选择，
 *    也不含任何直接 dd 写分区的逻辑；
 *  - 本页只收 .zip：解压 → 校验 anykernel.sh / 内核镜像 → 校验设备代号 → 探测 busybox →
 *    以 root 执行脚本（逐行回传输出，180s 超时）。
 *
 * @param archiveInfo 已选中的压缩包（文件名 + 大小）
 * @param rejected 用户选了非 zip 文件（页面给出「请选择 .zip」的明确提示）
 * @param ak3Failure AK3 失败分类（null = 没有失败）
 * @param ak3Notice AK3 失败的具体原因（原样展示，便于按日志排查）
 */
@Composable
fun Ak3KernelScreen(
    log: String,
    running: Boolean,
    flashState: FlashUiState,
    bottomPadding: Dp,
    archiveInfo: ImageInfo? = null,
    rejected: Boolean = false,
    ak3Failure: Ak3Failure? = null,
    ak3Notice: String? = null,
    onPickArchive: () -> Unit = {},
    onRequestFlash: () -> Unit = {},
    onCopyLog: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    PageScaffold(
        title = stringResource(R.string.ak3_page_title),
        subtitle = stringResource(R.string.subtitle_kernel),
        extraBottomPadding = bottomPadding,
        onBack = onBack,
    ) {
        pageColumn {
            SmallTitle(text = stringResource(R.string.ak3_section_package))
            AppCard(modifier = Modifier.firstCard()) {
                Column(Modifier.fillMaxWidth()) {
                    ArchiveRow(
                        info = archiveInfo,
                        enabled = !running,
                        onPick = onPickArchive,
                    )
                }
            }

            if (rejected) {
                // 选了非 zip：官方 Card + 错误色，文案直接给出「镜像刷写请用分区刷写」
                Card(
                    modifier = Modifier.nextCard(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        contentColor = MiuixTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.ak3_reject_not_zip),
                        fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            PrimaryButton(
                text = stringResource(R.string.ak3_action_flash),
                enabled = !running && archiveInfo != null && !rejected,
                onClick = onRequestFlash,
                modifier = Modifier.nextCard(),
            )

            ak3Failure?.let { failure ->
                AppCard(modifier = Modifier.nextCard()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(
                                R.string.ak3_failure_title,
                                stringResource(ak3FailureLabel(failure)),
                            ),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.error,
                        )
                        if (!ak3Notice.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = ak3Notice,
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                            )
                        }
                    }
                }
            }

            SmallTitle(text = stringResource(R.string.ak3_section_checks))
            AppCard(modifier = Modifier.nextCard()) {
                Column(Modifier.padding(16.dp)) {
                    Ak3CheckLine(stringResource(R.string.ak3_check_script))
                    Ak3CheckLine(stringResource(R.string.ak3_check_kernel))
                    Ak3CheckLine(stringResource(R.string.ak3_check_device))
                    Ak3CheckLine(stringResource(R.string.ak3_check_busybox))
                    Ak3CheckLine(stringResource(R.string.ak3_check_timeout))
                }
            }

            if (running || log.isNotBlank() || flashState.error != null) {
                SmallTitle(text = stringResource(R.string.log_title))
                FlashLog(
                    log = log,
                    running = running,
                    step = flashState.step,
                    error = flashState.error,
                    onCopyLog = onCopyLog,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** 校验清单的一行（圆点 + 文案）。 */
@Composable
private fun Ak3CheckLine(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "•",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
        )
    }
}

/** 压缩包选择行：整行可点，右侧是「选择 / 更换」。 */
@Composable
private fun ArchiveRow(
    info: ImageInfo?,
    enabled: Boolean,
    onPick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = { if (enabled) onPick() },
        showIndication = enabled,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = info?.name?.takeIf { it.isNotEmpty() }
                        ?: stringResource(R.string.ak3_pick_title),
                    color = if (info != null) {
                        MiuixTheme.colorScheme.onSurfaceContainer
                    } else {
                        MiuixTheme.colorScheme.onSurfaceContainerVariant
                    },
                )
                val size = info?.readableSize
                if (size != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = size,
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(
                    if (info != null) R.string.action_change else R.string.action_choose,
                ),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

/** 主行动按钮（整宽加高）。 */
@Composable
private fun PrimaryButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColorsPrimary(),
    ) {
        Text(text, fontSize = 16.sp)
    }
}

/** AK3 失败分类 → 文案资源。 */
private fun ak3FailureLabel(failure: Ak3Failure): Int = when (failure) {
    Ak3Failure.NotZip -> R.string.ak3_failure_not_zip
    Ak3Failure.ZipSlip -> R.string.ak3_failure_zip_slip
    Ak3Failure.MissingFile -> R.string.ak3_failure_missing_file
    Ak3Failure.ExtractFailed -> R.string.ak3_failure_extract
    Ak3Failure.DeviceMismatch -> R.string.ak3_failure_device_mismatch
    Ak3Failure.NoBusybox -> R.string.ak3_failure_no_busybox
    Ak3Failure.ScriptFailed -> R.string.ak3_failure_script
    Ak3Failure.Timeout -> R.string.ak3_failure_timeout
}
